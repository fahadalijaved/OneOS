#!/system/bin/sh
STAGE="/data/local/tmp/oneos"
ROOTFS="$STAGE/rootfs"
# OneOS: init's mount namespace only (oneos_switch.sh's preflight makes
# sure of it). The bridges below are for One UI's installd and artd, which run
# there; made in any other namespace they would not reach them (run 25).
if [ -z "$(readlink /proc/$$/ns/mnt 2>/dev/null)" ] || [ "$(readlink /proc/$$/ns/mnt 2>/dev/null)" != "$(readlink /proc/1/ns/mnt 2>/dev/null)" ]; then
    echo "ERROR: not in init's mount namespace ($(readlink /proc/$$/ns/mnt 2>/dev/null), init $(readlink /proc/1/ns/mnt 2>/dev/null)); not starting the guest"
    exit 4
fi
# The root manager's own busybox, never a search of /data.
BB=""
for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    [ -x "$c" ] && { BB=$c; break; }
done
[ -n "$BB" ] || [ "${ONEOS_APP:-0}" = 1 ] || BB=$(command -v busybox 2>/dev/null)
[ -n "$BB" ] && [ -x "$BB" ] || { echo "ERROR: no busybox at the root manager's paths; not starting the guest"; exit 4; }
# OneOS: nothing may be mounted at or under the staged /data while it is
# rebuilt. The rm -rf, chown -R and chcon -R below would go through such a
# mount into the phone's real data.
if awk -v p="$STAGE/data" '$5 == p || index($5, p "/") == 1' /proc/self/mountinfo | grep -q .; then
    echo "ERROR: something is mounted under $STAGE/data (an earlier session?); return to One UI first"
    awk -v p="$STAGE/data" '$5 == p || index($5, p "/") == 1 {print "  " $5}' /proc/self/mountinfo
    exit 4
fi
# One UI's own partitions as mounted now (mount points), compared after the
# setup below: nothing of the guest may land on them. In an image with
# system/product as an absolute link to /product, binds made through the
# rootfs's system/product in this (host) namespace went onto One UI's own
# /product (Z Fold8 Ultra, 2026-10-25): its product_seapp_contexts and
# split-permissions-google.xml were the guest's for the session, and the
# in-place return found them and rebooted.
host_part_mounts() {
    awk '$5 ~ /^\/(system|system_ext|product|vendor|vendor_dlkm|odm|odm_dlkm|oem|prism|optics|my_[a-z_]+)(\/|$)/ {print $5}' /proc/self/mountinfo | sort
}
host_part_mounts > "$STAGE/host_part_mounts.before"
# Nor may a host /data tree still be bridged from a session that never
# returned: refuse, and let the return (reboot) clean up.
[ -r "$STAGE/bridges.sh" ] || { echo "ERROR: $STAGE/bridges.sh missing"; exit 4; }
. "$STAGE/bridges.sh" || { echo "ERROR: $STAGE/bridges.sh unreadable"; exit 4; }
for need in app:app user:user user_de:user_de data:user/0 media:media; do
    case " $BRIDGES " in *" $need "*) ;; *) echo "ERROR: bridges.sh lacks $need; not starting the guest"; exit 4 ;; esac
done
for pair in $BRIDGES; do
    h=${pair%%:*}
    if awk -v p="/data/$h" '$5 == p' /proc/self/mountinfo | grep -q .; then
        echo "ERROR: /data/$h is still bridged from an earlier session; return to One UI (reboot) first"
        exit 4
    fi
done
# OneOS: no symlink may sit on any staged /data path the host root below writes
# through, binds or relabels. A guest with root (a ColorOS root daemon, or an
# app that got root) could, between sessions, point e.g. $STAGE/data/misc at
# /data/misc, or $STAGE/data/oneos_bin/busybox at a host file; the rm/cp, the
# chown/chcon and the bridge binds would then land in One UI's real /data. A
# symlinked PARENT escapes too, so every component is checked. Refuse (exit 3)
# before the first change.
[ -L "$STAGE/data" ] && { echo "ERROR: $STAGE/data is a symlink; not starting the guest"; exit 3; }
no_symlink() { # <relative path under $STAGE/data>: refuse if any component is a link
    _p="$STAGE/data"; _oifs=$IFS; IFS=/
    for _c in $1; do
        _p="$_p/$_c"
        if [ -L "$_p" ]; then
            IFS=$_oifs
            echo "ERROR: $_p is a symlink (a guest may have planted it to reach host /data); not starting the guest"
            exit 3
        fi
    done
    IFS=$_oifs
}
for pair in $BRIDGES; do no_symlink "${pair#*:}"; done
for s in data misc misc/adb misc/profiles misc/user misc/bluedroid misc/bluetooth \
         misc_ce/0 misc_de/0 system system/devicestate system/package_cache \
         system/watchdog_timestamps system_de system_ce user/0 user_de/0 \
         oneos_bin oneos_bin/busybox zygote_exec oplus oplus/multimedia \
         preapps-lib media/0 anr app local/tmp resource-cache oneos_fold8 oneos_pixel_hinge oneos_hinge; do
    no_symlink "$s"
done
# The framework jars must be the ones built with the storage, installd and
# power guards (scripts/make-overlays.sh records their hashes in guards.txt).
if [ ! -f "$STAGE/guards.txt" ]; then
    echo "ERROR: $STAGE/guards.txt missing: overlays not built with the guards; not starting the guest"
    exit 3
fi
# oplus-services_patched.jar too when guards.txt lists it; an image with
# oplus-services.jar is refused below unless that one is bound. So are
# vold_patched and service.incremental_patched.so (the guest vold as "gvld"),
# HyperOS's miui-services_patched.jar and apprecovery.proinstaller_patched.jar,
# and the Pixel camera client libraries.
for need in services_patched.jar $(awk '$2 == "oplus-services_patched.jar" || $2 == "vold_patched" || $2 == "service.incremental_patched.so" ||
                                        $2 == "miui-services_patched.jar" || $2 == "apprecovery.proinstaller_patched.jar" ||
                                        $2 == "framework_patched.jar" || $2 == "miui-wifi-service_patched.jar" || $2 == "miui-telephony-common_patched.jar" ||
                                        $2 == "libcamera_client_patched.so" || $2 == "libcameracompatbilityinfo_patched.so" ||
                                        $2 == "framework_patched_oneui95.jar" || $2 == "libcamera_client_patched_oneui95.so" ||
                                        $2 == "framework_patched_oneui7.jar" || $2 == "framework_patched_oneui8.jar" || $2 == "framework_patched_oneui85.jar" ||
                                        $2 == "libbinder64_ap3a.so" || $2 == "libo_arm64.so" || $2 == "libbinder32_ap3a.so" || $2 == "libo_arm32.so" ||
                                        $2 == "service-bluetooth_patched.jar" ||
                                        $2 == "libsurfaceflinger_patched.so" || $2 == "telephony-common_patched.jar" ||
                                        $2 == "vivo-services_patched.jar" || $2 == "vivo-telephony-common-platform-ex_patched.jar" ||
                                        $2 == "oplus-framework_patched.jar" { print $2 }' "$STAGE/guards.txt"); do
    sum=$(awk -v n="$need" '/^#/ { next } $2 == n {print $1}' "$STAGE/guards.txt")
    if [ -z "$sum" ] || [ "$(sha256sum "$STAGE/$need" 2>/dev/null | cut -d' ' -f1)" != "$sum" ]; then
        echo "ERROR: $STAGE/$need missing or not the guarded build in guards.txt; not starting the guest"
        exit 3
    fi
done
echo "Guarded overlays verified: $(grep -v '^#' "$STAGE/guards.txt" | awk '{print $2}' | tr '\n' ' ')"
# One UI's charging values saved by an earlier session that never returned in place (guest_start.sh saves them afresh).
rm -f "$STAGE/data/oneos_charge_orig"
# 0.5.37, a One UI 9.5 phone (LineageOS on the S26 Ultra 3e83bb78: system_server died at once in
# ICameraService.removeListener): One UI 9.5's ICameraService has injectSessionParamsN at 9 and every later
# method one higher, its listener has onStatusChangedBatched at 9, and its CameraCompatibilityInfo has the
# sixth field. A set built for it carries framework_patched_oneui95.jar and libcamera_client_patched_oneui95.so
# (the same patches against switcher/patches/host_camera_oneui95.txt, the image's CameraCompatibilityInfo kept);
# they are bound in place of the One UI 9.0 ones, and the image's own libcameracompatbilityinfo.so stays.
CAM_FW=framework_patched.jar; CAM_CL=libcamera_client_patched.so; CAM_CI=libcameracompatbilityinfo_patched.so
CAM_OUI=$(getprop ro.build.version.oneui)
case "$CAM_OUI" in ''|*[!0-9]*) CAM_OUI=0 ;; esac
if [ "$CAM_OUI" -ge 90500 ]; then
    if [ -f "$STAGE/framework_patched_oneui95.jar" ]; then
        CAM_FW=framework_patched_oneui95.jar; CAM_CL=libcamera_client_patched_oneui95.so; CAM_CI=""
        echo "Camera: One UI $CAM_OUI on this phone, its camera codes (framework_patched_oneui95.jar)"
    elif [ -f "$STAGE/framework_patched.jar" ]; then
        echo "!!! Camera: One UI $CAM_OUI on this phone but this set has only One UI 9.0's camera codes; the guest's camera calls reach the wrong methods"
    fi
fi
# Google Play services in a Pixel guest (docs/pixel-guest.md, "Google services"):
# GmsCore from the image's own gmssystem APEX payload (make-overlays.sh stages
# gmssystem_payload.img), presented in section 8 and after the hidden folders
# below. Infinity-X (0.4.27) keeps Play services the same way, next to OPPO's
# jars; ColorOS sets never stage the payload (guest_google.sh is theirs). ONEOS_GUEST_GMS=1 (default) presents it when the payload is staged,
# 0 never. Refused here, before the first change:
# - with ONEOS_GUEST_HIDE_GMS=1, which hides Google Services Framework, the Play
#   Store and the PrebuiltGmsCore folder GmsCore is presented in;
# - without the guards guards.txt records for a Google services guest: the
#   phone's gatekeeper (screen lock), FRP partition (pdb) and apexd stay One
#   UI's, and guest apps get app ids from 15000 (no keystore namespace shared
#   with One UI's apps);
# - on a stage whose packages.list has app uids 10000-14999: made before the app
#   id guard, its apps keep the uids One UI's apps have. Such a stage needs a
#   fresh guest data dir (deploy-phone.sh --fresh).
GMS_WANT=0
case "${ONEOS_GUEST_GMS:-1}" in
    0) ;;
    1) [ -f "$STAGE/gmssystem_payload.img" ] && GMS_WANT=1 ;;
    *) echo "ERROR: ONEOS_GUEST_GMS=$ONEOS_GUEST_GMS (0 or 1); not starting the guest"; exit 3 ;;
esac
if [ "$GMS_WANT" = 1 ]; then
    if [ "${ONEOS_GUEST_HIDE_GMS:-0}" = 1 ]; then
        echo "ERROR: ONEOS_GUEST_GMS is on (the default) with gmssystem_payload.img staged, and ONEOS_GUEST_HIDE_GMS=1 hides Google services; set ONEOS_GUEST_GMS=0 or drop ONEOS_GUEST_HIDE_GMS. Not starting the guest"
        exit 3
    fi
    for t in gatekeeper pdb apexd appid15000; do
        grep '^#' "$STAGE/guards.txt" | grep -qw "$t" && continue
        echo "ERROR: guards.txt does not list the $t guard: services_patched.jar was built without the guards Google services need (scripts/make-overlays.sh). ONEOS_GUEST_GMS=0 starts without them. Not starting the guest"
        exit 3
    done
    GMS_LOW=$(awk -v ksu="me.weishu.kernelsu com.rifsxd.ksunext com.sukisu.ultra app.kitsusu.manager" 'BEGIN { split(ksu, a, " "); for (i in a) m[a[i]] = 1 } $2 ~ /^[0-9]+$/ && $2 >= 10000 && $2 <= 14999 && !($1 in m) { n++; if (n <= 3) l = l " " $1 "=" $2 } END { if (n) print n " (" substr(l, 2) ")" }' "$STAGE/data/system/packages.list" 2>/dev/null)
    if [ -n "$GMS_LOW" ]; then
        echo "ERROR: the staged guest has $GMS_LOW app uids in 10000-14999 (a stage from before the app id guard: its apps share keystore namespaces with One UI's). Google services need a fresh guest data dir (deploy-phone.sh --fresh); ONEOS_GUEST_GMS=0 starts this stage without them. Not starting the guest"
        exit 3
    fi
    echo "Google services: GmsCore from gmssystem_payload.img will be presented (ONEOS_GUEST_GMS=0 starts without it)"
elif [ "${ONEOS_GUEST_GMS:-1}" = 0 ]; then
    echo "Google services: not presented (ONEOS_GUEST_GMS=0)"
else
    echo "Google services: not presented (no gmssystem_payload.img staged)"
fi
# Set again only once GmsCore is bound (below); oneos_switch.sh's UI
# activator reads it (Pixel's setup wizard).
rm -f "$STAGE/data/oneos_gms_present"
# Stale state in the staged /data. The package manager's parse cache survives
# sessions and its freshness check is defeated by the image's 2009 mtimes, so
# /system paths bind-swapped here (NetworkStack, CaptivePortalLogin) kept their
# old parse ("Could not resolve the networking module" in run 25). ColorOS's
# watchdog counts kills across sessions in watchdog_timestamps.
rm -rf "$STAGE/data/system/package_cache" "$STAGE/data/system/watchdog_timestamps" 2>/dev/null
# How's it going? (0.4.30): the guest OneOS app's checklist is one session's;
# a new session starts without the last one's answers.
rm -f "$STAGE/data/user/0/com.fahadali.oneos.guest/files/oneos_checklist.json" 2>/dev/null

echo "=== 1. $(date +%T) Ensuring Watchdog Feeder is Active ==="
# One UI's system_server opens /dev/watchdog (Samsung's softdog) unless
# persist.vendor.softdog is off, sets 100 s and kicks it (services.jar
# WatchdogSoftdog); stopped at [4b/6], it leaves the softdog running. The
# Galaxy Z Flip7 (d5e743e6) and S26+ (80387c66), both Exynos, panicked
# ("Software Watchdog Timer expired 100s") about 100 s after the guest's
# system_server started. Each write is "V": a ping, and the magic close, so the
# softdog stops on every close where the driver allows it, and stays stopped
# if this loop ever ends. Every change between written and refused goes to
# watchdog_feeder.log with the device's holders. A feeder of an older build
# (echo -n 1) is replaced.
# The S26+ (4cad07e6, 0.4.19) panicked the same way with that feeder running:
# on this phone /dev/watchdog is the hardware watchdog, held and fed by init's
# watchdogd the whole time (the feeder's writes were refused, EBUSY), and
# Samsung's "Software Watchdog Timer" is a second node, /dev/softdog, which
# One UI's system_server feeds and the community "Watchdog Feeder" module for
# OneLineage writes "1" to every 5 s (it waits for vendor.hotboot.rom=1, which
# OneOS never sets). The panic came 100 s after the guest's system_server
# died. 0.4.20 wrote "1" to /dev/softdog, but neither the S26+ nor the Z Flip7
# has that node (756047eb, aaeea148: both panicked again); oneos_switch.sh now
# turns the softdog off through Samsung's init (persist.vendor.softdog=off).
# The feeder kicks only watchdogs the kernel lists as active software ones
# (/sys/class/watchdog: identity "Software Watchdog"; never a hardware one it
# might start), and logs every watchdog node, its state and time left (every
# change, at most every 10 s), so the next Exynos session shows which one runs.
# The Galaxy A16 4G (MediaTek, 0.4.55 64e7f7da) panicked about 100 s into every
# session with this feeder writing /dev/watchdog: there Samsung's softdog is
# /dev/softdog (a link to /dev/watchdog1), and its sysfs has no identity or
# state to find it by. A /dev/softdog that exists is kicked too.
pkill -f 'echo -n 1 > /dev/watchdog' 2>/dev/null
if ! grep -q '^# oneos_wdog_v2$' "$STAGE/oneos_wdog_feeder.sh" 2>/dev/null ||
   ps -ef 2>/dev/null | grep -v grep | grep "oneos_wdog_feeder.sh" | grep -q '/attic/'; then
    pkill -f 'oneos_wdog_feeder.sh' 2>/dev/null || true
fi
if ! ps -ef | grep -v grep | grep -q "oneos_wdog_feeder.sh"; then
    echo "Starting watchdog feeder..."
    cat > "$STAGE/oneos_wdog_feeder.sh" <<'WDOG'
# oneos_wdog_v2
L=/data/local/tmp/oneos/watchdog_feeder.log
if [ -f "$L" ] && [ "$(stat -c %s "$L" 2>/dev/null || echo 0)" -gt 262144 ]; then
    tail -n 200 "$L" > "$L.tmp" 2>/dev/null && mv -f "$L.tmp" "$L" 2>/dev/null || true
fi
holders() {
    for p in /proc/[0-9]*; do
        ls -l "$p/fd" 2>/dev/null | grep -qE '/dev/(watchdog|softdog)' && printf ' %s:%s' "${p#/proc/}" "$(cat "$p/comm" 2>/dev/null)"
    done
}
# Every watchdog the kernel lists: name, identity, state, timeout, time left.
wdogs() {
    for w in /sys/class/watchdog/watchdog*; do
        [ -d "$w" ] || continue
        printf ' [%s "%s" %s timeout %s left %s]' "${w##*/}" "$(cat "$w/identity" 2>/dev/null)" "$(cat "$w/state" 2>/dev/null)" \
            "$(cat "$w/timeout" 2>/dev/null)" "$(cat "$w/timeleft" 2>/dev/null)"
    done
}
{ echo "$(date +%T) nodes: $(ls -ln /dev/watchdog* /dev/softdog* 2>/dev/null | awk '{printf "%s %s:%s %s; ", $NF, $3, $4, $1}')"
  echo "$(date +%T) persist.vendor.softdog=$(getprop persist.vendor.softdog) init.svc.watchdogd=$(getprop init.svc.watchdogd); kernel:$(wdogs)"; } >> "$L"
was=''; n=0; seen=''; host_wds=''; sd_off=0
[ "$(getprop persist.vendor.softdog 2>/dev/null)" = off ] && sd_off=1
while true; do
    if e=$(printf V 2>&1 > /dev/watchdog); then now=written; else now="refused ($e)"; fi
    if [ -c /dev/softdog ]; then
        if e=$(printf V 2>&1 > /dev/softdog); then now="$now; /dev/softdog kicked"; else now="$now; /dev/softdog refused ($e)"; fi
    fi
    # The node(s) One UI's system_server had open at the switch (host_softdog_nodes,
    # oneos_switch.sh): the S24 Exynos's /dev/watchdog1, beside a busy /dev/watchdog;
    # since 0.4.66 also every watchdog node of group system (the A17 5G's watchdog1).
    # Its own variable: with n (the loop counter below) the shell left n=<node>
    # and the feeder exited on n=$((n + 1)) after its first kick (0.4.67 S25+
    # e92bad4f: three log lines, then softdog_fire).
    if [ -z "$host_wds" ] && [ -s /data/local/tmp/oneos/host_softdog_nodes ]; then
        host_wds=$(cat /data/local/tmp/oneos/host_softdog_nodes 2>/dev/null)
    fi
    for wd in $host_wds; do
        case "$wd" in /dev/watchdog|/dev/softdog) continue ;; esac
        [ -c "$wd" ] || continue
        if e=$(printf V 2>&1 > "$wd"); then now="$now; $wd kicked"; else now="$now; $wd refused ($e)"; fi
    done
    # An active software watchdog other than /dev/watchdog: kicked ("V", the
    # magic close where the driver allows it), never started.
    active_sw=0
    for w in /sys/class/watchdog/watchdog*; do
        [ "$(cat "$w/state" 2>/dev/null)" = active ] || continue
        case "$(cat "$w/identity" 2>/dev/null)" in *[Ss]oft*) ;; *) continue ;; esac
        active_sw=1
        d=/dev/${w##*/}
        [ -c "$d" ] || continue
        if e=$(printf V 2>&1 > "$d"); then now="$now; $d kicked"; else now="$now; $d refused ($e)"; fi
    done
    if [ "$now" != "$was" ]; then
        echo "$(date +%T) /dev/watchdog $now; held by:$(holders)" >> "$L"
        was=$now
    fi
    n=$((n + 1))
    if [ $((n % 6)) = 0 ]; then
        sd_val=$(getprop persist.vendor.softdog 2>/dev/null)
        [ "$sd_val" = off ] && sd_off=1 || sd_off=0
        k=$(wdogs)
        [ "$(echo "$k" | sed 's/ left [0-9]*\]/]/g')" != "$seen" ] || [ $((n % 120)) = 0 ] &&
            echo "$(date +%T) persist.vendor.softdog=$sd_val; kernel:$k" >> "$L"
        seen=$(echo "$k" | sed 's/ left [0-9]*\]/]/g')
    fi
    if [ "$active_sw" = 0 ] && [ "$sd_off" = 1 ] && [ "$n" -ge 24 ]; then
        sleep 15
    else
        sleep 5
    fi
done
WDOG
    chmod 700 "$STAGE/oneos_wdog_feeder.sh"
    $BB nohup $BB sh "$STAGE/oneos_wdog_feeder.sh" </dev/null >/dev/null 2>&1 &
fi

echo "=== 2. $(date +%T) Creating Loop Device Nodes ==="
# Only make the nodes that are missing or not the loop block device: stat the
# tree once, let awk list the exceptions, mknod those. Recreating all 202 nodes
# cost 7 s on the S25 Ultra.
LOOP_NEED=$(stat -c '%n %t %T' /dev/block/loop* /dev/loop* 2>/dev/null | awk '
    $1 ~ /^\/dev\/block\/loop[0-9]+$/ { b[$1] = $2 " " $3 }
    $1 ~ /^\/dev\/loop[0-9]+$/       { d[$1] = $2 " " $3 }
    END {
        for (i = 50; i <= 150; i++) {
            m = sprintf("%x", i * 8)
            if (b["/dev/block/loop" i] != "7 " m || d["/dev/loop" i] != "7 " m) print i
        }
    }')
for i in $LOOP_NEED; do
    minor=$((i * 8))
    rm -f /dev/block/loop$i /dev/loop$i 2>/dev/null || true
    mknod /dev/block/loop$i b 7 $minor
    mknod /dev/loop$i b 7 $minor
done

echo "=== 3. $(date +%T) Mounting system.raw if needed ==="
# Read-only flag of a loop device, by its device number (the node names made
# above need not match the kernel's loopN).
loop_ro() {
    d=$(stat -L -c '%t %T' "$1" 2>/dev/null) || return 1
    set -- $d
    [ "$(cat "/sys/dev/block/$(printf '%d:%d' "0x$1" "0x$2")/ro" 2>/dev/null)" = 1 ]
}
if mount | grep -q "$ROOTFS "; then
    if [ ! -f "$ROOTFS/system/bin/sh" ] || [ ! -f "$ROOTFS/init.environ.rc" ]; then
        echo "Rootfs mount is invalid or stale. Unmounting..."
        while mount | grep -q "$ROOTFS"; do
            $BB umount -l "$ROOTFS" 2>/dev/null || true
            sleep 0.1
        done
    else
        echo "Rootfs already mounted and healthy."
    fi
fi

mkdir -p "$ROOTFS"
if ! mount | grep -q "$ROOTFS "; then
    for l in $($BB losetup -a | grep "system.raw" | cut -d: -f1); do
        $BB losetup -d "$l" 2>/dev/null || true
    done
    LOOP=$($BB losetup -f)
    # OneOS: a read-only loop device. A plain one let the ro ext4 mount replay
    # a journal into system.raw, which changes the file the app verified (its
    # stat identity in system.raw.id, checked before every switch).
    if ! $BB losetup -r "$LOOP" "$STAGE/system.raw"; then
        echo "ERROR: could not attach system.raw read-only ($LOOP); not starting the guest"
        exit 3
    fi
    if ! loop_ro "$LOOP"; then
        if [ "${ONEOS_APP:-0}" = 1 ]; then
            echo "ERROR: $LOOP is not read-only after losetup -r; not starting the guest"
            $BB losetup -d "$LOOP" 2>/dev/null
            exit 3
        fi
        echo "WARNING: could not confirm that $LOOP is read-only (sysfs)"
    fi
    echo "Using LOOP: $LOOP (read-only)"
    $BB mount -t ext4 -o ro "$LOOP" "$ROOTFS"
fi

# /system_ext as its own mount (vivo OriginOS, 0.4.59). Its boot classpath has
# MediaTek jars in /system_ext/framework, and its zygote allowlists the files
# open at a fork by those paths (/system_ext/framework/*.jar, /system_ext/app/
# mediatek-res/mediatek-res.apk). In MysticGSI's merged image /system_ext is a
# link to /system/system_ext, so an open jar reads as /system/system_ext/...:
# "Not allowlisted (29): /system/system_ext/framework/mediatek-common.jar" and
# zygote aborted forking system_server (first run). For an image whose boot
# classpath names /system_ext/ and whose /system_ext is that link, the root gets
# a read-only overlay whose top layer (a small tmpfs) holds only a system_ext
# folder, hiding the link; the real folder is bound there at the end of the
# setup (below), after every mount made under it. Everything until then uses
# /system/system_ext (GUEST_SYSTEM_EXT). Other images are not touched.
SEXT_MOUNT=0
if [ -L "$ROOTFS/system_ext" ] && [ "$(readlink "$ROOTFS/system_ext")" = /system/system_ext ] &&
   [ -d "$ROOTFS/system/system_ext" ] && [ ! -L "$ROOTFS/system/system_ext" ] &&
   grep -aq '/system_ext/framework/' "$ROOTFS/system/etc/classpaths/bootclasspath.pb" 2>/dev/null; then
    ROV="$STAGE/root_ov"
    [ ! -L "$ROV" ] || { echo "ERROR: $ROV is a symlink; not starting the guest"; exit 3; }
    mkdir -p "$ROV"
    mount | grep -q " $ROV " || $BB mount -t tmpfs -o size=1m,mode=755 tmpfs "$ROV"
    $BB mount --make-private "$ROV" 2>/dev/null || true
    rm -rf "$ROV/up" && mkdir -p "$ROV/up/system_ext" && chmod 755 "$ROV/up" "$ROV/up/system_ext"
    $BB chcon u:object_r:system_file:s0 "$ROV/up/system_ext" 2>/dev/null || true
    if $BB mount -t overlay overlay -o "ro,lowerdir=$ROV/up:$ROOTFS" "$ROOTFS" &&
       [ -d "$ROOTFS/system_ext" ] && [ ! -L "$ROOTFS/system_ext" ] && [ -f "$ROOTFS/system/etc/classpaths/bootclasspath.pb" ]; then
        SEXT_MOUNT=1
        echo "/system_ext: the boot classpath has /system_ext jars and the image links /system_ext; root overlay made, the folder is bound at the end"
    else
        # 0.5.79: the android12-5.10 kernels (S22 series, S23 FE, E55/M55s, A25, A33, A53 on One UI 8)
        # refuse overlayfs ("Operation not supported on transport endpoint"; S22 89cf7b54, E55
        # 6a7c9ae9: every OriginOS switch ended here). As for /system (guest root, above): the
        # image's top level copied on the tmpfs (folders, empty files, links) with system_ext a
        # folder instead of the link, and each entry bound from the image. Nothing is under it yet.
        RF="$ROV/farm"; ROR="$ROV/orig"; fok=1; fn=0
        rm -rf "$RF" && mkdir -p "$RF" "$ROR" || fok=0
        for e in "$ROOTFS"/* "$ROOTFS"/.[!.]*; do
            [ $fok = 1 ] || break
            [ -e "$e" ] || [ -L "$e" ] || continue
            n=${e##*/}
            if [ "$n" = system_ext ]; then mkdir -p "$RF/$n" || fok=0
            elif [ -L "$e" ]; then cp -P "$e" "$RF/$n" || fok=0
            elif [ -d "$e" ]; then mkdir -p "$RF/$n" || fok=0
            else : > "$RF/$n" || fok=0; fi
        done
        if [ $fok = 1 ]; then
            chmod 755 "$RF" "$RF/system_ext"
            $BB chcon u:object_r:system_file:s0 "$RF/system_ext" 2>/dev/null || true
            if $BB mount --bind "$ROOTFS" "$ROR" && $BB mount --make-private "$ROR" 2>/dev/null &&
               $BB mount --bind "$RF" "$ROOTFS"; then
                for e in "$ROR"/* "$ROR"/.[!.]*; do
                    [ -e "$e" ] && [ ! -L "$e" ] || continue
                    [ "${e##*/}" != system_ext ] || continue
                    # 0.5.79 test 6: the guest's runtime mount points and the image's empty folders keep the copy's
                    # own (writable) folder, as the overlay gave them. Bound from the image, the "mount | grep -q
                    # $ROOTFS/data " checks below took the image's empty /data for the staged one and skipped it (the
                    # same for proc, sys, dev, mnt, linkerconfig): S22 Ultra OriginOS R3721, "mounting /data/adb on
                    # .../rootfs/data/adb failed: No such file or directory", refused with /data/adb writable.
                    case "${e##*/}" in
                        data|proc|sys|dev|mnt|linkerconfig|apex|storage|postinstall|debug_ramdisk|metadata|second_stage_resources) continue ;;
                    esac
                    [ -d "$e" ] && [ -z "$($BB ls -A "$e" 2>/dev/null | head -n 1)" ] && continue
                    if $BB mount --bind "$e" "$ROOTFS/${e##*/}"; then fn=$((fn + 1)); else fok=0; break; fi
                done
            else
                fok=0
            fi
        fi
        if [ $fok = 1 ] && [ -d "$ROOTFS/system_ext" ] && [ ! -L "$ROOTFS/system_ext" ] &&
           [ -f "$ROOTFS/system/etc/classpaths/bootclasspath.pb" ]; then
            SEXT_MOUNT=1
            echo "/system_ext: no overlayfs on this kernel; the image's top level copied with a system_ext folder ($fn entries of the image bound into it), the folder is bound at the end"
        else
            awk -v r="$ROOTFS/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m"; done
            grep -q " $ROOTFS tmpfs " /proc/mounts && $BB umount -l "$ROOTFS"
            $BB umount -l "$ROR" 2>/dev/null
            echo "ERROR: could not give /system_ext its own mount (neither an overlay nor a bound copy of the top level of $ROOTFS); not starting the guest"
            exit 3
        fi
    fi
fi

mkdir -p "$ROOTFS/postinstall" "$ROOTFS/dev" "$ROOTFS/proc" "$ROOTFS/sys" \
    "$ROOTFS/linkerconfig" "$ROOTFS/vendor" "$ROOTFS/odm" "$ROOTFS/vendor_dlkm" \
    "$ROOTFS/mnt" "$ROOTFS/storage" "$ROOTFS/apex" "$ROOTFS/data"

echo "=== 4. $(date +%T) Setting up Core System Bind Mounts ==="
mount | grep -q "$ROOTFS/proc " || $BB mount -t proc proc "$ROOTFS/proc"
# Pull request #482 (Galaxy Tab A9, OxygenOS 17 Pad): some images' /system/etc/preloaded-classes list classes that
# live on the system server classpath (services.jar and family), not the zygote boot classpath, and the guest zygote
# died preloading them (NoClassDefFoundError). The image is read-only and SHA-pinned, so a scrubbed copy is bound over
# it for the session; system_server still loads those classes itself. Tab A9 only; nothing when no line matches.
case "${ONEOS_PROFILE:-}" in gta9|gta9wifi|gta11wifi)
    pc="$ROOTFS/system/etc/preloaded-classes"
    if [ -f "$pc" ] && ! grep -q " $pc " /proc/self/mountinfo 2>/dev/null; then
        before=$(wc -l < "$pc")
        $BB grep -vE \
            '^android\.app\.SystemServiceRegistry|^android\.telecom\.TelecomFrameworkInitializer|^android\.telephony\.TelephonyFrameworkInitializer|^android\.telephony\.TelephonyServicesInitializer|^android\.npumanager\.NpuManagerFrameworkInitializer|^android\.content\.pm\.webapp\.WebAppFrameworkInitializer|^android\.nfc\.NfcFrameworkInitializer' \
            "$pc" > "$STAGE/preloaded-classes.clean" 2>/dev/null
        after=$(wc -l < "$STAGE/preloaded-classes.clean" 2>/dev/null)
        if [ -n "$after" ] && [ "$after" != "$before" ]; then
            chmod 0644 "$STAGE/preloaded-classes.clean"; chown root:root "$STAGE/preloaded-classes.clean" 2>/dev/null
            chcon u:object_r:system_file:s0 "$STAGE/preloaded-classes.clean" 2>/dev/null
            $BB mount --bind "$STAGE/preloaded-classes.clean" "$pc" &&
                echo "preloaded-classes: $before -> $after lines (system server classes the zygote cannot preload left out)"
        else
            rm -f "$STAGE/preloaded-classes.clean"
        fi
    fi
;; esac
# The host's /sys with everything mounted under it (not a fresh sysfs): the
# guest needs the cgroup2 hierarchy at /sys/fs/cgroup, or zygote cannot put
# system_server in a process group ("createProcessGroup(1000, 0) failed: No
# such file or directory") and it dies on fork; selinuxfs and the bpf fs live
# there too.
if ! mount | grep -q "$ROOTFS/sys "; then
    $BB mount --rbind /sys "$ROOTFS/sys"
    $BB mount --make-rslave "$ROOTFS/sys"
fi
if [ "$(sed -n 's/^ro.build.version.sdk=//p' "$ROOTFS/system/build.prop" 2>/dev/null | tail -n 1)" -ge 36 ] 2>/dev/null ||
   grep -q '/sys/fs/cgroup/system' "$ROOTFS/system/etc/cgroups.json" 2>/dev/null; then
    for _cgd in system apps; do
        mkdir -p "/sys/fs/cgroup/$_cgd" 2>/dev/null || true
        chown 1000:1000 "/sys/fs/cgroup/$_cgd" 2>/dev/null || true
        chmod 0775 "/sys/fs/cgroup/$_cgd" 2>/dev/null || true
        # Linux cgroup v2 requires write permission on common_ancestor/cgroup.procs
        # when system_server (uid 1000) moves an app_zygote child (uid 90000+)
        # between /sys/fs/cgroup/apps/uid_* subdirs; otherwise createProcessGroup
        # fails with -EACCES (-13) and ProcessList crashes system_server.
        for _cgf in cgroup.procs cgroup.freeze cgroup.threads; do
            [ -e "/sys/fs/cgroup/$_cgd/$_cgf" ] || continue
            chown 1000:1000 "/sys/fs/cgroup/$_cgd/$_cgf" 2>/dev/null || true
            chmod 0664 "/sys/fs/cgroup/$_cgd/$_cgf" 2>/dev/null || true
        done
    done
fi

# Guest init.rc does not run under OneOS, so Android 16+ cpuset and cpuctl
# groups declared in the guest's task_profiles.json (foreground_window) must
# exist and be writable by system_server (uid 1000) on Android 15 hosts.
_TP_JSON="$ROOTFS/system/etc/task_profiles.json"
if grep -q '"foreground_window"' "$_TP_JSON" 2>/dev/null; then
    _CUR_BOOT=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
    if [ "$(cat "$STAGE/guest_cgroups.boot" 2>/dev/null)" != "$_CUR_BOOT" ]; then
        rm -f "$STAGE/guest_cgroups.created"
        echo "$_CUR_BOOT" > "$STAGE/guest_cgroups.boot"
    fi
    _cg_ensure_cpuset() {
        _d="/dev/cpuset/$1"
        if [ -d /dev/cpuset ] && [ ! -d "$_d" ]; then
            if mkdir "$_d" 2>/dev/null; then
                grep -qxF "$_d" "$STAGE/guest_cgroups.created" 2>/dev/null || echo "$_d" >> "$STAGE/guest_cgroups.created"
            fi
        fi
        if [ -d "$_d" ]; then
            cat /dev/cpuset/cpus > "$_d/cpus" 2>/dev/null || true
            cat /dev/cpuset/mems > "$_d/mems" 2>/dev/null || true
            chown 1000:1000 "$_d" "$_d/cpus" "$_d/tasks" "$_d/cgroup.procs" 2>/dev/null || true
            chmod 0664 "$_d/cpus" "$_d/tasks" "$_d/cgroup.procs" 2>/dev/null || true
        fi
    }
    _cg_ensure_cpuctl() {
        _d="/dev/cpuctl/$1"
        if [ -d /dev/cpuctl ] && [ ! -d "$_d" ]; then
            if mkdir "$_d" 2>/dev/null; then
                grep -qxF "$_d" "$STAGE/guest_cgroups.created" 2>/dev/null || echo "$_d" >> "$STAGE/guest_cgroups.created"
            fi
        fi
        if [ -d "$_d" ]; then
            chown 1000:1000 "$_d" "$_d/tasks" "$_d/cgroup.procs" 2>/dev/null || true
            chmod 0664 "$_d/tasks" "$_d/cgroup.procs" 2>/dev/null || true
        fi
    }
    _cg_ensure_cpuset foreground_window
    _cg_ensure_cpuctl foreground_window
    echo "Guest cgroups: foreground_window=1"
fi

if [ ! -e /dev/binderfs/binder ]; then
    mount -t binder binder /dev/binderfs 2>/dev/null || true
    chmod 666 /dev/binderfs/binder /dev/binderfs/hwbinder /dev/binderfs/vndbinder 2>/dev/null || true
fi

$BB mount --make-rprivate "$ROOTFS" 2>/dev/null || true

if ! mount | grep -q "$ROOTFS/dev "; then
    $BB mount --rbind /dev "$ROOTFS/dev"
    $BB mount --make-rprivate "$ROOTFS/dev"
fi

# OneOS: each bind is made rslave right after it is created, like /dev and /sys
# above. These are peers of the host's shared /mnt, /linkerconfig, /vendor, ...
# mounts; the final --make-rprivate "$ROOTFS" is reached only on the success
# path, so without this an early exit (a missing payload, the /data/adb remount)
# left them shared, and return_to_oneui.sh's umount -l then propagated to the
# host's own /mnt/vendor/efs, /vendor etc. (One UI lost its wifi APEX contents,
# system_server boot loop).
if mount | grep -q "$ROOTFS/linkerconfig " || $BB mount --rbind /linkerconfig "$ROOTFS/linkerconfig"; then
    $BB mount --make-rslave "$ROOTFS/linkerconfig" 2>/dev/null || true
fi
for vb in vendor odm vendor_dlkm; do
    if mount | grep -q "$ROOTFS/$vb " || $BB mount --bind "/$vb" "$ROOTFS/$vb"; then
        $BB mount --make-rslave "$ROOTFS/$vb" 2>/dev/null || true
    fi
done
# OPPO's AI engine for ColorOS (0.4.63): the image is OPPO's system partitions
# only, and the guest's /odm is One UI's. ColorOS's AI service loads
# /odm/lib64/libaiboost.so; without it every request failed ("AIUnitInferEngine:
# has not been initialized", AIBoostEnv: "/odm/lib64/libaiboost.so not found"),
# the lock screen's depth cut-out among them (A57 41b55d01: deepSceneryState is
# STATE_INVALID). oplus_odm_ai.tar (the ColorOS sets; libaiboost.so and its
# LiteRT/QNN delegates from the Find X9 Ultra's odm partition, CPH2841
# 17.0) is unpacked to the stage and laid over the guest's view of /odm,
# read-only; One UI's processes keep their own /odm. Plain files only, or the
# guest keeps the plain bind. ONEOS_GUEST_ODM_AI=0 leaves it out.
ODM_AI_TAR="$STAGE/oplus_odm_ai.tar"
if [ "${ONEOS_GUEST_ODM_AI:-1}" = 1 ] && [ -f "$ODM_AI_TAR" ] && [ ! -L "$ODM_AI_TAR" ]; then
    ODM_AI="$STAGE/odm_ai"
    st="$(stat -c %s:%Y "$ODM_AI_TAR" 2>/dev/null)"
    if [ -f "$ODM_AI/.from_tar" ] && [ "$(cat "$ODM_AI/.from_tar" 2>/dev/null)" = "$st" ] &&
            [ -f "$ODM_AI/lib64/libaiboost.so" ]; then
        ok=1
    else
        ok=1
        "$BB" tar -tvf "$ODM_AI_TAR" 2>/dev/null | "$BB" awk 'substr($1, 1, 1) != "-" && substr($1, 1, 1) != "d" { bad = 1 } / -> / { bad = 1 } END { exit bad }' || ok=0
        "$BB" tar -tf "$ODM_AI_TAR" 2>/dev/null | "$BB" awk '{ n = $0; sub(/^\.\//, "", n) } n == "" { next }
            n !~ /^lib64(\/[A-Za-z0-9_][A-Za-z0-9._-]*)*\/?$/ || n ~ /(^|\/)\.\.?(\/|$)/ { bad = 1 } END { exit bad }' || ok=0
        if [ $ok = 1 ]; then
            rm -rf "$ODM_AI" && mkdir -p "$ODM_AI" && "$BB" tar -xf "$ODM_AI_TAR" -C "$ODM_AI" &&
                [ -z "$(find "$ODM_AI" ! -type f ! -type d -print -quit)" ] && [ -f "$ODM_AI/lib64/libaiboost.so" ] || ok=0
            [ $ok = 1 ] && printf '%s\n' "$st" > "$ODM_AI/.from_tar"
        fi
    fi
    if [ $ok = 1 ]; then
        find "$ODM_AI" -type d -exec chmod 755 {} + ; find "$ODM_AI" -type f -exec chmod 644 {} +
        $BB chcon -R u:object_r:vendor_file:s0 "$ODM_AI" 2>/dev/null || true
        ODM_AI_OV="$STAGE/odm_ai_ov"
        ODM_AI_SRC="$ODM_AI"
        if [ ! -L "$ODM_AI_OV" ] && mkdir -p "$ODM_AI_OV" &&
                { mount | grep -q " $ODM_AI_OV " || $BB mount -t tmpfs -o size=32m,mode=755 tmpfs "$ODM_AI_OV"; }; then
            $BB mount --make-private "$ODM_AI_OV" 2>/dev/null || true
            if rm -rf "$ODM_AI_OV/up" && mkdir -p "$ODM_AI_OV/up" && cp -R "$ODM_AI/lib64" "$ODM_AI_OV/up/" &&
                    [ -f "$ODM_AI_OV/up/lib64/libaiboost.so" ]; then
                chown -R 0:0 "$ODM_AI_OV/up" 2>/dev/null || true
                find "$ODM_AI_OV/up" -type d -exec chmod 755 {} + ; find "$ODM_AI_OV/up" -type f -exec chmod 644 {} +
                $BB chcon -R u:object_r:vendor_file:s0 "$ODM_AI_OV/up" 2>/dev/null || true
                ODM_AI_SRC="$ODM_AI_OV/up"
            fi
        fi
        $BB umount -l "$ROOTFS/odm" 2>/dev/null || true
        if $BB mount -t overlay overlay -o "ro,lowerdir=$ODM_AI_SRC:/odm" "$ROOTFS/odm"; then
            $BB mount --make-rslave "$ROOTFS/odm" 2>/dev/null || true
            echo "OPPO AI engine: odm/lib64/libaiboost.so and its delegates over the guest's /odm (read-only overlay)"
        else
            $BB mount --bind /odm "$ROOTFS/odm" && $BB mount --make-rslave "$ROOTFS/odm" 2>/dev/null
            echo "!!! OPPO AI engine: overlay on the guest's /odm refused; One UI's /odm as before"
        fi
    else
        echo "!!! OPPO AI engine: oplus_odm_ai.tar is not plain lib64 files; left out"
    fi
fi
# apexd is a HOST daemon: it reports the Samsung apex set (/system/apex,
# /system_ext/apex, /vendor/apex) to the container system_server, which then
# tries to parse those exact paths inside this namespace. Keep the apex
# directories identical to what host apexd sees (an empty tmpfs or the GSI's
# own .capex layout makes PMS abort with "Unable to parse" at boot).
# OneOS: resolve system_ext inside the rootfs. In a GSI it is an absolute
# symlink (/system/system_ext), which in this (host) namespace points at the
# HOST's /system_ext, so the bind used to land on the host's own apex dir and
# the guest kept its own: PackageManagerService then died parsing
# /system_ext/apex/com.android.compos.apex, which host apexd reports but the
# guest's tree does not have.
GUEST_SYSTEM_EXT="$ROOTFS/system_ext"
{ [ -L "$GUEST_SYSTEM_EXT" ] || [ "$SEXT_MOUNT" = 1 ]; } && GUEST_SYSTEM_EXT="$ROOTFS/system/system_ext"
# product the same way, the other way round: ColorOS and Pixel images have
# system/product and an absolute link /product -> /system/product; others
# have /product and system/product -> /product, which in this namespace is One
# UI's /product (see host_part_mounts at the top).
GUEST_PRODUCT="$ROOTFS/system/product"
[ -L "$GUEST_PRODUCT" ] && GUEST_PRODUCT="$ROOTFS/product"
ONEUI95_IMAGE=0
if grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' "$ROOTFS/system/build.prop" 2>/dev/null; then
    ONEUI95_IMAGE=1
fi
ONEUI95_FOLD8=0
if [ "$ONEUI95_IMAGE" = 1 ] && case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac && [ "${ONEOS_GUEST_FORM:-fold}" = fold ]; then
    ONEUI95_FOLD8=1
fi
# Experimental tester builds only (0.5.35-oneui8test1; root starts this pair only with ONEOS_A17_ON_A16=1):
# a One UI image of Android 17 (SDK 37, One UI 9.5) on a phone still on One UI 8.0/8.5 (SDK 36). Read here,
# before guest_props.sh add gives the session the image's Android version. The set's camera ABI patches carry
# One UI 9.0's camera transaction codes, and One UI 8's cameraserver numbers ICameraService its own way: a
# call would land on another method. So the camera is off in such a session (below: the image's Samsung
# Camera hidden, the A series' camera not bound, the native camera client patches not bound; guest_props.sh
# sets config.disable_cameraservice so the guest's CameraManager never connects to One UI's cameraserver).
A17_ON_A16=0
A16_CAMERA=0
rm -f "$STAGE/a16_camera_on"
# 0.5.51 (owner: ColorOS 17 for the S22s too): also another Android 17 image whose set brings the image's own
# Android 17 modules for a One UI 8 phone (x9u-in-1105-a16: uprobestats_payload.img and the rest, the
# connectivity library, One UI 8's camera codes). Other Android 17 images on Android 16 phones (OxygenOS 17 Pad
# on the tablets) keep their own way, unchanged.
HSDK_NOW=$(getprop ro.build.version.sdk)
GSDK_IMG=$(sed -n 's/^ro.build.version.sdk=//p' "$ROOTFS/system/build.prop" 2>/dev/null | tail -n 1)
if { { [ "$HSDK_NOW" = 35 ] && { [ "$GSDK_IMG" = 36 ] || [ "$GSDK_IMG" = 37 ]; }; } ||
     { [ "$HSDK_NOW" = 36 ] && [ "$GSDK_IMG" = 37 ]; }; } &&
   { grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null || [ -f "$STAGE/uprobestats_payload.img" ]; }; then
    A17_ON_A16=1
    # 0.5.39: a set with framework_patched_oneui8.jar (patches/a16_camera.py: the same jar with One UI 8's
    # camera codes, switcher/patches/host_camera_oneui8.txt, read on the S22 Ultra) turns the camera on:
    # bound in place of framework_patched.jar, the image's Samsung Camera kept, config.disable_cameraservice
    # not set (guest_props.sh reads $STAGE/a16_camera_on). ONEOS_A16_CAMERA=0 keeps it off.
    # 0.5.45: One UI 8.5 (S23 FE 8a093c12, A35 5434447d) is Android 16 QPR2: its cameraserver takes One UI 9.0's
    # CameraCompatibilityInfo where One UI 8 has the int, so the One UI 8 jar's calls failed there (a
    # NullPointerException on every getCameraCharacteristics; Samsung's video call engine restarted ~2,000 times).
    # framework_patched_oneui85.jar (host_camera_oneui85.txt) on such a phone; without it the camera stays off.
    A16_OUI=$(getprop ro.build.version.oneui); case "$A16_OUI" in ''|*[!0-9]*) A16_OUI=0 ;; esac
    A16_JAR=framework_patched_oneui8.jar; A16_NAME="One UI 8"
    [ "$A16_OUI" -lt 80000 ] && A16_JAR=framework_patched_oneui7.jar && A16_NAME="One UI 7"
    [ "$A16_OUI" -ge 80500 ] && A16_JAR=framework_patched_oneui85.jar && A16_NAME="One UI 8.5"
    if [ -f "$STAGE/$A16_JAR" ] && [ "${ONEOS_A16_CAMERA:-1}" = 1 ] &&
       awk -v j="$A16_JAR" '/^#/ { next } $2 == j { f = 1 } END { exit !f }' "$STAGE/guards.txt"; then
        A16_CAMERA=1
        CAM_FW=$A16_JAR
        : > "$STAGE/a16_camera_on"
        echo "Experimental One UI 9.5 on One UI 8 (SDK 36, One UI $A16_OUI): camera on, $A16_NAME's camera codes ($A16_JAR)"
    else
        echo "Experimental One UI 9.5 on One UI 8 (SDK 36, One UI $A16_OUI): camera off (no $A16_JAR in this set)"
    fi
fi
# Nothing OS 5 on One UI 8 (pull request #416 by ItsJustJoshDev, set nothing-a-a16, the Galaxy S22 series): the
# Asteroids image (Nothing's nt-telephony-common.jar) in an A17_ON_A16 session. Its own steps below run only then.
NT_A16=0
if [ "$A17_ON_A16" = 1 ] && { [ -f "$ROOTFS/system_ext/framework/nt-telephony-common.jar" ] ||
       [ -f "$ROOTFS/system/system_ext/framework/nt-telephony-common.jar" ]; }; then
    NT_A16=1
    echo "Nothing OS 5 on One UI 8 (SDK 36): Samsung IMS without overlayfs, read-only ims-ext-common and qti-telephony-utils"
fi
# The boot splash (OneOSBootStatus) runs on One UI 8's runtime while the session's SDK prop says 37: it
# draws the icon only when this marker is there (oneui8test13; its font map load aborts on Android 16).
rm -f "$STAGE/data/oneos_a17_on_a16"
[ "$A17_ON_A16" = 1 ] && mkdir -p "$STAGE/data" && : > "$STAGE/data/oneos_a17_on_a16"
# The Galaxy Tab S9 FE (pull request #371): hardware-specific support (LCD brightness,
# Exynos camera compat, Himax TDDI) runs only for TAB_S9_FE_HOST / ONEUI95_TAB_S9_FE.
# Generic Galaxy Tab One UI 9.5 identity (device_category_tablet, tablet floating
# features, HoneyBoard category reset) runs for every Galaxy Tab (TAB_HOST / ONEUI95_TAB).
TAB_S9_FE_HOST=0
case "${ONEOS_PROFILE:-}:$(getprop ro.product.model)" in
    tab-s9-fe:*|tab-s9-fe-5g:*|*:SM-X51*) TAB_S9_FE_HOST=1 ;;
esac
ONEUI95_TAB_S9_FE=0
[ "$ONEUI95_IMAGE" = 1 ] && [ "$TAB_S9_FE_HOST" = 1 ] && ONEUI95_TAB_S9_FE=1
TAB_HOST=0
case "${ONEOS_PROFILE:-}:$(getprop ro.product.model)" in
    tab-*:*|*:SM-X*) TAB_HOST=1 ;;
esac
ONEUI95_TAB=0
[ "$ONEUI95_IMAGE" = 1 ] && [ "$TAB_HOST" = 1 ] && ONEUI95_TAB=1
for d in "$GUEST_SYSTEM_EXT" "$GUEST_PRODUCT"; do
    if [ -L "$d" ] || [ ! -d "$d" ]; then
        echo "ERROR: ${d#$ROOTFS/} in the guest image is a link or missing (system_ext and product: one real folder each); not starting the guest"
        exit 3
    fi
done
# Signal bars in a guest without ColorOS's OplusSignalSmooth (run 43, Pixel):
# Samsung's RIL sends the guest no signal strength indication and AOSP polls
# only for opportunistic subscriptions, so both SIMs kept the all-invalid value
# read right after RADIO_POWER on (level 0 all session). TeleService's own
# TelephonyComponentFactory injection loads oneos-telephony.jar
# (scripts/make-overlays.sh), whose OneOSSignalPoll sends GET_SIGNAL_STRENGTH
# every 20 s with the screen on: the jar goes in a read-only overlay layer on
# the guest's system_ext below (the injection takes a jar only on a read-only
# mount under /system, /product or /system_ext), OneOSPhoneInjection.apk in its
# /oem/overlay names it. Only on the telephony-common.jar and TeleService.apk
# the jar was built and checked against (oneos-telephony.sha256): a stale RRO
# would replace another image's own injection config. The oplus jar is tested
# here directly (GUEST_OTC is set further down). ONEOS_GUEST_SIGNAL_POLL=0
# leaves it out.
INJ=0
if [ -d "$GUEST_SYSTEM_EXT" ] && [ ! -f "$GUEST_SYSTEM_EXT/framework/oplus-telephony-common.jar" ]; then
    if [ "${ONEOS_GUEST_SIGNAL_POLL:-1}" != 1 ]; then
        echo "Signal poll: off (ONEOS_GUEST_SIGNAL_POLL=0)"
    elif [ -f "$STAGE/oneos-telephony.jar" ] && [ -f "$STAGE/OneOSPhoneInjection.apk" ] && [ -f "$STAGE/oneos-telephony.sha256" ]; then
        INJ=1
        inj_n=0
        while read -r inj_sum inj_rel; do
            inj_n=$((inj_n + 1))
            [ -n "$inj_rel" ] && [ "$($BB sha256sum "$ROOTFS/$inj_rel" 2>/dev/null | cut -d' ' -f1)" = "$inj_sum" ] ||
                { INJ=0; echo "Signal poll: off ($inj_rel is not the file oneos-telephony.jar was built for)"; }
        done < "$STAGE/oneos-telephony.sha256"
        [ "$inj_n" = 2 ] || { INJ=0; echo "Signal poll: off (oneos-telephony.sha256 has $inj_n lines, 2 expected)"; }
    else
        echo "Signal poll: oneos-telephony.jar, .sha256 or OneOSPhoneInjection.apk not staged (make-overlays.sh builds them only for an image they fit)"
    fi
fi
# HIDL. libhidlbase uses hwservicemanager only when one of its binaries is
# there (system/system_ext/bin, system_ext/bin or system/bin; access() only,
# nothing runs it). Infinity-X is built for a phone without HIDL: its
# system/bin/hwservicemanager links to a system_ext file it does not ship, so
# every guest process took HIDL for absent. On the S23's HIDL-only display
# composer its surfaceflinger aborted ("failed to get hwcomposer service") and
# audioserver found no audio HAL (S23 Ultra session 99ef8224). One UI's
# hwservicemanager serves /dev/hwbinder to the guest as to the images that
# ship one (ColorOS), so an empty file at system_ext/bin/hwservicemanager in
# the overlay below lets the guest's HIDL clients ask it. Only when the image
# has none, One UI runs hwservicemanager, and this phone's vendor manifest
# declares no AIDL display composer or no AIDL audio HAL (as return_to_oneui.sh
# reads it): elsewhere the guests without one (Pixel) keep running as they do.
# The radio too (0.4.74): the MediaTek A07/A16 4G/A17 have AIDL display and audio
# but only HIDL android.hardware.radio@1.6 (IRadio/slot1), so Infinity-X asked for
# it "without hwservicemanager" and showed no SIM, greyed SIM settings and no calls
# or SMS (A07 9de07236, 4e47fe7c), while ColorOS and HyperOS, which ship
# hwservicemanager, found it. Counted only when the vendor declares the HIDL radio
# and no AIDL radio (android.hardware.radio.sim).
HWSM=0
HWSM_WHY=""
"$BB" grep -rqs 'android.hardware.graphics.composer3' /vendor/etc/vintf/ || HWSM_WHY="display composer"
"$BB" grep -rqs 'android.hardware.audio.core' /vendor/etc/vintf/ || HWSM_WHY="${HWSM_WHY:+$HWSM_WHY and }audio HAL"
VM_AIDL=no
VM_HIDL=no
"$BB" grep -rqs 'android.hardware.radio.sim' /vendor/etc/vintf/ && VM_AIDL=yes
"$BB" grep -rqsE '<name>android\.hardware\.radio</name>' /vendor/etc/vintf/ && VM_HIDL=yes
[ $VM_AIDL = no ] && [ $VM_HIDL = yes ] && HWSM_WHY="${HWSM_WHY:+$HWSM_WHY and }radio HAL"
# The image has no hwservicemanager of its own and One UI runs one.
hwsm_fits() {
    [ -d "$GUEST_SYSTEM_EXT/bin" ] &&
        [ ! -e "$GUEST_SYSTEM_EXT/bin/hwservicemanager" ] && [ ! -L "$GUEST_SYSTEM_EXT/bin/hwservicemanager" ] &&
        { [ -L "$ROOTFS/system/bin/hwservicemanager" ] || [ ! -e "$ROOTFS/system/bin/hwservicemanager" ]; } &&
        pidof hwservicemanager >/dev/null
}
# 0.4.87: the manifest text did not say it on the phones it was written for.
# Infinity-X on the A07 (721f435a) and the A15 (be9415c0), both on 0.4.83, got no
# marker and no line about it, and asked for IRadio/slot1 "without
# hwservicemanager" as before: no SIM all session. No report has the manifest
# files, so which half of the test fails there is not known (a second manifest
# for another model in the same folder would do it). When the manifest gives no
# reason, the running services are asked instead: One UI's rild stays up through
# the switch, so the radio is HIDL-only when no AIDL IRadioSim/slot1 is
# registered and hwservicemanager lists an IRadio. If lshal lists nothing at
# all, a running rild without an AIDL service counts the same. The line says
# what all four saw, marker or not.
if [ -z "$HWSM_WHY" ] && hwsm_fits; then
    RA=$("$BB" timeout 10 /system/bin/service check android.hardware.radio.sim.IRadioSim/slot1 2>/dev/null)
    case "$RA" in
        *"not found"*) RA=no ;;
        *found*) RA=yes ;;
        *) RA=unknown ;;
    esac
    RH=unknown
    if [ $RA = no ]; then
        HL=$("$BB" timeout 10 /system/bin/lshal list -i --types=b 2>/dev/null)
        if echo "$HL" | "$BB" grep -qE 'android\.hardware\.radio@[0-9.]+::IRadio/'; then
            RH=yes
        elif echo "$HL" | "$BB" grep -q '::I'; then
            RH=no
        fi
    fi
    if [ $RA = no ] && [ $RH = yes ]; then
        HWSM_WHY="radio HAL"
    elif [ $RA = no ] && [ $RH = unknown ] && [ "$(getprop init.svc.ril-daemon 2>/dev/null)" = running ]; then
        HWSM_WHY="radio HAL"
    fi
    echo "HIDL: this image has no hwservicemanager and One UI runs one. Radio by its services: AIDL $RA, HIDL $RH; by the vendor manifest: AIDL $VM_AIDL, HIDL $VM_HIDL${HWSM_WHY:+ (HIDL-only: the marker is set)}"
fi
if [ -n "$HWSM_WHY" ] && hwsm_fits; then
    HWSM=1
fi
# --- Samsung's IMS stack in the guest (ONEOS_GUEST_SEC_IMS=1) ----------------
# VoLTE on a Samsung phone is the system app com.sec.imsservice (the SIP stack
# is its libsec-ims.so). It reaches the modem through the vendor HAL channel
# vendor.samsung.hardware.radio.channel.ISehRadioChannel/imsd and the host
# daemon imsd over /dev/socket/imsd; both survive the switch (the guest sees
# the host's /dev), the app does not: it dies with One UI's framework, so every
# guest ran calls on 3G and a VoLTE-only carrier (T-Mobile US) got none. The
# app is a plain android.telephony.ims.ImsService (BIND_IMS_SERVICE), so the
# guest's telephony can bind it like its own. Nothing of it is shipped: every
# One UI build has its own, so it is taken from THIS phone's One UI at every
# prepare, read from /system and copied into $STAGE/secims, a lower layer of
# the guest's system_ext (below): the APK as a system_ext priv-app with its
# privapp-permissions list, its library jars with their XMLs, the three native
# libraries (the system linker namespace searches /system_ext/lib64). The 33
# Samsung-only framework classes it needs (307 with what they pull in: Sem*
# managers, CSC features, the HAL stubs) come from One UI's own framework.jar,
# handed to it as the optional library "secimshttpclient" that the app's
# manifest already declares and One UI does not define; the guest's boot
# classes win on every duplicate name, so only the Samsung classes load from
# it. The guest's package manager takes this Samsung-signed package into
# android.uid.system only from this staged path (a services.jar carve-out,
# scripts/make-overlays.sh patches/guest_sec_ims_signature.py; recorded as the
# secims word in guards.txt). Off unless ONEOS_GUEST_SEC_IMS=1.
SEC_IMS=0
SECIMS="$STAGE/secims"
rm -f "$STAGE/data/oneos_sec_ims"
sec_ims_off() { echo "Samsung IMS in the guest: off ($1)"; rm -rf "$SECIMS" 2>/dev/null; }
sec_ims_stage() {
    st=$(for f in /system/priv-app/imsservice/imsservice.apk /system/framework/imsmanager.jar \
        /system/framework/rcsopenapi.jar /system/framework/framework.jar \
        /system/lib64/libsec-ims.so /system/lib64/libresampler_ims.so /system/lib64/libaresdns.so \
        /system/etc/permissions/privapp-permissions-com.sec.imsservice.phone.xml \
        /system/lib64/lib.engmodejni.samsung.so /system/etc/public.libraries-engmodejni.samsung.txt \
        /system/framework/vsimmanager.jar /system/framework/EpdgManager.jar; do
        if [ -e "$f" ]; then stat -c '%n %s %Y' "$f"; else echo "$f absent"; fi
    done | sha256sum | cut -d' ' -f1)
    if [ -f "$SECIMS/.stamp" ] && [ "$(cat "$SECIMS/.stamp" 2>/dev/null)" = "$st" ]; then
        echo "Samsung IMS in the guest: staged set unchanged ($(du -sk "$SECIMS" 2>/dev/null | cut -f1) KB cached)"
        return 0
    fi
    rm -rf "$SECIMS"
    mkdir -p "$SECIMS/priv-app/OneOSSecIms" "$SECIMS/framework" "$SECIMS/lib64" "$SECIMS/etc/permissions" || return 1
    cp /system/priv-app/imsservice/imsservice.apk "$SECIMS/priv-app/OneOSSecIms/" || return 1
    cp /system/framework/imsmanager.jar /system/framework/rcsopenapi.jar "$SECIMS/framework/" || return 1
    cp /system/framework/framework.jar "$SECIMS/framework/oneos-secims-compat.jar" || return 1
    cp /system/lib64/libsec-ims.so /system/lib64/libresampler_ims.so /system/lib64/libaresdns.so "$SECIMS/lib64/" || return 1
    # The app's privileged-permission list, under whatever name this One UI has it (0.5.11: One UI 8
    # has no ...imsservice.phone.xml, and every One UI 8 phone on OxygenOS ran without Samsung IMS:
    # no VoLTE calls, no SMS on IMS-only networks; S22 a689f9c5, S23 FE 013daff6, 38 reports). None
    # is fine: the guest runs with ro.control_privapp_permissions=log (oneos_switch.sh), which grants
    # and only logs a privileged permission no list names.
    pl=""
    for x in /system/etc/permissions/privapp-permissions-com.sec.imsservice*.xml; do
        [ -f "$x" ] || continue
        cp "$x" "$SECIMS/etc/permissions/" || return 1
        pl="$pl ${x##*/}"
    done
    echo "Samsung IMS in the guest: privileged-permission list${pl:- none on this One UI (granted under log mode)}"
    # Samsung's EngineeringModeManager (in the framework classes above) loads
    # lib.engmodejni.samsung.so; without it the app died at start (F8U test5:
    # UnsatisfiedLinkError, after the class loader fix). Public through One UI's
    # own list for it, which the guest reads from system_ext/etc like /system/etc.
    if [ -f /system/lib64/lib.engmodejni.samsung.so ] && [ -f /system/etc/public.libraries-engmodejni.samsung.txt ]; then
        mkdir -p "$SECIMS/etc" &&
            cp /system/lib64/lib.engmodejni.samsung.so "$SECIMS/lib64/" &&
            cp /system/etc/public.libraries-engmodejni.samsung.txt "$SECIMS/etc/" || return 1
    fi
    # Libraries the manifest lists as not required: along when One UI has them.
    for lib in vsimmanager EpdgManager; do
        [ -f "/system/framework/$lib.jar" ] && { cp "/system/framework/$lib.jar" "$SECIMS/framework/" || return 1; }
    done
    # The library XMLs name the guest's copies. Each Samsung library gets its own
    # class loader, which sees only the libraries it depends on: imsmanager's
    # com.sec.ims.util.DeviceCategory needs android.os.SemSystemProperties, so
    # without the dependency on secimshttpclient (One UI's framework classes) the
    # app died at start with NoClassDefFoundError and Android stopped restarting
    # it (F8U, Find N6 global, 0.4.38 test4: no IMS, no SMS).
    for pair in imsmanager:imsmanager.jar rcsopenapi:rcsopenapi.jar secimshttpclient:oneos-secims-compat.jar \
                vsimmanager:vsimmanager.jar EpdgManager:EpdgManager.jar; do
        [ -f "$SECIMS/framework/${pair#*:}" ] || continue
        dep=' dependency="secimshttpclient"'
        [ "${pair%%:*}" != secimshttpclient ] || dep=''
        printf '<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <library name="%s" file="/system_ext/framework/%s"%s/>\n</permissions>\n' \
            "${pair%%:*}" "${pair#*:}" "$dep" > "$SECIMS/etc/permissions/${pair%%:*}_library.xml" || return 1
    done
    # Make the guest advertise IMS support. An AOSP-based guest (Infinity-X, the
    # Pixels) only starts ImsResolver when the device has FEATURE_TELEPHONY_IMS;
    # without it PhoneFactory logs "IMS is not supported on this device, skipping
    # ImsResolver" and the staged app is installed but never bound (report
    # 707642218d0049a0: S24 Ultra on Infinity-X, calls stayed on 3G/failed).
    # system_ext/etc/permissions is scanned for <feature>. One UI/ColorOS images
    # already declare it, so this is a no-op there.
    printf '<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <feature name="android.hardware.telephony.ims"/>\n</permissions>\n' \
        > "$SECIMS/etc/permissions/oneos-telephony-ims.xml" || return 1
    find "$SECIMS" -type d -exec chmod 755 {} + && find "$SECIMS" -type f -exec chmod 644 {} + || return 1
    $BB chcon -h -R u:object_r:system_file:s0 "$SECIMS" 2>/dev/null || true
    $BB chcon -h u:object_r:system_lib_file:s0 "$SECIMS"/lib64/*.so 2>/dev/null || true
    printf '%s\n' "$st" > "$SECIMS/.stamp" || return 1
    return 0
}
# Bind the staged Samsung IMS tree onto the guest's system_ext (made writable by
# the overlay below) a file at a time, rather than adding $SECIMS as a second
# overlay lower layer: some kernels (Galaxy S24 Ultra, report 8fe87c0c9064a2a2)
# reject an overlay with more than one lower dir (mount ... : Invalid argument).
# Samsung IMS on a system_ext without overlayfs (the android12-5.10 kernels refuse both overlay forms): its
# mount points, each in a bound copy of its folder (only names the image lacks), then sec_ims_bind.
sec_ims_farm_bind() {
        secims_farm_ok=1
        if [ ! -e "$GUEST_SYSTEM_EXT/priv-app/OneOSSecIms" ]; then
            farm_dir "$GUEST_SYSTEM_EXT/priv-app" "$STAGE/sysext_secims_privapp_farm" OneOSSecIms/ || secims_farm_ok=0
        fi
        for d in framework lib64 etc etc/permissions; do
            [ $secims_farm_ok = 1 ] && [ -d "$SECIMS/$d" ] || continue
            [ -d "$GUEST_SYSTEM_EXT/$d" ] || continue
            pts=""
            for f in "$SECIMS/$d"/*; do
                [ -f "$f" ] || continue
                bn=${f##*/}
                [ -e "$GUEST_SYSTEM_EXT/$d/$bn" ] || pts="$pts $bn"
            done
            if [ -n "$pts" ]; then
                dn=$(echo "$d" | tr '/' '_')
                # shellcheck disable=SC2086
                farm_dir "$GUEST_SYSTEM_EXT/$d" "$STAGE/sysext_secims_${dn}_farm" $pts || { secims_farm_ok=0; break; }
            fi
        done
        if [ $secims_farm_ok = 1 ] && sec_ims_bind; then
            for _sd in priv-app framework lib64 etc etc/permissions; do
                [ -d "$GUEST_SYSTEM_EXT/$_sd" ] && $BB mount -o remount,bind,ro "$GUEST_SYSTEM_EXT/$_sd" 2>/dev/null || true
            done
            SECIMS_BOUND=1
        else
            SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"
            echo "Samsung IMS in the guest: off (system_ext without overlayfs: its bound copies failed)"
        fi
}
# Only empty mount points are created in the overlay's tmpfs upper; the content
# stays on the staged copy. The return path unmounts every mount under the stage.
sec_ims_bind() {
    local gse="$GUEST_SYSTEM_EXT" n=0 f t d
    mkdir -p "$gse/priv-app/OneOSSecIms" || return 1
    $BB mount --bind "$SECIMS/priv-app/OneOSSecIms" "$gse/priv-app/OneOSSecIms" || return 1
    $BB mount --make-rslave "$gse/priv-app/OneOSSecIms" 2>/dev/null || true
    for d in framework lib64 etc etc/permissions; do
        [ -d "$SECIMS/$d" ] || continue
        mkdir -p "$gse/$d" || return 1
        for f in "$SECIMS/$d"/*; do
            [ -f "$f" ] || continue
            t="$gse/$d/$(basename "$f")"
            [ -e "$t" ] || : > "$t" || return 1
            $BB mount --bind "$f" "$t" || return 1
            $BB mount --make-rslave "$t" 2>/dev/null || true
            $BB mount -o remount,bind,ro "$t" 2>/dev/null || true
            n=$((n + 1))
        done
    done
    echo "Samsung IMS in the guest: staged set bind-mounted onto $gse (OneOSSecIms priv-app + $n files; this kernel rejects a second overlay lower layer)"
    return 0
}
# Samsung IMS's mount points in an overlay's own layer (0.4.43): the read-only (signal
# poll) overlay of HyperOS, Infinity-X and Nothing OS takes no mkdir or new file later,
# so sec_ims_bind had nowhere to bind and IMS was off on all three (calls and SMS on
# VoLTE-only networks: reports 4e9c9333, 71a26ead, c70e1b54 on 0.4.40). Empty files,
# so the overlay's 1 MB tmpfs is enough; only names the image does not have itself.
secims_mountpoints() {
    local up="$1" d f
    mkdir -p "$up/priv-app/OneOSSecIms" || return 1
    for d in framework lib64 etc etc/permissions; do
        [ -d "$SECIMS/$d" ] || continue
        for f in "$SECIMS/$d"/*; do
            [ -f "$f" ] || continue
            [ -e "$GUEST_SYSTEM_EXT/$d/$(basename "$f")" ] && continue
            mkdir -p "$up/$d" && : > "$up/$d/$(basename "$f")" || return 1
        done
    done
    find "$up" -type d -exec chmod 755 {} + 2>/dev/null
    $BB chcon -R u:object_r:system_file:s0 "$up/priv-app" 2>/dev/null || true
    for d in framework etc; do [ -d "$up/$d" ] && $BB chcon -R u:object_r:system_file:s0 "$up/$d" 2>/dev/null; done
    [ -d "$up/lib64" ] && $BB chcon -R u:object_r:system_lib_file:s0 "$up/lib64" 2>/dev/null
    return 0
}
if [ "${ONEOS_GUEST_SEC_IMS:-0}" = 1 ]; then
    secims_missing=""
    for f in /system/priv-app/imsservice/imsservice.apk /system/framework/framework.jar /system/framework/imsmanager.jar \
             /system/framework/rcsopenapi.jar /system/lib64/libsec-ims.so /system/lib64/libresampler_ims.so \
             /system/lib64/libaresdns.so; do
        [ -f "$f" ] || secims_missing="$secims_missing $f"
    done
    if [ ! -d "$GUEST_SYSTEM_EXT" ]; then sec_ims_off "the guest has no system_ext"
    # A One UI image brings its own Samsung IMS (0.5.23): the phone's imsmanager.jar under the image's newer
    # imsservice crashed it in a loop (One UI 9.5 on a One UI 9 A56: NoSuchMethodError ImsProfile.isIpSecVerificationEnabled,
    # 260 crashes in 10 minutes with a dump each, three cores busy, the phone throttling).
    elif grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
        sec_ims_off "this system is a One UI image with its own Samsung IMS"
    # A Wi-Fi-only Galaxy (Tab S9 FE SM-X510: ro.radio.noril=yes, ro.carrier=wifi-only, no rild or
    # libsec-ril.so) has no modem for IMS to reach; the guest's com.sec.imsservice still bound and died in
    # a loop (NoSuchFieldError Build$VERSION.SEM_INT under OxygenOS 16, about one crash a second).
    elif [ "$(getprop ro.radio.noril)" = yes ] || [ "$(getprop ro.radio.noril)" = true ] || [ "$(getprop ro.radio.noril)" = 1 ] || \
         [ "$(getprop ro.carrier)" = wifi-only ]; then
        sec_ims_off "this device is Wi-Fi only (ro.radio.noril=$(getprop ro.radio.noril), ro.carrier=$(getprop ro.carrier)): no modem for IMS"
    elif [ -L "$SECIMS" ]; then echo "ERROR: $SECIMS is a symlink; not starting the guest"; exit 3
    # Only the sets whose services.jar carries the carve-out can keep the
    # Samsung-signed package in android.uid.system; on the others the guest's
    # scan drops it and calls stay on 3G with nothing in the log to say why.
    # Say it here instead of staging 40 MB the guest will throw away.
    elif ! grep '^#' "$STAGE/guards.txt" | grep -qw secims; then
        sec_ims_off "this system's overlays were built without the secims carve-out (guards.txt): the guest would drop com.sec.imsservice"
    elif [ -n "$secims_missing" ]; then sec_ims_off "this One UI lacks$secims_missing"
    elif [ -f /system/etc/permissions/secimshttpclient_library.xml ] || [ -f /system_ext/etc/permissions/secimshttpclient_library.xml ]; then
        sec_ims_off "this One UI defines the secimshttpclient library itself; the compat jar needs that name"
    elif sec_ims_stage; then
        SEC_IMS=1
        touch "$STAGE/data/oneos_sec_ims"
        echo "Samsung IMS in the guest: staged from this One UI ($(du -sk "$SECIMS" 2>/dev/null | cut -f1) KB: $(ls "$SECIMS/framework" | tr '\n' ' ')$(ls "$SECIMS/lib64" | tr '\n' ' '))"
    else
        sec_ims_off "copy from /system failed"
    fi
else
    rm -rf "$SECIMS" 2>/dev/null
fi
# --- Samsung Camera in the guest (staged $STAGE/samcam_build) ------------------
# Nothing OS's own camera needs Nothing's camera HAL; this phone's HAL and
# camera service are Samsung's, which the guest already uses. So One UI's
# camera app runs in the guest instead: its APK rewritten on the server so that
# the Samsung (sem*) members of platform classes that a non-Samsung framework
# lacks go to static shims, its two library jars likewise, and the One UI
# classes it reaches (Sem* managers, floating/CSC features, MotionPhoto) in
# oneos-camera-compat.jar, handed to it as its optional library
# worker_wrapper_compat (switcher/samsung-camera.md). The app, the jars and
# their permission files go onto the guest's system_ext (empty mount points in
# that overlay's tmpfs layer, which may be the read-only one the signal poll
# needs). What its native code opens by One UI's own paths goes onto the
# guest's /system, through a read-only overlay of its own: the 101 native
# libraries (bound from One UI's /system/lib64; two from Samsung's imagecodec
# APEX are staged copies), /system/cameradata, /system/saiv and
# floating_feature.xml (also at /system_ext/etc, where the compat copy of
# SemFloatingFeature reads it). Only with the staged files;
# ONEOS_GUEST_SAMSUNG_CAMERA=0 leaves it out.
SAMCAM=0
SAMCAM_SRC="$STAGE/samcam_build"
SAMCAM_BOUND=0
SAMCAM_LIST="$STAGE/samcam_files.txt"
SAMCAM_SH=${ONEOS_TEST_SH:-/system/bin/sh}
# The set's samcam.tar (0.4.35 Nothing OS, 0.4.37 ColorOS), unpacked into
# samcam_build when it is not the one unpacked last (size and time). Each set's
# camera is rewritten against its own image's framework, so only a stage whose
# set brought a samcam.tar takes it (setup moves every other set's files to the
# attic); a samcam_build left from another system stays out.
# 0.4.55: a set that folds and bar phones share (Nothing OS) also carries a bar
# phone's camera, samcam_bar.tar (the Galaxy S26 Ultra's own); a phone (every
# form but fold) takes it. The Z Fold8 Ultra's camera, made for a foldable's two
# screens, had its layout wrong on every bar phone.
SAMCAM_TAR="$STAGE/samcam.tar"
if [ "${ONEOS_GUEST_FORM:-fold}" != fold ] && [ -f "$STAGE/samcam_bar.tar" ] && [ ! -L "$STAGE/samcam_bar.tar" ]; then
    SAMCAM_TAR="$STAGE/samcam_bar.tar"
fi
# 0.5.14: a Galaxy A or M phone takes the A series' own camera (samcam_a.tar, built from the Galaxy
# A36's One UI 9) where the set has one: the flagship's camera on an A phone's sensors needed the crop,
# mode and resolution fixes (fix_a_series_*.py) and still failed in 7 of 14 A36 ColorOS reports.
case "$(getprop ro.product.model)" in
    SM-A*|SM-M*|SM-X51*)
        if [ -f "$STAGE/samcam_a.tar" ] && [ ! -L "$STAGE/samcam_a.tar" ]; then SAMCAM_TAR="$STAGE/samcam_a.tar"; fi ;;
esac
SAMCAM_IMAGE=0
[ -f "$SAMCAM_TAR" ] && [ ! -L "$SAMCAM_TAR" ] && SAMCAM_IMAGE=1
if [ $SAMCAM_IMAGE = 1 ] && [ ! -L "$SAMCAM_SRC" ] && [ "${ONEOS_GUEST_SAMSUNG_CAMERA:-1}" = 1 ]; then
    st="${SAMCAM_TAR##*/}:$(stat -c %s:%Y "$SAMCAM_TAR")"
    if [ "$(cat "$SAMCAM_SRC/.from_tar" 2>/dev/null)" != "$st" ]; then
        rm -rf "$SAMCAM_SRC" && mkdir -p "$SAMCAM_SRC" &&
            $BB tar -xf "$SAMCAM_TAR" -C "$SAMCAM_SRC" && echo "$st" > "$SAMCAM_SRC/.from_tar" &&
            echo "Samsung Camera: the set's ${SAMCAM_TAR##*/} unpacked into $SAMCAM_SRC" ||
            echo "Samsung Camera: ${SAMCAM_TAR##*/} did not unpack"
    fi
fi
# scamera_sdk_util.jar must be OneOS's (scripts/samsung-camera/scamera_util:
# CustomInterfaceHelper's CameraDevice.setParameters sent by SamsungParams).
# One UI's own calls a method no guest framework has ("Fail to set samsung
# parameter"): the HAL never gets samsungcamera=true and runs the camera as a
# third-party app ("Unihal is bypass mode", isSamsungCamera(0); 0.4.55 to
# 0.4.57 bar sets). A log line only.
if [ $SAMCAM_IMAGE = 1 ] && [ ! -L "$SAMCAM_SRC" ] && [ "${ONEOS_GUEST_SAMSUNG_CAMERA:-1}" = 1 ] &&
    [ -f "$SAMCAM_SRC/scamera_sdk_util.jar" ] &&
    ! grep -q 'Lcom/oneos/camera/SamsungParams;' "$SAMCAM_SRC/scamera_sdk_util.jar"; then
    echo "!!! Samsung Camera: scamera_sdk_util.jar is One UI's unpatched one: the camera HAL will treat the camera as a third-party app"
fi
# The camera's JNI libraries, which it loads by name from Java (uses-native-library
# and System.loadLibrary). libs.txt is the closure build-cached.sh derives from
# its native dependencies, which misses them; the Nothing set's (scripts/
# samsung-camera/build.sh) has all 36. Without libMyFilterPlugin the package
# manager gave the camera none of its libraries (NoClassDefFoundError
# oneos/semcompat/Sem; S25+ IN, F8U test1); without libcore2nativeutil its
# preview surface could not be measured and the capture session failed at once
# ("surfaceNativeUtil is null", "Unknown error -2147483648": a black preview, F8U
# test5). Bound from One UI's /system/lib64 only where the guest image has no
# library of that name, so none of the image's own is replaced.
# libAIQSolution_MPI: the night shot's MPI node (NodeFeatureLoader registers
# super_night.mpi.v2 from this phone's cameradata); the S26 Ultra has no such
# library, so libs.txt cannot name it: S25 Ultra 3715fe57, "dlopen failed:
# library libAIQSolution_MPI.camera.samsung.so not found", camera closed.
# libsuperresolutionraw_wrapper_v2 (0.4.81): the same on an S23 Ultra when a
# picture is taken (6c95a630, 0.4.74: preview fine, then "dlopen failed: library
# libsuperresolutionraw_wrapper_v2.camera.samsung.so not found", PostProcessThread
# "load nativeNode(id: 4000200) fail"). With it the other super resolution wrapper
# and the two ArcSoft engines Samsung ships beside them, which the wrappers link;
# their names are not confirmed from an S23 Ultra (the Fold8 has none of the
# four), and a name One UI lacks is left out as always. If the picture still
# fails there, the dlopen line names the next library.
# libDLInterface_aidl (0.5.20): video recording loads it (with libsnap_aidl and the snap HAL's NDK
# interface, which it links) and aborts without it: "Dynamic loading of libDLInterface failed"
# (A36 ColorOS, photo fine, video closed the camera).
SAMCAM_JNI="libDLInterface_aidl.camera.samsung.so libsnap_aidl.snap.samsung.so vendor.samsung.hardware.snap-V3-ndk.so \
    libAEBHDR_wrapper.camera.samsung.so libAIQSolution_MPI.camera.samsung.so libAIQSolution_MPISingleRGB40.camera.samsung.so \
    libDeflickerHDR.camera.samsung.so libDocMagnetEngine.camera.samsung.so \
    libDocRectifyWrapper.camera.samsung.so libDualCamBokehCapture.camera.samsung.so \
    libEventDetector.camera.samsung.so libFaceRestoration.camera.samsung.so libFoodDetector.camera.samsung.so \
    libLttEngine.camera.samsung.so libMyFilter.camera.samsung.so libMyFilterPlugin.camera.samsung.so \
    libPortraitSolution.camera.samsung.so libQREngine.camera.samsung.so libRectify.camera.samsung.so \
    libSDKMoireDetector.spenocr.samsung.so libSDKRecognitionOCR.spenocr.samsung.so \
    libSmartScan.camera.samsung.so libStereoSolution.camera.samsung.so libStride.camera.samsung.so \
    libUltraWideDistortionCorrection.camera.samsung.so libWideDistortionCorrection.camera.samsung.so \
    libagifencoder.quram.so libcommon-jni.vexfwk.samsung.so libcore2nativeutil.camera.samsung.so \
    libexifa.camera.samsung.so libhybridHDR_wrapper.camera.samsung.so libimage_enhancement.arcsoft.so \
    libjpega.camera.samsung.so libsdk-v2-jni.vexfwk.samsung.so libsecimaging.camera.samsung.so \
    libsecimaging_pdk.camera.samsung.so libsimba.cfa.media.samsung.so libsum_jni.media.samsung.so \
    libsume_jni.media.samsung.so libsume_mediabuffer_jni.media.samsung.so \
    libsuperresolutionraw_wrapper_v2.camera.samsung.so libsuperresolution_wrapper_v2.camera.samsung.so \
    libsuperresolution_raw.arcsoft.so libsuperresolution.arcsoft.so"
# libs.txt's names and the JNI libraries bound here, one per line.
samcam_jni_here() { # <lib>: One UI has it, libs.txt does not name it, the image has none of its own
    # A library of the image is never empty; the empty file there is this
    # function's own mount point (samcam_mountpoints), made before the binds
    # ask again (0.4.38 test6: -e saw it, nothing was bound, "file offset ...
    # >= file size: 0 >= 0").
    ! grep -q "^$1 " "$SAMCAM_SRC/libs.txt" && [ -e "/system/lib64/$1" ] &&
        [ ! -s "$ROOTFS/system/lib64/$1" ] && [ ! -L "$ROOTFS/system/lib64/$1" ]
}
# Extra S24 FE / Exynos / device Samsung Camera libraries from host public.libraries-*.txt and /system/lib64:
# One UI ships 60+ camera/PPP/ArcSoft/MultiFrame/SwIsp/HDR/EDEN libraries not present in the
# reference Fold8/S26 Ultra samcam.tar libs.txt; binding every host copy missing from the guest's
# /system/lib64 lets SamsungCamera's PostProcessThread load nodes such as ai_clear_zoom/MultiFrame cleanly.
samcam_extra_libs() {
    {
        for lib in $SAMCAM_JNI; do echo "$lib"; done
        for f in /system/etc/public.libraries-camera.samsung.txt \
                 /system/etc/public.libraries-arcsoft.txt \
                 /system/etc/public.libraries-media.samsung.txt \
                 /system/etc/public.libraries-snap.samsung.txt \
                 /system/etc/public.libraries-quram.txt \
                 /system/etc/public.libraries-spenocr.samsung.txt \
                 /system/etc/public.libraries-vexfwk.samsung.txt \
                 /system/etc/public.libraries-edensdk.samsung.txt; do
            [ -f "$f" ] && awk '{ sub(/#.*/, ""); if ($1 != "") print $1 }' "$f"
        done
        for p in /system/lib64/*.camera.samsung.so \
                 /system/lib64/*.arcsoft.so \
                 /system/lib64/*.media.samsung.so \
                 /system/lib64/*.snap.samsung.so \
                 /system/lib64/*.edensdk.samsung.so \
                 /system/lib64/*.vexfwk.samsung.so \
                 /system/lib64/*.quram.so \
                 /system/lib64/*.spenocr.samsung.so \
                 /system/lib64/*.enhanceX.samsung.so \
                 /system/lib64/libarcsoft_*.so \
                 /system/lib64/libdualcam_portraitlighting*.so \
                 /system/lib64/libseccameracore2.so \
                 /system/lib64/libhigh_dynamic_range_bokeh.so \
                 /system/lib64/libtensorflowLite2_11_0_dynamic_camera.so \
                 /system/lib64/libjxl.so \
                 /system/lib64/libSlowShutter-core.so \
                 /system/lib64/libppvdis_wrapper.so \
                 /system/lib64/libsemimagecrop.so \
                 /system/lib64/libOpenMAXAL.so \
                 /system/lib64/vendor.samsung_slsi.hardware.eden_runtime_aidl-V1-ndk.so; do
            [ -e "$p" ] && echo "${p##*/}"
        done
    } | sort -u | while read -r lib; do
        samcam_jni_here "$lib" && echo "$lib"
    done
}
samcam_libs() {
    {
        awk '{ print $1 }' "$SAMCAM_SRC/libs.txt"
        samcam_extra_libs
    } | sort -u
}
# Android 18 (the preview images) dropped android::Rect::EMPTY_RECT from libui, and
# One UI's libcore2nativeutil needs it: "cannot locate symbol _ZN7android4Rect10EMPTY_RECTE",
# then "surfaceNativeUtil is null" and a black preview (Pixel 18 on the A36, 12-05). A copy of
# it names libc2nrect.so (oneos_c2nrect.so, scripts/samsung-camera/c2nrect: only that symbol,
# and it needs libcamera_metadata.so) in place of libcamera_metadata.so, the same length with
# NUL padding; libcamera_client still brings libcamera_metadata in. Only where the image's libui
# lacks the symbol and One UI's library names libcamera_metadata.so exactly once.
SAMCAM_C2N="$STAGE/samcam_c2n"
samcam_c2n() {
    c2n=/system/lib64/libcore2nativeutil.camera.samsung.so
    rm -rf "$SAMCAM_C2N"
    [ -f "$c2n" ] && [ -f "$ROOTFS/system/lib64/libui.so" ] && [ -s "$STAGE/oneos_c2nrect.so" ] || return 0
    $BB grep -aqF _ZN7android4Rect10EMPTY_RECTE "$ROOTFS/system/lib64/libui.so" && return 0
    $BB grep -aqF _ZN7android4Rect10EMPTY_RECTE "$c2n" || return 0
    g=/system/bin/grep; [ -x "$g" ] || g=grep
    off=$(LC_ALL=C "$g" -aobF libcamera_metadata.so "$c2n" 2>/dev/null | cut -d: -f1)
    case "$off" in ''|*[!0-9]*) echo "Samsung Camera: EMPTY_RECT shim skipped (libcamera_metadata.so at '$off')"; return 0 ;; esac
    mkdir -p "$SAMCAM_C2N" && cp "$c2n" "$SAMCAM_C2N/" &&
        printf 'libc2nrect.so\000\000\000\000\000\000\000\000' | $BB dd of="$SAMCAM_C2N/${c2n##*/}" bs=1 seek="$off" count=21 conv=notrunc 2>/dev/null &&
        [ "$($BB dd if="$SAMCAM_C2N/${c2n##*/}" bs=1 skip="$off" count=13 2>/dev/null)" = libc2nrect.so ] || {
        echo "Samsung Camera: EMPTY_RECT shim failed"; rm -rf "$SAMCAM_C2N"; return 0; }
    chmod 644 "$SAMCAM_C2N/${c2n##*/}" "$STAGE/oneos_c2nrect.so" 2>/dev/null
    $BB chcon u:object_r:system_lib_file:s0 "$SAMCAM_C2N/${c2n##*/}" "$STAGE/oneos_c2nrect.so" 2>/dev/null || true
    echo "Samsung Camera: libcore2nativeutil linked to the EMPTY_RECT shim (image libui lacks it)"
}
samcam_files() {
    # "<sys|sysext> <path under the guest's /system or system_ext> <source>".
    # Native code opens One UI's own paths (/system/cameradata, /system/saiv,
    # /system/etc/floating_feature.xml, libraries by /system/lib64 path; run 12:
    # "Feature file is not valid", the camera's feature list in
    # /system/cameradata), so those go onto the guest's /system as they are.
    echo "sysext priv-app/SamsungCamera/SamsungCamera.apk $SAMCAM_SRC/SamsungCamera.apk"
    # An empty Filter Provider (scripts/samsung-camera/filter_stub): the camera
    # observes One UI's at start and stopped without it (run 16: "Failed to
    # find provider com.samsung.android.provider.filterprovider").
    if [ -f "$SAMCAM_SRC/OneOSSamFilterStub.apk" ]; then echo "sysext app/OneOSSamFilterStub/OneOSSamFilterStub.apk $SAMCAM_SRC/OneOSSamFilterStub.apk"; fi
    # Gallery stand-in (scripts/samsung-camera/gallery_stub): provides com.sec.android.gallery3d.provider2
    # so PostSavingModuleNotifyingComplete completes cleanly (without DRAFT->RECOVERY keeping draft images)
    # and routes quick-view / empty gallery clicks to ColorOS Gallery (com.coloros.gallery3d).
    if [ -f "$STAGE/OneOSGalleryStub.apk" ] && [ ! -d "$ROOTFS/system/priv-app/SecGallery2015" ] && [ ! -d "$ROOTFS/system/app/SecGallery2015" ]; then
        echo "sysext app/OneOSGalleryStub/OneOSGalleryStub.apk $STAGE/OneOSGalleryStub.apk"
    fi
    if [ -f "$SAMCAM_SRC/oneos-samcam-gallery-perms.xml" ]; then
        echo "sysext etc/default-permissions/oneos-samcam-gallery-perms.xml $SAMCAM_SRC/oneos-samcam-gallery-perms.xml"
    fi
    for j in semextendedformat.jar secimaging.jar oneos-camera-compat.jar; do
        echo "sysext framework/$j $SAMCAM_SRC/$j"
    done
    if [ -f "$SAMCAM_SRC/oneos-camera-oneui-compat.jar" ]; then
        echo "sysext framework/oneos-camera-oneui-compat.jar $SAMCAM_SRC/oneos-camera-oneui-compat.jar"
    fi
    echo "sysext etc/floating_feature.xml ${SAMCAM_FF:-/system/etc/floating_feature.xml}"
    echo "sysext etc/permissions/privapp-permissions-com.sec.android.app.camera.xml /system/etc/permissions/privapp-permissions-com.sec.android.app.camera.xml"
    for x in semextendedformat secimaging worker_wrapper_compat; do
        echo "sysext etc/permissions/oneos-samcam-$x.xml $SAMCAM_SRC/oneos-samcam-$x.xml"
    done
    # Its native helpers read hidden framework fields over JNI
    # (libcore2nativeutil: ImageReader$SurfaceImage.mNativeBuffer); One UI's
    # camera may, ours is not platform-signed: "can't find
    # android/graphics/ImageReader.mNativeBuffer", abort (run 17). A system
    # app listed here may use them.
    echo "sysext etc/sysconfig/oneos-samcam-hiddenapi.xml $SAMCAM_SRC/oneos-samcam-hiddenapi.xml"
    # One UI's libraries this phone has: the camera was built from the Z Fold8
    # Ultra's, which loads some only for features this phone's own camera list
    # (cameradata) does not turn on; an S24 Ultra or Z Fold6 has no
    # libAIDeflicker.camera.samsung.so, and the whole camera was off (0.4.36
    # reports 81f8194c, 8d915c9b). samcam_prepare names the ones left out.
    # libcore2nativeutil with the EMPTY_RECT shim (samcam_c2n) wherever it is listed: samcam_a.tar and samcam_bar.tar
    # name it in libs.txt, and this loop bound One UI's own copy, so the shim never applied (Pixel 18 on the A54,
    # 7d8716c5 on 0.5.62: "cannot locate symbol EMPTY_RECT", "surfaceNativeUtil is null", black preview).
    while read -r lib from; do
        case "$from" in
            apex) echo "sys lib64/$lib $SAMCAM_SRC/$lib" ;;
            *)  if [ "$lib" = libcore2nativeutil.camera.samsung.so ] && [ -s "$SAMCAM_C2N/$lib" ]; then
                    echo "sys lib64/$lib $SAMCAM_C2N/$lib"
                elif [ -e "/system/lib64/$lib" ]; then
                    echo "sys lib64/$lib /system/lib64/$lib"
                fi ;;
        esac
    done < "$SAMCAM_SRC/libs.txt"
    samcam_extra_libs | while read -r lib; do
        if [ "$lib" = libcore2nativeutil.camera.samsung.so ] && [ -s "$SAMCAM_C2N/$lib" ]; then
            echo "sys lib64/$lib $SAMCAM_C2N/$lib"
        else
            echo "sys lib64/$lib /system/lib64/$lib"
        fi
    done
    if [ -s "$SAMCAM_C2N/libcore2nativeutil.camera.samsung.so" ]; then echo "sys lib64/libc2nrect.so $STAGE/oneos_c2nrect.so"; fi
    echo "sys etc/floating_feature.xml ${SAMCAM_FF:-/system/etc/floating_feature.xml}"
    for f in "$SAMCAM_SRC"/public.libraries-*.txt; do
        [ -f "$f" ] && echo "sys etc/${f##*/} $f"
    done
    # The camera loads /system/framework/scamera_sdk_util.jar itself for
    # setSamsungParameter (PdkUtil); One UI's calls CameraDevice.setParameters,
    # which a non-Samsung framework lacks, so the set's copy sends the same
    # binder call (scripts/samsung-camera/scamera_util). Without it the HAL got
    # no Samsung parameters and configuring the streams failed (run 15).
    if [ -f "$SAMCAM_SRC/scamera_sdk_util.jar" ]; then echo "sys framework/scamera_sdk_util.jar $SAMCAM_SRC/scamera_sdk_util.jar"; fi
    for d in cameradata saiv; do
        [ -d "/system/$d" ] && echo "sys $d /system/$d"
    done
}
samcam_prepare() {
    echo "Samsung Camera: prepare $(date +%T)"
    [ -f "$SAMCAM_SRC/SamsungCamera.apk" ] && [ -f "$SAMCAM_SRC/libs.txt" ] || return 1
    [ -d /system/cameradata ] || { echo "Samsung Camera: this One UI has no /system/cameradata"; return 1; }
    # The library declarations name the guest's copies. semextendedformat (the
    # one the manifest requires) depends on the other two, so its loader sees
    # the compat classes too.
    printf '<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <library name="semextendedformat" file="/system_ext/framework/semextendedformat.jar" dependency="secimaging:worker_wrapper_compat"/>\n</permissions>\n' \
        > "$SAMCAM_SRC/oneos-samcam-semextendedformat.xml" || return 1
    printf '<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <library name="secimaging" file="/system_ext/framework/secimaging.jar" dependency="worker_wrapper_compat"/>\n    <feature name="com.sec.android.secimaging"/>\n</permissions>\n' \
        > "$SAMCAM_SRC/oneos-samcam-secimaging.xml" || return 1
    # 0.5.62 (S26 Ultra report R1853, ColorOS): this camera's OneUiVersion enum (obfuscated e5.m; HyperOS's camera
    # f5.k) ends at One UI 9.0, and on a One UI 9.5 phone ro.build.version.oneui=90500 threw "get : argument is
    # invalid - 90500" in CameraApplication.onCreate: the camera closed at every start. OneOSCamOneUiCompat-<class>.jar
    # is the same enum with 9.5 and later answered as 9.0 (switcher/overlays/samcam_oneui_compat, as the Tab S9 FE's);
    # worker_wrapper_compat depends on it, so the camera's loader finds it before the APK's own. Only for a camera
    # samcam_oneui_compat.txt lists (its sha256 and class: scripts/build-samcam-oneui-compat.sh --scan).
    # ONEOS_SAMCAM_ONEUI_COMPAT=0: off.
    rm -f "$SAMCAM_SRC/oneos-camera-oneui-compat.jar"
    oui_dep=""; oui_lib=""
    if [ "$CAM_OUI" -ge 90500 ] && [ "${ONEOS_SAMCAM_ONEUI_COMPAT:-1}" = 1 ] && [ -f "$STAGE/samcam_oneui_compat.txt" ]; then
        oui_sum=$(sha256sum "$SAMCAM_SRC/SamsungCamera.apk" 2>/dev/null | cut -d' ' -f1)
        oui_cls=$(awk -v h="$oui_sum" '$1 == h { print $2; exit }' "$STAGE/samcam_oneui_compat.txt")
        if [ -n "$oui_sum" ] && [ -n "$oui_cls" ] && [ -f "$STAGE/OneOSCamOneUiCompat-$oui_cls.jar" ] &&
           cp "$STAGE/OneOSCamOneUiCompat-$oui_cls.jar" "$SAMCAM_SRC/oneos-camera-oneui-compat.jar"; then
            $BB chcon u:object_r:system_file:s0 "$SAMCAM_SRC/oneos-camera-oneui-compat.jar" 2>/dev/null || true
            oui_dep=' dependency="oneos_camera_oneui_compat"'
            oui_lib='    <library name="oneos_camera_oneui_compat" file="/system_ext/framework/oneos-camera-oneui-compat.jar"/>\n'
            echo "Samsung Camera: One UI $CAM_OUI on this phone, this camera knows One UI 9.0 at most: its OneUiVersion ($oui_cls) answers 9.5 as 9.0"
        fi
    fi
    printf '<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n'"$oui_lib"'    <library name="worker_wrapper_compat" file="/system_ext/framework/oneos-camera-compat.jar"'"$oui_dep"'/>\n</permissions>\n' \
        > "$SAMCAM_SRC/oneos-samcam-worker_wrapper_compat.xml" || return 1
    if [ -f "$STAGE/OneOSGalleryStub.apk" ] && [ ! -d "$ROOTFS/system/priv-app/SecGallery2015" ] && [ ! -d "$ROOTFS/system/app/SecGallery2015" ]; then
        chmod 644 "$STAGE/OneOSGalleryStub.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/OneOSGalleryStub.apk" 2>/dev/null || true
        printf '<?xml version="1.0" encoding="utf-8"?>\n<exceptions>\n    <exception package="com.sec.android.gallery3d">\n        <permission name="android.permission.READ_MEDIA_IMAGES" fixed="false"/>\n        <permission name="android.permission.READ_MEDIA_VIDEO" fixed="false"/>\n    </exception>\n</exceptions>\n' \
            > "$SAMCAM_SRC/oneos-samcam-gallery-perms.xml" || true
    else
        rm -f "$SAMCAM_SRC/oneos-samcam-gallery-perms.xml"
    fi
    printf '<?xml version="1.0" encoding="utf-8"?>\n<config>\n    <hidden-api-whitelisted-app package="com.sec.android.app.camera"/>\n</config>\n' \
        > "$SAMCAM_SRC/oneos-samcam-hiddenapi.xml" || return 1
    # The native libraries the camera's manifest requires (uses-native-library:
    # libMyFilterPlugin, libexifa, libjpega, libsecimaging(_pdk) .camera.samsung,
    # libagifencoder.quram) are public only through One UI's
    # /system/etc/public.libraries-<company>.txt. Without them the guest's
    # package manager gave the camera no libraries at all, the compat jar
    # included ("requires unavailable native shared library
    # libMyFilterPlugin.camera.samsung.so", then NoClassDefFoundError
    # oneos/semcompat/Sem). One UI's lists, cut to the libraries bound here.
    samcam_libs > "$STAGE/samcam_libs.txt"
    rm -f "$SAMCAM_SRC"/public.libraries-*.txt
    for f in /system/etc/public.libraries-*.txt; do
        [ -f "$f" ] || continue
        awk 'NR == FNR { if (NF) have[$1] = 1; next } { l = $1; sub(/#.*/, "", l) } l != "" && (l in have) { print l }' \
            "$STAGE/samcam_libs.txt" "$f" > "$SAMCAM_SRC/${f##*/}" || return 1
        [ -s "$SAMCAM_SRC/${f##*/}" ] || rm -f "$SAMCAM_SRC/${f##*/}"
    done
    rm -f "$STAGE/samcam_libs.txt"
    # Node features the camera cannot load on this phone (0.5.34, S24 FE report 8d036182: every zoomed photo
    # closed the camera). The camera picks its processing nodes from One UI's
    # SEC_FLOATING_FEATURE_CAMERA_CONFIG_VENDOR_LIB_INFO; the S24 FE's says ai_clear_zoom.arcsoft.v2, and the S26
    # Ultra camera's v2 node then dlopen()s libdtsr_wrapper_v1.camera.samsung.so, which this One UI does not have
    # ("load nativeNode(id: 4900200) fail", FATAL in the post-processing thread). Without the entry the camera
    # takes its own dummy node for that feature, as on a phone without it. "feature:library" pairs; an entry is
    # dropped only where its library is in neither One UI's /system/lib64 nor the staged camera.
    # ONEOS_GUEST_SAMCAM_NODE_FILTER=0 binds One UI's list as it is.
    SAMCAM_FF=/system/etc/floating_feature.xml
    rm -f "$SAMCAM_SRC/oneos-samcam-floating_feature.xml"
    ff_drop=""
    for pair in ai_clear_zoom:libdtsr_wrapper_v1.camera.samsung.so \
                super_night.mpi:libAIQSolution_MPI.camera.samsung.so; do
        [ -e "/system/lib64/${pair#*:}" ] || [ -e "$SAMCAM_SRC/${pair#*:}" ] || ff_drop="$ff_drop ${pair%%:*}"
    done
    # 0.5.51 (S22 Ultra Exynos One UI 8 e24e6495): One UI 8 lists image_codec.samsung.v1; the S26 Ultra camera
    # knows only image_codec.samsung.v2, calls v1 an invalid node feature name, and then ImageCodecDummyNode
    # threw "need to check nodeFeature(image_codec) in VENDOR_LIB_INFO" at every start (the camera closed). The
    # entry is renamed for the guest's copy ("old=new" pairs).
    ff_ren=""
    grep -q 'image_codec\.samsung\.v1' "$SAMCAM_FF" 2>/dev/null && ff_ren="image_codec.samsung.v1=image_codec.samsung.v2"
    if [ "${ONEOS_GUEST_SAMCAM_NODE_FILTER:-1}" = 1 ] && [ -n "$ff_drop$ff_ren" ] &&
       grep -q '<SEC_FLOATING_FEATURE_CAMERA_CONFIG_VENDOR_LIB_INFO>' "$SAMCAM_FF" 2>/dev/null; then
        if awk -v drop="$ff_drop" -v ren="$ff_ren" '
            BEGIN { n = split(drop, d, " "); for (i = 1; i <= n; i++) if (d[i] != "") gone[d[i]] = 1
                    n = split(ren, r, " "); for (i = 1; i <= n; i++) { split(r[i], kv, "="); if (kv[1] != "") to[kv[1]] = kv[2] } }
            {
                k = "<SEC_FLOATING_FEATURE_CAMERA_CONFIG_VENDOR_LIB_INFO>"
                if ((s = index($0, k)) > 0 && (e = index($0, "</SEC_FLOATING_FEATURE_CAMERA_CONFIG_VENDOR_LIB_INFO>")) > s) {
                    v = substr($0, s + length(k), e - s - length(k)); m = split(v, a, ","); out = ""; cut = ""
                    for (i = 1; i <= m; i++) {
                        x = a[i]; gsub(/^[ \t]+|[ \t]+$/, "", x); f = x; sub(/\..*/, "", f)
                        f2 = x; sub(/\.v[0-9]+$/, "", f2)
                        if (x == "") continue
                        if ((f in gone) || (f2 in gone) || (x in gone)) { cut = cut (cut == "" ? "" : ",") x; continue }
                        if (x in to) { cut = cut (cut == "" ? "" : ",") x "->" to[x]; x = to[x] }
                        out = out (out == "" ? "" : ",") x
                    }
                    print substr($0, 1, s + length(k) - 1) out substr($0, e)
                    if (cut != "") printf "%s\n", cut > "/dev/stderr"
                    next
                }
                print
            }' "$SAMCAM_FF" > "$SAMCAM_SRC/oneos-samcam-floating_feature.xml" 2> "$STAGE/samcam_ff_cut.txt" &&
           grep -q '</SecFloatingFeatureSet>' "$SAMCAM_SRC/oneos-samcam-floating_feature.xml" &&
           [ -s "$STAGE/samcam_ff_cut.txt" ]; then
            SAMCAM_FF="$SAMCAM_SRC/oneos-samcam-floating_feature.xml"
            echo "Samsung Camera: node features left out (no library on this phone) or renamed for this camera: $(cat "$STAGE/samcam_ff_cut.txt")"
        else
            rm -f "$SAMCAM_SRC/oneos-samcam-floating_feature.xml"
        fi
        rm -f "$STAGE/samcam_ff_cut.txt"
    fi
    chmod 755 "$SAMCAM_SRC"; chmod 644 "$SAMCAM_SRC"/*
    [ "$SAMCAM_FF" = /system/etc/floating_feature.xml ] || $BB chcon u:object_r:system_file:s0 "$SAMCAM_FF" 2>/dev/null || true
    if [ ! -f "$SAMCAM_SRC/.selinux" ] ||
       [ "$(cat "$SAMCAM_SRC/.selinux" 2>/dev/null)" != "$(cat "$SAMCAM_SRC/.from_tar" 2>/dev/null)" ]; then
        if $BB chcon -R u:object_r:system_file:s0 "$SAMCAM_SRC" 2>/dev/null; then
            $BB chcon u:object_r:system_lib_file:s0 "$SAMCAM_SRC"/*.so 2>/dev/null || true
            if [ -s "$SAMCAM_SRC/.from_tar" ]; then
                cat "$SAMCAM_SRC/.from_tar" > "$SAMCAM_SRC/.selinux"
            else
                rm -f "$SAMCAM_SRC/.selinux"
            fi
        else
            rm -f "$SAMCAM_SRC/.selinux"
            echo "Samsung Camera: SELinux labels not applied; retrying next start"
        fi
    fi
    samcam_c2n
    samcam_files > "$SAMCAM_LIST"
    [ -s "$SAMCAM_LIST" ] || return 1
    while read -r k t s; do
        [ -e "$s" ] || { echo "Samsung Camera: $s missing"; return 1; }
    done < "$SAMCAM_LIST" || return 1
    SKIP=$( { awk '$2 == "system" { print $1 }' "$SAMCAM_SRC/libs.txt"; for lib in $SAMCAM_JNI; do echo "$lib"; done; } | sort -u | while read -r lib; do [ -e "/system/lib64/$lib" ] || printf ' %s' "$lib"; done)
    [ -z "$SKIP" ] || echo "Samsung Camera: One UI here has no$SKIP (left out; this phone's camera does not use them)"
    echo "Samsung Camera: prepared $(date +%T)"
    return 0
}
# Empty mount points of kind $2 in the overlay layer $1, before it is mounted.
samcam_mountpoints() {
    echo "Samsung Camera: mount points $(date +%T)"
    [ -s "$SAMCAM_LIST" ] || samcam_files > "$SAMCAM_LIST"
    [ -s "$SAMCAM_LIST" ] || return 1
    mp_base=$1 mp_kind=$2
    # Collect every parent directory and make them in one mkdir: 124 separate
    # mkdir processes cost 5 s on the S25 Ultra. Files are created below, after
    # their parents exist.
    set --
    while read -r k t s; do
        [ "$k" = "$mp_kind" ] || continue
        if [ -d "$s" ]; then
            set -- "$@" "$mp_base/$t"
        else
            case $t in
                */*) set -- "$@" "$mp_base/${t%/*}" ;;
                *)   set -- "$@" "$mp_base" ;;
            esac
        fi
    done < "$SAMCAM_LIST" || return 1
    [ $# -eq 0 ] || $BB mkdir -p "$@" || return 1
    while read -r k t s; do
        [ "$k" = "$mp_kind" ] || continue
        [ -d "$s" ] || : > "$mp_base/$t" || return 1
    done < "$SAMCAM_LIST" || return 1
    find "$mp_base" -type d -exec chmod 755 {} + 2>/dev/null
    $BB chcon -R u:object_r:system_file:s0 "$mp_base" 2>/dev/null || true
    [ -d "$mp_base/lib64" ] && $BB chcon -R u:object_r:system_lib_file:s0 "$mp_base/lib64" 2>/dev/null
    echo "Samsung Camera: mount points done $(date +%T)"
    return 0
}
# Bind every source of kind $1 onto its mount point under $2.
samcam_bind() {
    local n p k t s
    [ -s "$SAMCAM_LIST" ] || samcam_files > "$SAMCAM_LIST"
    [ -s "$SAMCAM_LIST" ] || return 1
    n=$(awk -v k="$1" '$1 == k' "$SAMCAM_LIST" | wc -l | tr -d ' ')
    if [ "$n" -gt 0 ]; then
        p=$($BB nproc 2>/dev/null || nproc 2>/dev/null || echo 2)
        case "$p" in ''|*[!0-9]*) p=2 ;; esac
        [ "$p" -gt 8 ] && p=8
        [ "$p" -lt 2 ] && p=2
        # No target in the list lies inside another one (files, and the two
        # folders cameradata and saiv), so the order does not matter. Not every
        # root manager's busybox has xargs -P: asked first, and without it the
        # files are bound one after the other as before.
        if echo x x | "$BB" xargs -P 2 -n 2 "$SAMCAM_SH" -c 'exit 0' sh 2>/dev/null; then
            echo "Samsung Camera: binding $n onto $2 with $p workers $(date +%T)"
            awk -v k="$1" '$1 == k { print $2, $3 }' "$SAMCAM_LIST" |
                MP="$2" BB="$BB" "$BB" xargs -P "$p" -n 2 "$SAMCAM_SH" -c '
                    t="$1"; s="$2"
                    [ -e "$MP/$t" ] || { echo "Samsung Camera: no mount point $MP/$t" >&2; exit 1; }
                    "$BB" mount --bind "$s" "$MP/$t" || exit 1
                    "$BB" mount --make-rslave "$MP/$t" 2>/dev/null || true
                ' sh || return 1
        else
            echo "Samsung Camera: binding $n onto $2 one by one (this busybox has no parallel xargs) $(date +%T)"
            while read -r k t s; do
                [ "$k" = "$1" ] || continue
                [ -e "$2/$t" ] || { echo "Samsung Camera: no mount point $2/$t"; return 1; }
                $BB mount --bind "$s" "$2/$t" || return 1
                $BB mount --make-rslave "$2/$t" 2>/dev/null || true
            done < "$SAMCAM_LIST"
        fi
    fi
    echo "Samsung Camera in the guest: $n files and folders bound onto $2 $(date +%T)"
    return 0
}
# farm_dir <target> <work dir> <entry>...: <target>'s top level as a tmpfs copy
# with the image's entries bound back and empty mount points <entry> added (a
# name ending in / is a folder, others empty files). Echoes nothing; status 0
# when every entry is in place, else everything it made is taken back.
farm_dir() {
    fd_t=$1; fd_w=$2; shift 2
    fd_f="$fd_w/farm"; fd_o="$fd_w/orig"
    $BB umount -l "$fd_f" 2>/dev/null; $BB umount -l "$fd_o" 2>/dev/null
    mkdir -p "$fd_f" "$fd_o" && $BB mount -t tmpfs -o size=256k,mode=755 tmpfs "$fd_f" || return 1
    for fd_e in "$fd_t"/* "$fd_t"/.[!.]*; do
        [ -e "$fd_e" ] || [ -L "$fd_e" ] || continue
        fd_n=${fd_e##*/}
        if [ -L "$fd_e" ]; then cp -P "$fd_e" "$fd_f/$fd_n"
        elif [ -d "$fd_e" ]; then mkdir "$fd_f/$fd_n"
        else : > "$fd_f/$fd_n"; fi || { $BB umount -l "$fd_f"; return 1; }
    done
    for fd_e in "$@"; do
        case "$fd_e" in */) mkdir -p "$fd_f/${fd_e%/}" ;; *) : > "$fd_f/$fd_e" ;; esac || { $BB umount -l "$fd_f"; return 1; }
    done
    chmod 755 "$fd_f"; $BB chcon -R u:object_r:system_file:s0 "$fd_f" 2>/dev/null
    # 0.5.51: the copy's own folder labelled as the image's (system/lib64 is system_lib_file).
    fd_c=$(ls -Zd "$fd_t" 2>/dev/null | awk '{print $1}')
    case "$fd_c" in u:object_r:*) $BB chcon "$fd_c" "$fd_f" 2>/dev/null ;; esac
    # Recursive (oneui8test9): what is already mounted inside an entry comes along with it.
    $BB mount --rbind "$fd_t" "$fd_o" || { $BB umount -l "$fd_f"; return 1; }
    # Private before the farm goes over the target: a shared bind would show the farm here too.
    $BB mount --make-rprivate "$fd_o" || { $BB umount -l "$fd_o"; $BB umount -l "$fd_f"; return 1; }
    $BB mount --bind "$fd_f" "$fd_t" || { $BB umount -l "$fd_o"; $BB umount -l "$fd_f"; return 1; }
    for fd_e in "$fd_o"/* "$fd_o"/.[!.]*; do
        [ -e "$fd_e" ] && [ ! -L "$fd_e" ] || continue
        $BB mount --rbind "$fd_e" "$fd_t/${fd_e##*/}" || {
            awk -v r="$fd_t/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m"; done
            $BB umount -l "$fd_t"; $BB umount -l "$fd_o"; $BB umount -l "$fd_f"; return 1
        }
    done
    $BB mount -o remount,ro "$fd_f" 2>/dev/null
    return 0
}
# unfarm_dir <target> <work dir>: take back a completed farm_dir mount and every bind under <target>.
unfarm_dir() {
    uf_t=$1; uf_w=$2
    awk -v r="$uf_t/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m" 2>/dev/null || true; done
    grep -q " $uf_t tmpfs " /proc/mounts && $BB umount -l "$uf_t" 2>/dev/null || true
    $BB umount -l "$uf_w/orig" 2>/dev/null || true
    $BB umount -l "$uf_w/farm" 2>/dev/null || true
}
# merge_up <layer> <target> <work dir>: what a read-only overlay "lowerdir=<layer>:<target>" would show, for the
# android12-5.10 kernels (S22 series, S23 FE, A25, A33, A53) that refuse overlayfs on the guest's /system and
# system_ext ("Operation not supported on transport endpoint"). Every entry of <layer> that <target> lacks gets
# its mount point: the deepest folder of <target> that exists is made a farm (farm_dir) with the missing names in
# it, shallow folders first. Files of <layer> with content (feature lists) are then bound onto theirs; empty ones
# are mount points for later binds (Samsung Camera). Status 1 when anything failed; what it mounted is taken
# back by mu_rollback (the caller still takes back anything under <target>). 0.5.51 (owner: Samsung Camera for ColorOS on the S22s; abhera's S22 Ultra:
# "Samsung Camera in the guest: off (overlay on .../system refused)").
merge_up() {
    mu_u=$1 mu_t=$2 mu_w=$3
    $BB mkdir -p "$mu_w" || return 1
    ( cd "$mu_u" && find . -mindepth 1 \( -type f -o -type d \) ) | sed 's|^\./||' > "$mu_w/layer" || return 1
    : > "$mu_w/groups"; : > "$mu_w/made"; : > "$mu_w/farmed"; : > "$mu_w/bound"
    # Takes back what this call mounted (file binds, then the farms, newest first).
    mu_rollback() {
        if [ -s "$mu_w/bound" ]; then
            awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$mu_w/bound" | while read -r uf_b; do
                $BB umount -l "$uf_b" 2>/dev/null || true
            done
        fi
        if [ -s "$mu_w/farmed" ]; then
            awk '{ a[NR] = $0 } END { for (i = NR; i >= 1; i--) print a[i] }' "$mu_w/farmed" | while IFS='|' read -r uf_p uf_d; do
                unfarm_dir "$uf_p" "$uf_d"
            done
        fi
    }
    while read -r mu_r; do
        [ -n "$mu_r" ] || continue
        [ -e "$mu_t/$mu_r" ] && continue
        case "$mu_r" in */*) mu_d=${mu_r%/*} ;; *) mu_d=. ;; esac
        while [ "$mu_d" != . ] && [ ! -d "$mu_t/$mu_d" ]; do
            case "$mu_d" in */*) mu_d=${mu_d%/*} ;; *) mu_d=. ;; esac
        done
        if [ "$mu_d" = . ]; then mu_n=$mu_r; else mu_n=${mu_r#"$mu_d"/}; fi
        if [ -d "$mu_u/$mu_r" ]; then mu_n="$mu_n/"; else echo "$mu_r" >> "$mu_w/made"; fi
        echo "$mu_d $mu_n" >> "$mu_w/groups"
    done < "$mu_w/layer"
    mu_i=0
    for mu_d in $(awk '{ n = gsub("/", "/", $1); if ($1 == ".") n = -1; if (!s[$1]++) print n, $1 }' "$mu_w/groups" | sort -n -s -k1,1 | awk '{print $2}'); do
        mu_i=$((mu_i + 1))
        if [ "$mu_d" = . ]; then mu_p=$mu_t; else mu_p=$mu_t/$mu_d; fi
        # shellcheck disable=SC2046
        if farm_dir "$mu_p" "$mu_w/f$mu_i" $(awk -v d="$mu_d" '$1 == d {print $2}' "$mu_w/groups"); then
            echo "$mu_p|$mu_w/f$mu_i" >> "$mu_w/farmed"
        else
            mu_rollback; return 1
        fi
    done
    while read -r mu_r; do
        [ -s "$mu_u/$mu_r" ] || continue
        if $BB mount --bind "$mu_u/$mu_r" "$mu_t/$mu_r"; then
            $BB mount --make-rslave "$mu_t/$mu_r" 2>/dev/null || true
            $BB mount -o remount,bind,ro "$mu_t/$mu_r" 2>/dev/null || true
            echo "$mu_t/$mu_r" >> "$mu_w/bound"
        else
            mu_rollback; return 1
        fi
    done < "$mu_w/made"
    echo "$mu_i"
    return 0
}
# Add the missing guest su mount point to an overlay before its read-only
# system view is mounted. Modern guest images need not ship /system/xbin.
guest_root_mountpoint() {
    [ ! -f "$STAGE/data/oneos_root/enabled" ] || [ -d "$ROOTFS/system/xbin" ] || mkdir -p "$1/xbin"
}
# Fingerprint and face settings in the guest (0.5.17, from vdcoolok's pull request #152 branch): Settings shows
# them only when PackageManager has android.hardware.fingerprint / android.hardware.biometrics.face, which One
# UI declares in its own /system/etc/permissions; the guest's /system is the image's, and Nothing OS (a Galaxy is
# not a Nothing phone) declared neither: no fingerprint entry at all (owner, A36). Only with the removal guard in
# the set (see "Guest biometrics" below); the files go into the read-only /system layers made here.
BIO_FEATURES=0
BIO_OEM=0
[ "${ONEOS_GUEST_BIOMETRICS:-1}" = 1 ] && grep -q '^# biometric-remove guard' "$STAGE/guards.txt" 2>/dev/null && BIO_FEATURES=1
# HyperOS: Xiaomi's signature permission allowlist for its own preinstalled apps outside /system (product/data-app).
# Android refuses a platform-signed app that is not a system app every signature permission that no
# <signature-permissions> file lists ("Signature permission ... not in signature permission allowlist"). Xiaomi keeps
# those lists for its data-apps in mi_ext, which the image made for a Galaxy has empty, so HyperOS 4 Global refused
# 50 grants at every boot (S26 Ultra, 2026-12-03): the wallpaper carousel closed at its first window ("permission
# denied for window type 2009", INTERNAL_SYSTEM_WINDOW), and Clock, Screen Recorder and the media editor ran without
# theirs. Only what those four ask for and were refused is listed; the apps must still carry the platform signature.
# The file goes into the same read-only /system layer as the feature files below.
hyperos_sigperms_into() { # <overlay top layer>
    [ -f "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ] || return 0
    [ "${ONEOS_GUEST_MI_SIGPERMS:-1}" = 1 ] || return 0
    mkdir -p "$1/etc/permissions" || return 1
    {
        echo '<?xml version="1.0" encoding="utf-8"?>'
        echo '<permissions>'
        sp_pkg=
        while read -r sp_p sp_n; do
            [ -n "$sp_n" ] || continue
            if [ "$sp_p" != "$sp_pkg" ]; then
                [ -z "$sp_pkg" ] || echo '    </signature-permissions>'
                echo "    <signature-permissions package=\"$sp_p\">"
                sp_pkg=$sp_p
            fi
            echo "        <permission name=\"android.permission.$sp_n\" />"
        done <<'SIGPERMS'
com.miui.android.fashiongallery INTERNAL_SYSTEM_WINDOW
com.miui.android.fashiongallery MANAGE_ROLE_HOLDERS
com.miui.android.fashiongallery WRITE_SETTINGS
com.android.deskclock ACCESS_CACHE_FILESYSTEM
com.android.deskclock BROADCAST_CLOSE_SYSTEM_DIALOGS
com.android.deskclock DEVICE_POWER
com.android.deskclock INTERACT_ACROSS_USERS
com.android.deskclock INTERACT_ACROSS_USERS_FULL
com.android.deskclock LAUNCH_MULTI_PANE_SETTINGS_DEEP_LINK
com.android.deskclock MANAGE_NOTIFICATIONS
com.android.deskclock MANAGE_USERS
com.android.deskclock MOUNT_UNMOUNT_FILESYSTEMS
com.android.deskclock READ_WALLPAPER_INTERNAL
com.android.deskclock REQUEST_INSTALL_PACKAGES
com.android.deskclock START_ACTIVITIES_FROM_BACKGROUND
com.android.deskclock STATUS_BAR
com.android.deskclock STATUS_BAR_SERVICE
com.android.deskclock TURN_SCREEN_ON
com.android.deskclock UPDATE_DEVICE_STATS
com.android.deskclock WRITE_SECURE_SETTINGS
com.android.deskclock WRITE_SETTINGS
com.miui.screenrecorder SCHEDULE_EXACT_ALARM
com.miui.screenrecorder SYSTEM_ALERT_WINDOW
com.miui.screenrecorder WRITE_SETTINGS
com.miui.mediaeditor ADD_TRUSTED_DISPLAY
com.miui.mediaeditor CONTROL_DISPLAY_BRIGHTNESS
com.miui.mediaeditor DEVICE_POWER
com.miui.mediaeditor INTERACT_ACROSS_USERS
com.miui.mediaeditor INTERNAL_SYSTEM_WINDOW
com.miui.mediaeditor MANAGE_EXTERNAL_STORAGE
com.miui.mediaeditor SYSTEM_ALERT_WINDOW
com.miui.mediaeditor WRITE_MEDIA_STORAGE
com.miui.mediaeditor WRITE_SECURE_SETTINGS
com.miui.mediaeditor WRITE_SETTINGS
SIGPERMS
        [ -z "$sp_pkg" ] || echo '    </signature-permissions>'
        echo '</permissions>'
    } > "$1/etc/permissions/signature-permissions-oneos-mi-dataapps.xml" &&
    chmod 755 "$1" "$1/etc" "$1/etc/permissions" &&
    chmod 644 "$1/etc/permissions/signature-permissions-oneos-mi-dataapps.xml" &&
    echo "HyperOS: signature permission allowlist for Xiaomi's data-apps (carousel, Clock, Screen Recorder, media editor; ONEOS_GUEST_MI_SIGPERMS=0: off)"
    $BB chcon -R u:object_r:system_file:s0 "$1/etc" 2>/dev/null || true
}
bio_features_into() { # <overlay top layer>
    hyperos_sigperms_into "$1" || return 1
    [ "$BIO_FEATURES" = 1 ] || return 0
    mkdir -p "$1/etc/permissions" || return 1
    printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' '<permissions>' '    <feature name="android.hardware.fingerprint" />' '</permissions>' \
        > "$1/etc/permissions/android.hardware.fingerprint.xml" &&
    printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' '<permissions>' '    <feature name="android.hardware.biometrics.face" />' '</permissions>' \
        > "$1/etc/permissions/android.hardware.biometrics.face.xml" &&
    chmod 755 "$1" "$1/etc" "$1/etc/permissions" &&
    chmod 644 "$1/etc/permissions/android.hardware.fingerprint.xml" "$1/etc/permissions/android.hardware.biometrics.face.xml" &&
    $BB chcon -R u:object_r:system_file:s0 "$1/etc" 2>/dev/null || true
}
# 0.5.79 tests 14-20 had the bound-copy path (merge_up) on by default for ColorOS on the S22 series (owner 12-19:
# "we enable it once and test in testing topic"). Test builds only: the 0.5.79 release keeps it off like 0.5.78
# (test 9 stopped ColorOS starting on S22s; Joyboy17th S22 test 20: ColorOS starts but no camera app). ONEOS_MERGE_UP=1: on.
if [ -d "$SAMCAM_SRC" ] && [ $SAMCAM_IMAGE = 0 ]; then
    echo "Samsung Camera in the guest: off (this system's set has no samcam.tar; samcam_build is another system's)"
elif [ -d "$SAMCAM_SRC" ] && [ "${ONEOS_GUEST_SAMSUNG_CAMERA:-1}" = 1 ]; then
    if [ ! -d "$GUEST_SYSTEM_EXT" ]; then echo "Samsung Camera in the guest: off (the guest has no system_ext)"
    elif [ -L "$SAMCAM_SRC" ]; then echo "ERROR: $SAMCAM_SRC is a symlink; not starting the guest"; exit 3
    elif mount | grep -q " $ROOTFS/system type overlay"; then
        echo "Samsung Camera in the guest: off (an overlay on $ROOTFS/system is already there)"
    elif samcam_prepare; then
        # The guest's /system: a read-only overlay whose top layer (a small
        # tmpfs) holds only the mount points. Nothing is mounted under
        # $ROOTFS/system yet, so the jar and library binds further down land on
        # top of it as usual.
        SOV="$STAGE/system_ov"
        mkdir -p "$SOV"
        mount | grep -q " $SOV " || $BB mount -t tmpfs -o size=4m,mode=755 tmpfs "$SOV"
        $BB mount --make-private "$SOV" 2>/dev/null || true
        rm -rf "$SOV/up" && mkdir -p "$SOV/up" && bio_features_into "$SOV/up"
        echo "Samsung Camera: overlay $(date +%T)"
        if samcam_mountpoints "$SOV/up" sys && guest_root_mountpoint "$SOV/up" &&
           $BB mount -t overlay overlay -o "ro,lowerdir=$SOV/up:$ROOTFS/system" "$ROOTFS/system"; then
            echo "Samsung Camera: overlay up $(date +%T)"
            if samcam_bind sys "$ROOTFS/system"; then SAMCAM=1; else
                echo "Samsung Camera in the guest: off (bind-mount onto $ROOTFS/system failed)"
                awk -v r="$ROOTFS/system/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m"; done
                $BB umount -l "$ROOTFS/system" 2>/dev/null || true
            fi
        # coloros22test10: off unless ONEOS_MERGE_UP=1. On test 9 ColorOS no longer started on the S22s (S22 Ultra
        # tomindabuilding 23ad5f08, abhera, Exynos S22 Homak: black screen): the guest's surfaceflinger, bootanimation
        # and vold stopped at "CANNOT LINK ... library not found" (vendor.qti.hardware.display.composer@3.0.so,
        # libimmlistservice.so, libcommon_dcs_service.so) with these bound copies in place. Cause not found yet.
        elif [ "${ONEOS_MERGE_UP:-0}" = 1 ] && SMN=$(merge_up "$SOV/up" "$ROOTFS/system" "$STAGE/samcam_merge") && samcam_bind sys "$ROOTFS/system"; then
            # android12-5.10 kernels (the S22 series on One UI 8): no overlayfs here, so the same mount points
            # (and the layer's feature files and xbin) in bound copies of the folders that lack them.
            SAMCAM=1
            echo "Samsung Camera: no overlayfs on this kernel; its mount points in bound copies of $SMN folder(s) of $ROOTFS/system"
            echo "Samsung Camera: bound copies of: $(awk '{print $1}' "$STAGE/samcam_merge/groups" 2>/dev/null | sort -u | tr '\n' ' ')"
        else
            awk -v r="$ROOTFS/system/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m"; done
            grep -q " $ROOTFS/system tmpfs " /proc/mounts && $BB umount -l "$ROOTFS/system"
            echo "Samsung Camera in the guest: off (overlay on $ROOTFS/system refused, and the bound copies failed)"
        fi
    else echo "Samsung Camera in the guest: off (staged files or One UI's camera files missing)"
    fi
elif [ -d "$SAMCAM_SRC" ]; then
    echo "Samsung Camera in the guest: left out (ONEOS_GUEST_SAMSUNG_CAMERA=0)"
fi
# Without the camera's system overlay, add only the missing directory in a
# private read-only layer before later system submounts are installed.
if [ -f "$STAGE/data/oneos_root/enabled" ] && [ ! -d "$ROOTFS/system/xbin" ]; then
    GRO="$STAGE/guest_root_ov"
    [ ! -L "$GRO" ] || { echo 'ERROR: guest root overlay is a symlink'; exit 3; }
    mkdir -p "$GRO"
    $BB mount -t tmpfs -o size=1m,mode=755 tmpfs "$GRO" || exit 3
    $BB mount --make-private "$GRO" || exit 3
    mkdir -p "$GRO/up"
    guest_root_mountpoint "$GRO/up" || exit 3
    bio_features_into "$GRO/up"
    $BB chcon -R u:object_r:system_file:s0 "$GRO/up" 2>/dev/null || true
    if $BB mount -t overlay overlay -o "ro,lowerdir=$GRO/up:$ROOTFS/system" "$ROOTFS/system"; then
        echo 'Guest root: missing system/xbin supplied by a private read-only overlay'
    else
        # The android12-5.10 kernels (S22 series, S23 FE, A25, A33, A53) refuse overlayfs here
        # as on system_ext ("Operation not supported on transport endpoint"): with guest root on,
        # every switch of the A33 0.4.72 f8cc2067 ended at prepare. As for system_ext (0.4.70):
        # the top level of the image /system copied on this tmpfs (folders, empty files, links)
        # plus xbin, and each entry bound from the image. Nothing is mounted under it yet.
        GF="$GRO/farm"; GOR="$GRO/orig"; fok=1; fn=0
        rm -rf "$GF" && mkdir -p "$GF/xbin" "$GOR" || fok=0
        for e in "$ROOTFS/system"/* "$ROOTFS/system"/.[!.]*; do
            [ $fok = 1 ] || break
            [ -e "$e" ] || [ -L "$e" ] || continue
            n=${e##*/}
            if [ -L "$e" ]; then cp -P "$e" "$GF/$n" || fok=0
            elif [ -d "$e" ]; then mkdir -p "$GF/$n" || fok=0
            else : > "$GF/$n" || fok=0; fi
        done
        if [ $fok = 1 ]; then
            chmod 755 "$GF" "$GF/xbin"
            $BB chcon -R u:object_r:system_file:s0 "$GF" 2>/dev/null || true
            if $BB mount --bind "$ROOTFS/system" "$GOR" && $BB mount --bind "$GF" "$ROOTFS/system"; then
                for e in "$GOR"/* "$GOR"/.[!.]*; do
                    [ -e "$e" ] && [ ! -L "$e" ] || continue
                    if $BB mount --bind "$e" "$ROOTFS/system/${e##*/}"; then fn=$((fn + 1)); else fok=0; break; fi
                done
            else
                fok=0
            fi
        fi
        if [ $fok = 1 ] && [ -d "$ROOTFS/system/xbin" ]; then
            echo "Guest root: no overlayfs on this kernel; missing system/xbin supplied by a copy of the system top level ($fn entries of the image bound into it)"
        else
            awk -v r="$ROOTFS/system/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m"; done
            grep -q " $ROOTFS/system tmpfs " /proc/mounts && $BB umount -l "$ROOTFS/system"
            $BB umount -l "$GOR" 2>/dev/null
            echo 'ERROR: guest root needs system/xbin, and neither an overlay nor a bound copy of the system top level worked'
            exit 3
        fi
    fi
    [ -d "$ROOTFS/system/xbin" ] || { echo 'ERROR: guest su mount point missing after overlay'; exit 3; }
fi
# Neither layer above ran (no Samsung Camera set, image with its own xbin): the features get a private layer.
if [ "$BIO_FEATURES" = 1 ] && [ ! -e "$ROOTFS/system/etc/permissions/android.hardware.fingerprint.xml" ]; then
    if mount | grep -q " $ROOTFS/system type overlay"; then
        echo "Biometric features: $ROOTFS/system is an overlay this step did not make; left as it is"
    elif grep -q '^  "image": "helloui17-' "$STAGE/.oneos_stage" 2>/dev/null; then
        # 12-20 (A36, Motorola Hello UI 17 set r3): Moto keeps its fingerprint feature file in vendor, so this layer
        # went over the whole /system, and every overlay after it hit the kernel's stacking limit ("maximum fs
        # stacking depth exceeded"): system_ext fell back to a writable tmpfs (ART then wrote SettingsMoto's code next
        # to the apk and failed, Settings stayed uncompiled), the display config was refused (auto brightness at 100 %
        # from 370 lux) and the signal poll was off. The guest's /oem needs no overlay.
        BIO_OEM=1
        echo "Biometric features: declared in the guest's /oem (Hello UI: a /system layer would use up the overlay depth)"
    else
        BFO="$STAGE/bio_features_ov"
        if [ -L "$BFO" ]; then echo 'ERROR: biometric features overlay is a symlink'; exit 3; fi
        mkdir -p "$BFO"
        mount | grep -q " $BFO " || $BB mount -t tmpfs -o size=1m,mode=755 tmpfs "$BFO"
        $BB mount --make-private "$BFO" 2>/dev/null || true
        if rm -rf "$BFO/up" && mkdir -p "$BFO/up" && bio_features_into "$BFO/up" &&
           $BB mount -t overlay overlay -o "ro,lowerdir=$BFO/up:$ROOTFS/system" "$ROOTFS/system"; then
            echo "Biometric features: fingerprint and face declared in a private /system layer"
        elif [ "${ONEOS_MERGE_UP:-0}" = 1 ] && [ -d "$BFO/up/etc/permissions" ] && [ -d "$ROOTFS/system/etc/permissions" ] &&
             BFN=$(merge_up "$BFO/up/etc/permissions" "$ROOTFS/system/etc/permissions" "$STAGE/bio_features_merge"); then
            # 0.5.51: android12-5.10 kernels (the S22 series on One UI 8) refuse that overlay; the two feature
            # files bound into a copy of etc/permissions instead.
            echo "Biometric features: fingerprint and face declared in a bound copy of $BFN folder(s) (no overlayfs on this kernel)"
        else
            # A failed farm_dir takes back its own mounts; copies made before it only mirror the image.
            # 0.5.64 (S22 Evolution X d33ae413 and b71e133f, Nothing OS c9cd10b0 and 552e66a8, no overlayfs here: "Fingerprint
            # configuration exists, but FingerprintService is null"): the two files go in the guest's /oem/etc/permissions
            # below, which needs no overlay.
            BIO_OEM=1
            echo "Biometric features: the private /system layer was refused; declared in the guest's /oem instead"
        fi
    fi
elif [ "$BIO_FEATURES" = 1 ]; then
    echo "Biometric features: fingerprint and face declared"
fi
# 1) One UI images on HIDL VaultKeeper hosts (e.g. Tab S9 FE, vendor API 33): the host only runs
#    HIDL vendor.samsung.hardware.security.vaultkeeper@2.0::ISehVaultKeeper/default, whereas One UI
#    9.5's libvkmanager.so blocks forever in AServiceManager_waitForService on AIDL
#    vendor.samsung.hardware.security.vaultkeeper.ISehVaultKeeper/default — deadlocking
#    com.android.bluetooth in BLE_TURNING_ON.
# 2) One UI images whose SoundBooster engine (e.g. v2090) rejects the host's SoundBoosterParam.txt
#    format (v1.13: "SoundBooster_v20 Param mismatch" -> bypass): supply the host's matching
#    libsamsungSoundbooster_plus_legacy.so + lib_SoundBooster_ver*.so, and whiteout guest-only
#    libsoundboostereq_legacy.so when absent on the host so speaker DSP runs cleanly.
# Supply via a single private read-only overlay on $ROOTFS/system/lib64 before any later lib64 submounts.
VK_HIDL_OV=0
NEED_VK=0
NEED_SB=0
SB_HIDE_EQ=0
HSB_VER=""
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    # VaultKeeper stays Tab S9 FE only; the SoundBooster libraries below go to any One UI guest whose engine version
    # differs from the host's (a One UI 9.5 guest on a One UI 8 phone; nafta121, pull request #451).
    if [ "$TAB_S9_FE_HOST" = 1 ] && [ "${ONEOS_ONEUI_HOST_VKMANAGER:-1}" = 1 ] &&
       [ -f "$ROOTFS/system/lib64/libvkmanager.so" ] && [ -f /system/lib64/libvkmanager.so ] &&
       [ -f /system/lib64/vendor.samsung.hardware.security.vaultkeeper@2.0.so ] &&
       grep -q 'ISehVaultKeeper/default' "$ROOTFS/system/lib64/libvkmanager.so" 2>/dev/null &&
       grep -q 'vaultkeeper@2\.0' /system/lib64/libvkmanager.so 2>/dev/null; then
        NEED_VK=1
    fi
    if [ "${ONEOS_ONEUI_HOST_SOUNDBOOSTER:-1}" = 1 ] &&
       [ -f "$ROOTFS/system/lib64/libsamsungSoundbooster_plus_legacy.so" ] &&
       [ -f /system/lib64/libsamsungSoundbooster_plus_legacy.so ]; then
        for f in /system/lib64/lib_SoundBooster_ver*.so; do
            [ -f "$f" ] && { HSB_VER="$f"; break; }
        done
        GSB_VER=""
        for f in "$ROOTFS"/system/lib64/lib_SoundBooster_ver*.so; do
            [ -f "$f" ] && { GSB_VER="$f"; break; }
        done
        if [ -n "$HSB_VER" ] && [ "${HSB_VER##*/}" != "${GSB_VER##*/}" ]; then
            NEED_SB=1
            if [ ! -e /system/lib64/libsoundboostereq_legacy.so ] && [ -e "$ROOTFS/system/lib64/libsoundboostereq_legacy.so" ]; then
                SB_HIDE_EQ=1
            fi
        fi
    fi
fi
if [ "$NEED_VK" = 1 ] || [ "$NEED_SB" = 1 ]; then
    VKO="$STAGE/vk_lib64_ov"
    if [ ! -L "$VKO" ]; then
        mkdir -p "$VKO"
        mount | grep -q " $VKO " || { $BB mount -t tmpfs -o size=8m,mode=755 tmpfs "$VKO" && $BB mount --make-private "$VKO" 2>/dev/null; }
        if rm -rf "$VKO/up" && mkdir -p "$VKO/up" &&
           { [ "$NEED_VK" = 0 ] || cp /system/lib64/libvkmanager.so /system/lib64/vendor.samsung.hardware.security.vaultkeeper@2.0.so "$VKO/up/"; } &&
           { [ "$NEED_SB" = 0 ] || cp /system/lib64/libsamsungSoundbooster_plus_legacy.so "$HSB_VER" "$VKO/up/"; } &&
           chown 0:0 "$VKO/up/"*.so && chmod 644 "$VKO/up/"*.so; then
            $BB chcon -R u:object_r:system_lib_file:s0 "$VKO/up" 2>/dev/null || true
            if [ "$SB_HIDE_EQ" = 1 ]; then
                $BB mknod "$VKO/up/libsoundboostereq_legacy.so" c 0 0 2>/dev/null || true
                $BB chcon u:object_r:system_lib_file:s0 "$VKO/up/libsoundboostereq_legacy.so" 2>/dev/null || true
            fi
            if $BB mount -t overlay overlay -o "ro,lowerdir=$VKO/up:$ROOTFS/system/lib64" "$ROOTFS/system/lib64"; then
                [ "$NEED_VK" = 1 ] && VK_HIDL_OV=1 &&
                    echo "VaultKeeper: supplied One UI's HIDL libvkmanager.so + vaultkeeper@2.0.so in /system/lib64 (avoids Bluetooth AIDL deadlock)"
                [ "$NEED_SB" = 1 ] &&
                    echo "Audio: supplied One UI's libsamsungSoundbooster_plus_legacy.so + ${HSB_VER##*/} in /system/lib64$([ "$SB_HIDE_EQ" = 1 ] && echo ' (hid guest libsoundboostereq_legacy.so)')"
            else
                echo "!!! /system/lib64 overlay refused; keeping guest libraries"
            fi
        fi
    fi
fi
# One UI's product APEXes: host apexd reports Google's Play system module as
# /product/apex/com.google.android.gmssystem.prodvic.apex, and the guest's package
# manager parses that path (the APEX scan, as for system/apex and system_ext/apex
# below). ColorOS ships the same file in its own product/apex; LineageOS (0.5.06)
# has no product/apex at all, and its system_server died on every start ("Unable
# to parse: /product/apex/com.google.android.gmssystem.prodvic.apex", F8U, 11-14).
# Without the folder: product's top level copied on a small tmpfs (folders, empty
# files, links), each entry of the image bound back into it, plus the apex mount
# point, and One UI's /product/apex bound there. No overlay: this kernel refuses
# an overlay on an overlay, and later steps lay theirs on product's subfolders
# (product/etc's display configs); a bind keeps those on the image's own folders.
# Made after the whole-system overlays above (they need nothing mounted under
# system) and before anything else is mounted under product. An image with its
# own product/apex keeps it. ONEOS_GUEST_PRODUCT_APEX=0 leaves it out.
if [ "${ONEOS_GUEST_PRODUCT_APEX:-1}" = 1 ] && [ -d /product/apex ] && [ ! -e "$GUEST_PRODUCT/apex" ] && [ ! -L "$GUEST_PRODUCT/apex" ]; then
    if farm_dir "$GUEST_PRODUCT" "$STAGE/product_farm" apex/ && [ -d "$GUEST_PRODUCT/apex" ] &&
       $BB mount --bind /product/apex "$GUEST_PRODUCT/apex"; then
        $BB mount --make-rslave "$GUEST_PRODUCT/apex" 2>/dev/null || true
        echo "Host APEX files: One UI's /product/apex bound on ${GUEST_PRODUCT#$ROOTFS/}/apex (the image has none; its product top level bound into a copy with that mount point)"
    else
        echo "!!! WARNING: One UI's /product/apex not bound in the guest; PackageManagerService will fail on One UI's product APEXes"
    fi
fi
# An image whose product/apex holds only Google's Play services module under another name (the Pixel 7's Android 18
# preview: com.google.android.gmssystem.prodvic.prebuilt.apex; One UI lists /product/apex/com.google.android.gmssystem
# .prodvic.apex): One UI's file is missing there, and the preview's package manager threw on it at the APEX scan
# ("Unable to parse", system_server dead at every start; A36 12-05). Its own module is staged as gmssystem_payload.img
# anyway, so One UI's /product/apex is bound over it, as for an image without the folder. Only when every file in the
# image's folder is a gmssystem module and One UI's folder has a file the image's lacks.
if [ "${ONEOS_GUEST_PRODUCT_APEX:-1}" = 1 ] && [ -d /product/apex ] && [ -d "$GUEST_PRODUCT/apex" ] && [ ! -L "$GUEST_PRODUCT/apex" ] &&
   ! awk -v m="$GUEST_PRODUCT/apex" '$2 == m { f = 1 } END { exit !f }' /proc/mounts; then
    pa_own=$(ls "$GUEST_PRODUCT/apex" 2>/dev/null)
    pa_other=$(printf '%s\n' $pa_own | grep -v '^com\.google\.android\.gmssystem.*\.apex$')
    pa_missing=""
    for f in $(ls /product/apex 2>/dev/null); do [ -e "$GUEST_PRODUCT/apex/$f" ] || pa_missing="$pa_missing $f"; done
    if [ -n "$pa_own" ] && [ -z "$pa_other" ] && [ -n "$pa_missing" ]; then
        if $BB mount --bind /product/apex "$GUEST_PRODUCT/apex"; then
            $BB mount --make-rslave "$GUEST_PRODUCT/apex" 2>/dev/null || true
            echo "Host APEX files: One UI's /product/apex bound over the image's ($pa_own; One UI lists$pa_missing)"
        else
            echo "!!! WARNING: One UI's /product/apex not bound over the image's; PackageManagerService may fail on$pa_missing"
        fi
    fi
fi
# The camera's working folder /data/sec/camera, which One UI's init makes
# (vendor_secdir, the camera's own uid): the camera cannot make it, "AccessDenied
# /data/sec", and its post-processing lost every picture (run 19). In the
# guest's own /data (the stage), for the guest camera's uid once it has one.
# A stage where the camera never ran has no app data folder yet, so no uid here:
# guest_start.sh makes the folder once the guest's package manager has made the
# app's (data/oneos_samcam; 0.4.58 report f794c15d, Galaxy S25+: "can't create
# secureDirectory", no photo in the gallery).
rm -f "$STAGE/data/oneos_samcam"
[ $SAMCAM = 1 ] && touch "$STAGE/data/oneos_samcam"
if [ $SAMCAM = 1 ]; then
    CUID=""
    for CAMDATA in "$STAGE/data/user/0/com.sec.android.app.camera" "$STAGE/data/user_de/0/com.sec.android.app.camera" "$STAGE/data/data/com.sec.android.app.camera"; do
        [ -d "$CAMDATA" ] && [ ! -L "$CAMDATA" ] && { CUID=$(stat -c %u "$CAMDATA" 2>/dev/null); break; }
    done
    if [ -n "$CUID" ] && [ "$CUID" -ge 10000 ] && [ ! -L "$STAGE/data/sec" ] && [ ! -L "$STAGE/data/sec/camera" ]; then
        mkdir -p "$STAGE/data/sec/camera" && chown 0:0 "$STAGE/data/sec" && chmod 771 "$STAGE/data/sec" &&
            chown "$CUID:$CUID" "$STAGE/data/sec/camera" && chmod 2770 "$STAGE/data/sec/camera" &&
            $BB chcon -R u:object_r:app_data_file:s0 "$STAGE/data/sec" 2>/dev/null
        echo "Samsung Camera in the guest: data/sec/camera for uid $CUID"
    fi
fi
# Nothing OS: the apps under system/noth (Essential Space, Essential Recorder,
# the ringtone generator, Rakuten Aura) are in product/overlayfs_origin/
# system/noth, which a Nothing phone's init lays over /system/noth at boot; in
# the image system/noth/priv-app/<app> holds only an empty "<app>Mkdir"
# folder, so without init the apps were missing (run 15: no ringtones at all).
# The same read-only overlay here, after the camera's overlay on /system (a
# mount under it would be hidden by that one). ONEOS_GUEST_NOTH_APPS=0 leaves it.
NOTH_UP="$GUEST_PRODUCT/overlayfs_origin/system/noth"
if [ -d "$NOTH_UP" ] && [ -d "$ROOTFS/system/noth" ] && [ "${ONEOS_GUEST_NOTH_APPS:-1}" = 1 ]; then
    if mount | grep -q " $ROOTFS/system/noth type overlay"; then
        echo "Nothing apps: overlay on system/noth already there"
    elif $BB mount -t overlay overlay -o "ro,lowerdir=$NOTH_UP:$ROOTFS/system/noth" "$ROOTFS/system/noth"; then
        echo "Nothing apps: product/overlayfs_origin/system/noth over system/noth ($(ls "$NOTH_UP/priv-app" 2>/dev/null | tr '\n' ' '))"
    else
        echo "!!! WARNING: Nothing apps: the overlay on system/noth was refused"
    fi
    # The ringtone generator without its haptic library's Nothing Phone (3)
    # check (switcher/patches/nothing_ringtone_device.py).
    NTRG="$ROOTFS/system/noth/priv-app/NothingGenerateRingtoneService/NothingGenerateRingtoneService.apk"
    if [ -f "$STAGE/NothingGenerateRingtoneService_patched.apk" ] && [ -f "$NTRG" ] && [ ! -L "$NTRG" ] &&
       [ "${ONEOS_GUEST_NT_RINGTONES:-1}" = 1 ]; then
        chmod 644 "$STAGE/NothingGenerateRingtoneService_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/NothingGenerateRingtoneService_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/NothingGenerateRingtoneService_patched.apk" "$NTRG" &&
            $BB mount -o remount,bind,ro "$STAGE/NothingGenerateRingtoneService_patched.apk" "$NTRG" 2>/dev/null
        if [ "$(stat -c %d:%i "$NTRG" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/NothingGenerateRingtoneService_patched.apk")" ]; then
            echo "Nothing apps: NothingGenerateRingtoneService_patched.apk bound (haptics without a Nothing device name)"
        else
            echo "!!! WARNING: Nothing apps: the patched ringtone generator did not bind; the image's stays"
        fi
    fi
fi
# Nothing OS's ringtones: the generator (above) composes them from the kits in
# Nothing's /vendor/etc/customringtone (.aif parts, from Nothing's own vendor
# image; nothing_customringtone.tar in the set). The guest's /vendor is One
# UI's, so a read-only overlay on the guest's vendor/etc adds that folder; One
# UI's own /vendor is not touched (the guest's vendor is a slave bind).
# ONEOS_GUEST_NT_RINGTONES=0 leaves it out.
if [ -f "$STAGE/nothing_customringtone.tar" ] && [ "${ONEOS_GUEST_NT_RINGTONES:-1}" = 1 ] && [ -d "$ROOTFS/vendor/etc" ]; then
    NRV="$STAGE/nt_vendor_etc"
    if mount | grep -q " $ROOTFS/vendor/etc type overlay"; then
        echo "Nothing ringtones: overlay on vendor/etc already there"
    else
        mkdir -p "$NRV" && { mount | grep -q " $NRV " || $BB mount -t tmpfs -o size=8m,mode=755 tmpfs "$NRV"; } &&
            $BB mount --make-private "$NRV" 2>/dev/null
        rm -rf "$NRV/up" && mkdir -p "$NRV/up" &&
            $BB tar -xf "$STAGE/nothing_customringtone.tar" -C "$NRV/up" &&
            chown -R 0:0 "$NRV/up" && find "$NRV/up" -type d -exec chmod 755 {} + && find "$NRV/up" -type f -exec chmod 644 {} +
        $BB chcon -R u:object_r:vendor_configs_file:s0 "$NRV/up" 2>/dev/null || true
        if [ -d "$NRV/up/customringtone" ] &&
           $BB mount -t overlay overlay -o "ro,lowerdir=$NRV/up:$ROOTFS/vendor/etc" "$ROOTFS/vendor/etc"; then
            echo "Nothing ringtones: vendor/etc/customringtone ($(ls "$NRV/up/customringtone" | tr '\n' ' '))"
        else
            echo "!!! WARNING: Nothing ringtones: the overlay on vendor/etc was refused"
        fi
    fi
fi
# Nothing OS's own sounds: the ringtones of "Nothing Signals" (01_crossing ..
# 10_clwb), notifications, alarms and the UI sounds (camera click, ...) ship in
# Nothing's vendor image under product/media/audio, which its init lays over
# /product/media; the image's own product/media/audio holds four empty
# sounds.xml lists, so every sound list in the guest was empty (run 18: "Nothing
# Signals, 10 sounds", none shown; the defaults 01_crossing.ogg, 01_oi!.ogg and
# 01_trad.ogg missing). nothing_product_media.tar (from Nothing's vendor image;
# its haptic patterns, vendor/etc/richtapresources, are in the ringtone kit tar)
# goes over the guest's product/media read-only, where the media scanner reads
# built-in sounds. ONEOS_GUEST_NT_RINGTONES=0 leaves it out.
if [ -f "$STAGE/nothing_product_media.tar" ] && [ "${ONEOS_GUEST_NT_RINGTONES:-1}" = 1 ] && [ -d "$GUEST_PRODUCT/media" ] && [ ! -L "$GUEST_PRODUCT/media" ]; then
    NPM="$STAGE/nt_product_media"
    if mount | grep -q " $(readlink -f "$GUEST_PRODUCT/media") type overlay"; then
        echo "Nothing sounds: overlay on product/media already there"
    else
        mkdir -p "$NPM" && { mount | grep -q " $NPM " || $BB mount -t tmpfs -o size=16m,mode=755 tmpfs "$NPM"; } &&
            $BB mount --make-private "$NPM" 2>/dev/null
        rm -rf "$NPM/up" && mkdir -p "$NPM/up" &&
            $BB tar -xf "$STAGE/nothing_product_media.tar" -C "$NPM/up" &&
            chown -R 0:0 "$NPM/up" && find "$NPM/up" -type d -exec chmod 755 {} + && find "$NPM/up" -type f -exec chmod 644 {} +
        $BB chcon -R u:object_r:system_file:s0 "$NPM/up" 2>/dev/null || true
        if [ -d "$NPM/up/media/audio" ] &&
           $BB mount -t overlay overlay -o "ro,lowerdir=$NPM/up/media:$GUEST_PRODUCT/media" "$GUEST_PRODUCT/media"; then
            echo "Nothing sounds: product/media/audio ($(for d in "$NPM/up/media/audio"/*; do printf '%s %s, ' "$(ls "$d" | grep -c '\.ogg$')" "${d##*/}"; done))"
        else
            echo "!!! WARNING: Nothing sounds: the overlay on product/media was refused"
        fi
    fi
fi
# ColorOS's system_ext has no apex dir and the image is mounted read-only, so
# put a thin overlayfs on it to create the mount point. Its upper layer is a
# small tmpfs: overlayfs refuses an upper dir on the encrypted f2fs /data
# (EINVAL). return_to_oneui.sh unmounts $STAGE/system_ext_ov.
# With the signal poll (INJ=1) the same tmpfs is instead the top one of two
# lower layers (apex mount point and framework/oneos-telephony.jar), with no
# upper dir: a read-only overlay, which InjectedComponents requires (statvfs
# ST_RDONLY; on the rw form the jar is dropped from "validated paths").
# An overlay left by an earlier prepare is never unmounted here (umount
# propagation); the signal poll then goes ahead only if it is that read-only one
# with the same jar (checked below).
# With the Samsung IMS set (SEC_IMS=1) the staged tree is bind-mounted onto the
# guest's system_ext after the overlay is up (sec_ims_bind), not added as a second
# overlay lower layer, which some kernels reject (EINVAL). An overlay left by an
# earlier prepare cannot take it.
# The vendor NDK version One UI's vendor asks for (0.4.43). A guest framework manifest
# that does not list it fails VintfObject.verifyBuildAtBoot ("Vndk version 33 is not
# supported. Supported versions in framework manifest are: [ 34]"), and the guest shows
# "There's an internal problem with your device" at every boot (HyperOS on the S23s,
# reports 4cd02405, c70e1b54, 2d486da1; a Pixel GSI too). Empty when nothing is missing.
VNDK_NEED=$(sed -n '/<vendor-ndk>/,/<\/vendor-ndk>/s:.*<version>\([^<]*\)</version>.*:\1:p' /vendor/etc/vintf/compatibility_matrix.xml 2>/dev/null | head -n 1)
case "$VNDK_NEED" in *[!0-9]*) VNDK_NEED="" ;; esac
if [ -n "$VNDK_NEED" ] && cat "$ROOTFS/system/etc/vintf/manifest.xml" "$ROOTFS"/system/etc/vintf/manifest/*.xml \
        "$GUEST_SYSTEM_EXT"/etc/vintf/manifest.xml "$GUEST_SYSTEM_EXT"/etc/vintf/manifest/*.xml \
        "$GUEST_PRODUCT"/etc/vintf/manifest.xml "$GUEST_PRODUCT"/etc/vintf/manifest/*.xml 2>/dev/null |
        tr -d ' \t\n\r' | grep -q "<vendor-ndk><version>$VNDK_NEED</version>"; then
    VNDK_NEED=""
fi
# The fragment in an overlay layer ($1), merged with the framework manifest by libvintf.
vndk_fragment() {
    [ -n "$VNDK_NEED" ] || return 0
    mkdir -p "$1/etc/vintf/manifest" &&
        printf '<manifest version="1.0" type="framework">\n    <vendor-ndk>\n        <version>%s</version>\n    </vendor-ndk>\n</manifest>\n' "$VNDK_NEED" \
            > "$1/etc/vintf/manifest/oneos-vendor-ndk.xml" || return 1
    chmod 755 "$1/etc" "$1/etc/vintf" "$1/etc/vintf/manifest"; chmod 644 "$1/etc/vintf/manifest/oneos-vendor-ndk.xml"
    $BB chcon -R u:object_r:system_file:s0 "$1/etc/vintf" 2>/dev/null || true
    echo "VINTF: vendor-ndk $VNDK_NEED added to the guest's framework manifest (One UI's vendor matrix asks for it)"
    VNDK_NEED=""
}
SECIMS_BOUND=0
VIVO_SE=""
if { [ -d /system_ext/apex ] && [ -d "$GUEST_SYSTEM_EXT" ]; } || [ $INJ = 1 ] || [ $HWSM = 1 ] || [ $SEC_IMS = 1 ] || [ $SAMCAM = 1 ]; then
    if mount | grep -q " $GUEST_SYSTEM_EXT type overlay"; then
        echo "Overlay on $GUEST_SYSTEM_EXT already there (an earlier prepare), left as it is"
        [ $SEC_IMS = 1 ] && { SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"; echo "Samsung IMS in the guest: off (that overlay has no secims layer)"; }
        [ $SAMCAM = 1 ] && { SAMCAM=0; echo "Samsung Camera in the guest: off (that overlay has no mount points for it)"; }
    elif [ ! -d "$GUEST_SYSTEM_EXT/apex" ] || [ $INJ = 1 ] || [ $HWSM = 1 ] || [ $SEC_IMS = 1 ] || [ $SAMCAM = 1 ]; then
        OV="$STAGE/system_ext_ov"
        mkdir -p "$OV"
        mount | grep -q " $OV " || $BB mount -t tmpfs -o size=1m,mode=755 tmpfs "$OV"
        mkdir -p "$OV/up/apex"
        # vivo's package manager never scans /oem (F8U run 13, OriginOS CN: no package
        # cache entry for anything there, so the fold cutout overlay and the OneOS app
        # were missing and the status bar ignored the cover's camera hole). Their
        # folders go in system_ext instead: empty mount points here, bound in the /oem
        # step. With no partition-order config, system_ext overlays rank above vendor's
        # and product's (run 13: vendor 5, product 11), as /oem's did elsewhere.
        # ONEOS_GUEST_VIVO_SYSEXT=0 leaves them in /oem only.
        # 0.5.29: One UI 9.5's package manager does not scan /oem either (owner: "no OneOS app in the One UI 9.5
        # build and there is no return to One UI"; A17 dbb261b7: OneOSGuest.apk bound in /oem, never installed, the
        # user held Volume Up+Down after 26 min). The same system_ext folders for a One UI guest.
        if { [ -f "$ROOTFS/system/framework/vivo-services.jar" ] || grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; } &&
                [ "${ONEOS_GUEST_VIVO_SYSEXT:-1}" = 1 ]; then
            SE_LIST="app/OneOSGuest:OneOSGuest.apk"
            [ -f "$ROOTFS/system/framework/vivo-services.jar" ] && SE_LIST="$SE_LIST overlay/OneOSFoldCutout:OneOSFoldCutout.apk"
            # 0.5.77: the refresh default (120 Hz: no 60 Hz default vote) and the empty HIDL biometric list (no
            # FingerprintHandler loop at 93 % CPU on an AIDL-only phone) staged in /oem never reached OriginOS
            # (owner's A36 12-14: still the PRIORITY_DEFAULT_REFRESH_RATE 0-60 vote with OneOSDefaultRefresh.apk in /oem).
            [ -f "$ROOTFS/system/framework/vivo-services.jar" ] &&
                SE_LIST="$SE_LIST overlay/OneOSDefaultRefresh:OneOSDefaultRefresh.apk overlay/OneOSNoHidlBiometrics:OneOSNoHidlBiometrics.apk"
            for n in $SE_LIST; do
                d=${n%%:*}; f=${n#*:}
                # The OneOS app is staged as OneOSGuest.apk or guest_manager.apk (the /oem step names either OneOSGuest.apk).
                { [ -f "$STAGE/$f" ] || { [ "$f" = OneOSGuest.apk ] && [ -f "$STAGE/guest_manager.apk" ]; }; } &&
                    [ ! -e "$GUEST_SYSTEM_EXT/$d" ] || continue
                mkdir -p "$OV/up/$d" && VIVO_SE="$VIVO_SE $d"
            done
            for d in app overlay; do
                [ -d "$OV/up/$d" ] || continue
                find "$OV/up/$d" -type d -exec chmod 755 {} + 2>/dev/null
                $BB chcon -R u:object_r:system_file:s0 "$OV/up/$d" 2>/dev/null || true
            done
            # 0.5.35: One UI 9.5 installs a system package for a user only when its user-type allow list names it
            # (A17 0d249e83, 0.5.34: "PackageManager: Package is not in allowed list : com.fahadali.oneos.guest", the
            # OneOS app missing although bound in /system_ext/app/OneOSGuest). Its entry, beside it in system_ext.
            # 0.5.38: that message is not the user-type list. One UI 9.5's InstallPackageHelper.processParseResult
            # (PMRune.PM_ALLOWED_SYSTEM_PRELOAD_APPS) drops every system package SystemConfig's
            # <allowed-system-preload package=.../> entries do not name (the image's list:
            # /system/etc/sysconfig/allowed-system-preload-apps.xml, 1065 packages); 0.5.36 sessions still logged it with
            # the user-type entry in place (A57 2ba7dba7, One UI 9 -> 9.5). The OneOS app and the /oem overlays get
            # that entry too, and the fold RROs (F8U 12-03: Package is not in allowed list for the Fold8 / F8U framework
            # RRO and the SystemUI chip RRO: none of the panel values applied, rotation stayed mirrored, pill small).
            # 0.5.57: with the eSIM manager hidden (below, ONEOS_GUEST_ESIM_MANAGER), the phone's eSIM features are declared
            # unavailable here too: Samsung's SIM manager kept waiting on the hidden eSIM service (com.samsung.euicc
            # LpaService not found) and its page stayed busy (F8U 12-03). Live: SIM manager works; the active SIM as before.
            esim_off=""
            [ "${ONEOS_GUEST_ESIM_MANAGER:-0}" != 1 ] &&
                esim_off='    <unavailable-feature name="android.hardware.telephony.euicc" />
    <unavailable-feature name="android.hardware.telephony.euicc.mep" />'
            if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ -d "$OV/up/app/OneOSGuest" ]; then
                mkdir -p "$OV/up/etc/sysconfig" &&
                    printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' '<config>' \
                        '    <allowed-system-preload package="com.fahadali.oneos.guest" />' \
                        '    <allowed-system-preload package="oneos.overlay.pixel.statusbar" />' \
                        '    <allowed-system-preload package="oneos.overlay.phone.injection" />' \
                        '    <allowed-system-preload package="oneos.overlay.fold.cutout" />' \
                        '    <allowed-system-preload package="com.oneos.overlay.fold.oneui95.systemui" />' \
                        '    <allowed-system-preload package="com.oneos.overlay.fold8.oneui95" />' \
                        '    <allowed-system-preload package="com.oneos.overlay.f8u.oneui95" />' \
                        '    <install-in-user-type package="com.fahadali.oneos.guest">' \
                        '        <install-in user-type="FULL" />' '        <install-in user-type="SYSTEM" />' \
                        '    </install-in-user-type>' ${esim_off:+"$esim_off"} '</config>' > "$OV/up/etc/sysconfig/oneos-guest-user-types.xml" &&
                    chmod 755 "$OV/up/etc" "$OV/up/etc/sysconfig" && chmod 644 "$OV/up/etc/sysconfig/oneos-guest-user-types.xml" &&
                    $BB chcon -R u:object_r:system_file:s0 "$OV/up/etc" 2>/dev/null &&
                    echo "OneOS app: in One UI 9.5's allowed system preloads and user-type allow list (system_ext/etc/sysconfig)"
            fi
        fi
        # Features my_product declares (0.4.38): the container does not load
        # /my_product/etc/permissions, so the Find N6 global build had no Circle to
        # Search (ContextualManagerServiceExtImpl: mIsSupportCircleToSearch false; no
        # option under Gestures) and no large-screen mode (three-app split screen).
        # Only these software features, and only those the image itself declares;
        # its hardware ones (sensors, the curved display, eSIM) stay out.
        MPF=""
        for x in com.google.android.feature.CONTEXTUAL_SEARCH com.google.android.feature.CONTEXTUAL_SEARCH_LIVE_TRANSLATE \
                 com.google.android.feature.GEMINI_POWER_MENU com.google.lens.feature.CAMERA_INTEGRATION \
                 com.google.lens.feature.IMAGE_INTEGRATION oplus.feature.largescreen oplus.feature.largescreen.land; do
            case "$x" in oplus.feature.largescreen*) [ "${ONEOS_GUEST_FORM:-fold}" = fold ] || continue ;; esac
            grep -l -s "<feature name=\"$x\"" "$ROOTFS"/my_product/etc/permissions/*.xml >/dev/null || continue
            MPF="$MPF $x"
        done
        # Wireless charging & reverse wireless charging (PowerShare) in ColorOS Settings -> Battery -> Charging settings
        # (com.oplus.battery checks PackageManager.hasSystemFeature for oplus.power.onwirelesscharger.support
        # and oplus.power.wirelesschgwhenwired.support). Declared when the host Galaxy exposes Samsung's
        # wireless TX/RX sysfs nodes; guest_start.sh also registers the AppFeatureProvider keys (including
        # com.oplus.fullscene_plc_charge.support when pass_through exists) and bridges UI settings to sysfs.
        # ONEOS_GUEST_REVERSE_WIRELESS=0 leaves them out.
        if [ "${ONEOS_GUEST_REVERSE_WIRELESS:-1}" = 1 ] &&
           { [ -w /sys/class/power_supply/battery/wc_tx_en ] || [ -w /sys/class/power_supply/battery/batt_hv_wireless_pad_ctrl ] || [ -e /sys/class/power_supply/battery/wc_enable ]; } &&
           { [ -e "$ROOTFS/system/framework/oplus-services.jar" ] || [ -L "$ROOTFS/system/framework/oplus-services.jar" ]; }; then
            MPF="$MPF oplus.power.onwirelesscharger.support oplus.power.wirelesschgwhenwired.support"
        fi
        if [ -n "$MPF" ]; then
            mkdir -p "$OV/up/etc/permissions" &&
                { echo '<?xml version="1.0" encoding="utf-8"?>'; echo '<permissions>'
                  for x in $MPF; do echo "    <feature name=\"$x\" />"; done
                  echo '</permissions>'; } > "$OV/up/etc/permissions/oneos-my-product-features.xml" &&
                chmod 755 "$OV/up/etc" "$OV/up/etc/permissions" && chmod 644 "$OV/up/etc/permissions/oneos-my-product-features.xml" &&
                $BB chcon -R u:object_r:system_file:s0 "$OV/up/etc" 2>/dev/null
            echo "Features from my_product:$MPF"
        fi
        vndk_fragment "$OV/up" || echo "VINTF: could not write the vendor-ndk fragment on the overlay"
        if [ $SAMCAM = 1 ] && ! samcam_mountpoints "$OV/up" sysext; then
            SAMCAM=0; echo "Samsung Camera in the guest: off (no room for its mount points on the overlay's tmpfs)"
        fi
        if [ $HWSM = 1 ]; then
            mkdir -p "$OV/up/bin" && : > "$OV/up/bin/hwservicemanager" &&
                chmod 755 "$OV/up/bin" "$OV/up/bin/hwservicemanager" || HWSM=0
            $BB chcon u:object_r:system_file:s0 "$OV/up/bin" 2>/dev/null || true
            $BB chcon u:object_r:hwservicemanager_exec:s0 "$OV/up/bin/hwservicemanager" 2>/dev/null || true
        fi
        TAB_CAM_COMPAT=0
        if [ "$ONEUI95_TAB_S9_FE" = 1 ] && [ "${ONEOS_ONEUI_HOST_CAMERA:-1}" = 1 ] &&
           [ -f "$STAGE/OneOSTabS9FeCamCompat.jar" ] && [ ! -L "$STAGE/OneOSTabS9FeCamCompat.jar" ] &&
           [ -f /system/priv-app/SamsungCamera/SamsungCamera.apk ] &&
           grep -aq 'Lc5/m;' /system/priv-app/SamsungCamera/SamsungCamera.apk 2>/dev/null; then
            if mkdir -p "$OV/up/framework" &&
               cp "$STAGE/OneOSTabS9FeCamCompat.jar" "$OV/up/framework/OneOSTabS9FeCamCompat.jar" &&
               chmod 755 "$OV/up" "$OV/up/framework" &&
               chmod 644 "$OV/up/framework/OneOSTabS9FeCamCompat.jar"; then
                $BB chcon u:object_r:system_file:s0 "$OV/up/framework" "$OV/up/framework/OneOSTabS9FeCamCompat.jar" 2>/dev/null || true
                TAB_CAM_COMPAT=1
                echo "Camera: staged OneOSTabS9FeCamCompat.jar in $GUEST_SYSTEM_EXT/framework (OneUiVersion 90500 shim)"
            fi
        fi
        if [ $INJ = 1 ]; then
            mkdir -p "$OV/up/framework" && cp "$STAGE/oneos-telephony.jar" "$OV/up/framework/" &&
                chmod 755 "$OV/up" "$OV/up/framework" && chmod 644 "$OV/up/framework/oneos-telephony.jar"
            # A stage copy, labelled like the image's own framework files.
            $BB chcon u:object_r:system_file:s0 "$OV/up/framework" "$OV/up/framework/oneos-telephony.jar" 2>/dev/null || true
            if [ $SEC_IMS = 1 ] && ! secims_mountpoints "$OV/up"; then
                SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"
                echo "Samsung IMS in the guest: off (no room for its mount points on the overlay's tmpfs)"
            fi
            if $BB mount -t overlay overlay -o "ro,lowerdir=$OV/up:$GUEST_SYSTEM_EXT" "$GUEST_SYSTEM_EXT"; then
                echo "Read-only overlay on $GUEST_SYSTEM_EXT (apex mount point, framework/oneos-telephony.jar)"
                if [ $SEC_IMS = 1 ]; then
                    if sec_ims_bind; then SECIMS_BOUND=1; else
                        SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"
                        echo "Samsung IMS in the guest: off (bind-mount onto the read-only $GUEST_SYSTEM_EXT failed)"
                    fi
                fi
            else
                # The apex mount point matters more: today's rw form then.
                INJ=0
                rm -f "$OV/up/framework/oneos-telephony.jar"
                echo "Signal poll: off (read-only overlay on $GUEST_SYSTEM_EXT refused)"
            fi
        fi
        if [ $INJ = 0 ] && { [ ! -d "$GUEST_SYSTEM_EXT/apex" ] || [ $HWSM = 1 ] || [ $SEC_IMS = 1 ] || [ $SAMCAM = 1 ] || [ $TAB_CAM_COMPAT = 1 ]; }; then
            # Samsung 5.4 kernels with CONFIG_FASTUH_KDP trap EL2 inside
            # ovl_fill_super -> kdp_set_mnt_flags() on read-write overlayfs
            # (lowerdir=ext4, upperdir=tmpfs), causing an immediate WDT bite.
            OVL_RW_OK=1
            case "$(uname -r 2>/dev/null)" in 5.4.*) OVL_RW_OK=0 ;; esac
            mkdir -p "$OV/work"
            if [ "$OVL_RW_OK" = 1 ] && $BB mount -t overlay overlay \
                -o "lowerdir=$GUEST_SYSTEM_EXT,upperdir=$OV/up,workdir=$OV/work" \
                "$GUEST_SYSTEM_EXT"; then
                echo "Overlay on $GUEST_SYSTEM_EXT for the apex mount point$([ $HWSM = 1 ] && echo ' and bin/hwservicemanager')"
                if [ $SEC_IMS = 1 ]; then
                    if sec_ims_bind; then SECIMS_BOUND=1; else
                        SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"
                        echo "Samsung IMS in the guest: off (bind-mount onto $GUEST_SYSTEM_EXT failed)"
                    fi
                fi
            # The S23 FE's kernel refused the read-write form (0.4.67 3513fb67, OxygenOS 16: "Operation not
            # supported on transport endpoint", then no apex mount point for PackageManagerService). The
            # read-only form above (the stage's tmpfs as the top lower layer, no upper) gives the same mount
            # points, as it does wherever the telephony jar is injected.
            elif { echo "Read-write overlay on $GUEST_SYSTEM_EXT refused; kernel: $(dmesg 2>/dev/null | grep -i overlayfs | tail -n 2 | tr '\n' ' ')"
                   $BB mount -t overlay overlay -o "ro,lowerdir=$OV/up:$GUEST_SYSTEM_EXT" "$GUEST_SYSTEM_EXT"; }; then
                echo "Read-only overlay on $GUEST_SYSTEM_EXT for the apex mount point (the read-write form was refused)"
                if [ $SEC_IMS = 1 ]; then
                    if sec_ims_bind; then SECIMS_BOUND=1; else
                        SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"
                        echo "Samsung IMS in the guest: off (bind-mount onto the read-only $GUEST_SYSTEM_EXT failed)"
                    fi
                fi
            elif [ $SEC_IMS = 1 ] && { [ $NT_A16 = 1 ] || [ "$OVL_RW_OK" = 0 ]; }; then
                # Nothing OS 5 on One UI 8 (pull request #416) and kernel 5.4 hosts: bound copies without overlayfs below instead.
                echo "Samsung IMS in the guest: overlay on $GUEST_SYSTEM_EXT refused (bound copies without overlayfs next)"
            elif [ $SEC_IMS = 1 ] && [ -d "$GUEST_SYSTEM_EXT/apex" ]; then
                # 0.5.66 (S23 FE ColorOS 17 R2619, Australia: LTE only, no 3G): both overlay forms refused and
                # the image has its own apex mount point, so no copy of system_ext's top level follows below; Samsung
                # IMS was off and every call failed at once (VoLTE never registered). Its bound copies, as for
                # Nothing OS 5 on One UI 8.
                echo "Samsung IMS in the guest: overlay on $GUEST_SYSTEM_EXT refused (bound copies without overlayfs)"
                sec_ims_farm_bind
            elif [ $SEC_IMS = 1 ]; then
                SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"
                echo "Samsung IMS in the guest: off (overlay on $GUEST_SYSTEM_EXT refused)"
            fi
        fi
        # The android12-5.10 kernels (the S22 series, S23 FE, A25, A33, A53 on One UI 8) refuse
        # both overlay forms here (0.4.68 S908B 0e1c3360, S711B be228999 9d30c86d, S908E 15cf8a3f:
        # "Operation not supported on transport endpoint" twice), and PackageManagerService then
        # died on One UI's system_ext APEXes ("Unable to parse: /system_ext/apex/com.android.vndk.
        # v31.apex"). Without overlayfs: system_ext's top level copied on the stage's tmpfs
        # (folders, empty files, links), each entry bound from the image, plus the apex mount
        # point. The overlay's other additions (bin/hwservicemanager, etc/permissions features,
        # Samsung IMS and camera mount points) are not in it; those are off as on a refusal.
        if [ ! -d "$GUEST_SYSTEM_EXT/apex" ] && [ -d /system_ext/apex ] && ! mount | grep -q " $GUEST_SYSTEM_EXT type overlay"; then
            FARM="$OV/farm"; FORIG="$OV/orig"; fok=1; fn=0
            rm -rf "$FARM" && mkdir -p "$FARM/apex" "$FORIG" || fok=0
            for e in "$GUEST_SYSTEM_EXT"/* "$GUEST_SYSTEM_EXT"/.[!.]*; do
                [ $fok = 1 ] || break
                [ -e "$e" ] || [ -L "$e" ] || continue
                n=${e##*/}
                if [ -L "$e" ]; then cp -P "$e" "$FARM/$n" || fok=0
                elif [ -d "$e" ]; then mkdir -p "$FARM/$n" || fok=0
                else : > "$FARM/$n" || fok=0; fi
            done
            if [ $fok = 1 ]; then
                chmod 755 "$FARM" "$FARM/apex"
                $BB chcon -R u:object_r:system_file:s0 "$FARM" 2>/dev/null || true
                if $BB mount --bind "$GUEST_SYSTEM_EXT" "$FORIG" && $BB mount --bind "$FARM" "$GUEST_SYSTEM_EXT"; then
                    for e in "$FORIG"/* "$FORIG"/.[!.]*; do
                        [ -e "$e" ] && [ ! -L "$e" ] || continue
                        if $BB mount --bind "$e" "$GUEST_SYSTEM_EXT/${e##*/}"; then fn=$((fn + 1)); else fok=0; break; fi
                    done
                else
                    fok=0
                fi
            fi
            if [ $fok = 1 ] && [ -d "$GUEST_SYSTEM_EXT/apex" ]; then
                echo "system_ext without overlayfs: $fn entries of the image bound into a copy of its top level, with the apex mount point"
                # oneui8test13: the folders made in the overlay's layer above for the /oem step (One UI 9.5's
                # app/OneOSGuest) and the OneOS app's user-type entry were only in that layer, so on these
                # kernels the OneOS app was never installed (S22 / S22 Ultra on One UI 8, test11 e7d51e44,
                # 8ba80911: "OneOSGuest.apk not placed in /system_ext/app/OneOSGuest", "Package is not in
                # allowed list : com.fahadali.oneos.guest"). Each one gets its mount point in a bound copy of
                # its parent folder, and the entry file is bound into etc/sysconfig the same way.
                for d in $VIVO_SE; do
                    case "$d" in */*) ;; *) continue ;; esac
                    sp=${d%/*}; sn=${d##*/}
                    [ -d "$GUEST_SYSTEM_EXT/$sp" ] && [ ! -e "$GUEST_SYSTEM_EXT/$d" ] || continue
                    if farm_dir "$GUEST_SYSTEM_EXT/$sp" "$STAGE/sysext_${sp}_farm" "$sn/" && [ -d "$GUEST_SYSTEM_EXT/$d" ]; then
                        echo "system_ext without overlayfs: mount point $d added (a bound copy of $sp)"
                    else
                        echo "!!! system_ext without overlayfs: no mount point for $d; what goes there is left out"
                    fi
                done
                UTX="$OV/up/etc/sysconfig/oneos-guest-user-types.xml"
                if [ -f "$UTX" ] && [ -d "$GUEST_SYSTEM_EXT/etc" ]; then
                    utok=0
                    if [ -d "$GUEST_SYSTEM_EXT/etc/sysconfig" ]; then
                        farm_dir "$GUEST_SYSTEM_EXT/etc/sysconfig" "$STAGE/sysext_sysconfig_farm" oneos-guest-user-types.xml &&
                            $BB mount --bind "$UTX" "$GUEST_SYSTEM_EXT/etc/sysconfig/oneos-guest-user-types.xml" && utok=1
                    else
                        farm_dir "$GUEST_SYSTEM_EXT/etc" "$STAGE/sysext_etc_farm" sysconfig/ &&
                            $BB mount --bind "$OV/up/etc/sysconfig" "$GUEST_SYSTEM_EXT/etc/sysconfig" && utok=1
                    fi
                    [ $utok = 1 ] && echo "OneOS app: user-type entry bound into system_ext/etc/sysconfig (no overlayfs)" ||
                        echo "!!! OneOS app: could not bind its user-type entry; One UI's package manager may leave it out"
                fi
                # Nothing OS 5 on One UI 8 (pull request #416, ItsJustJoshDev, tested on the S22 S901E): Samsung IMS's
                # mount points the same way, each in a bound copy of its folder (only names the image lacks), then
                # sec_ims_bind. Every other system keeps IMS off on these kernels, as before.
                # 0.5.70 (S22 Ultra R2828, E55 R2804: Infinity-X, LineageOS and PixelOS on One UI 8): without
                # overlayfs the empty bin/hwservicemanager (HIDL, above) was only on $OV/up, which nothing mounts here,
                # so these images took HIDL for absent and surfaceflinger aborted ("failed to get hwcomposer
                # service"). farm_dir makes it an empty file in a copy of bin; access() is all libhidlbase does.
                if [ $HWSM = 1 ] && [ -d "$GUEST_SYSTEM_EXT/bin" ] && [ ! -e "$GUEST_SYSTEM_EXT/bin/hwservicemanager" ] &&
                   [ ! -L "$GUEST_SYSTEM_EXT/bin/hwservicemanager" ]; then
                    if farm_dir "$GUEST_SYSTEM_EXT/bin" "$STAGE/sysext_bin_farm" hwservicemanager &&
                       [ -f "$GUEST_SYSTEM_EXT/bin/hwservicemanager" ]; then
                        echo "HIDL: empty hwservicemanager added to a bound copy of system_ext/bin (no overlayfs)"
                    else
                        echo "!!! HIDL: could not add hwservicemanager to a bound copy of system_ext/bin"
                    fi
                fi
                if { [ $NT_A16 = 1 ] || [ "$OVL_RW_OK" = 0 ]; } && [ $SEC_IMS = 1 ] && [ $SECIMS_BOUND = 0 ]; then
                    sec_ims_farm_bind
                fi
                # 0.5.51: Samsung Camera's system_ext entries (priv-app/SamsungCamera, its jars and permission
                # files) the same way, from a layer of their own: only the camera's mount points, nothing else of
                # the overlay's layer, so a session without the camera stays as before.
                if [ $SAMCAM = 1 ] && [ "${ONEOS_MERGE_UP:-0}" = 1 ]; then
                    SEUP="$STAGE/samcam_se_up"
                    $BB umount -l "$SEUP" 2>/dev/null; mkdir -p "$SEUP"
                    if $BB mount -t tmpfs -o size=1m,mode=755 tmpfs "$SEUP" && $BB mount --make-private "$SEUP" &&
                       samcam_mountpoints "$SEUP" sysext && SEM=$(merge_up "$SEUP" "$GUEST_SYSTEM_EXT" "$STAGE/samcam_se_merge") &&
                       samcam_bind sysext "$GUEST_SYSTEM_EXT"; then
                        SAMCAM_BOUND=1
                        echo "Samsung Camera: system_ext without overlayfs; its mount points in bound copies of $SEM folder(s)"
                        echo "Samsung Camera: system_ext bound copies of: $(awk '{print $1}' "$STAGE/samcam_se_merge/groups" 2>/dev/null | sort -u | tr '\n' ' ')"
                    else
                        SAMCAM=0; echo "Samsung Camera in the guest: off (system_ext without overlayfs: its bound copies failed)"
                    fi
                fi
            else
                awk -v r="$GUEST_SYSTEM_EXT/" 'index($2, r) == 1 {print $2}' /proc/mounts | sort -r | while read -r m; do $BB umount -l "$m"; done
                grep -q " $GUEST_SYSTEM_EXT tmpfs " /proc/mounts && $BB umount -l "$GUEST_SYSTEM_EXT"
                $BB umount -l "$FORIG" 2>/dev/null
                echo "!!! system_ext without overlayfs: the bound copy failed, left as the image has it"
            fi
        fi
        # The Samsung IMS set binds onto either overlay (the read-only one through the
        # mount points made in its layer); an earlier prepare's overlay has none.
        [ $SEC_IMS = 1 ] && [ $SECIMS_BOUND = 0 ] && { SEC_IMS=0; rm -f "$STAGE/data/oneos_sec_ims"; echo "Samsung IMS in the guest: off (no writable overlay to bind onto)"; }
        # Samsung Camera's mount points are in the overlay's own layer, so the
        # read-only form takes it as well.
        if [ $SAMCAM = 1 ] && [ "${SAMCAM_BOUND:-0}" != 1 ]; then
            if mount | grep -q " $GUEST_SYSTEM_EXT type overlay" && samcam_bind sysext "$GUEST_SYSTEM_EXT"; then SAMCAM_BOUND=1; else
                SAMCAM=0; echo "Samsung Camera in the guest: off (bind-mount onto $GUEST_SYSTEM_EXT failed)"
            fi
        fi
        if [ $HWSM = 1 ]; then
            if [ -f "$GUEST_SYSTEM_EXT/bin/hwservicemanager" ]; then
                echo "HIDL: the guest sees system_ext/bin/hwservicemanager (an empty file; One UI's hwservicemanager $(pidof hwservicemanager) answers) for this phone's HIDL-only $HWSM_WHY"
            else
                echo "!!! HIDL: no system_ext/bin/hwservicemanager in the guest; it will not find this phone's HIDL-only $HWSM_WHY"
            fi
        fi
    fi
    # No overlay of ours on system_ext (or an earlier prepare's): the vendor-ndk version goes into
    # a bound copy of the system framework manifest instead.
    VM="$ROOTFS/system/etc/vintf/manifest.xml"
    if [ -n "$VNDK_NEED" ] && [ -f "$VM" ] && [ ! -L "$VM" ] && grep -q '</manifest>' "$VM"; then
        awk -v v="$VNDK_NEED" '/<\/manifest>/ && !d { print "    <vendor-ndk>"; print "        <version>" v "</version>"; print "    </vendor-ndk>"; d = 1 } { print }' \
            "$VM" > "$STAGE/oneos_vintf_manifest.xml" &&
            chmod 644 "$STAGE/oneos_vintf_manifest.xml" && $BB chcon u:object_r:system_file:s0 "$STAGE/oneos_vintf_manifest.xml" 2>/dev/null
        $BB mount --bind "$STAGE/oneos_vintf_manifest.xml" "$VM" &&
            echo "VINTF: vendor-ndk $VNDK_NEED added to a bound copy of the guest's system manifest (One UI's vendor matrix asks for it)"
        VNDK_NEED=""
    fi
    if [ -d /system_ext/apex ]; then
        if [ -d "$GUEST_SYSTEM_EXT/apex" ]; then
            mount | grep -q " $GUEST_SYSTEM_EXT/apex " || $BB mount --bind /system_ext/apex "$GUEST_SYSTEM_EXT/apex"
            $BB mount --make-rslave "$GUEST_SYSTEM_EXT/apex" 2>/dev/null || true
            echo "Bound host /system_ext/apex -> $GUEST_SYSTEM_EXT/apex"
        else
            echo "!!! WARNING: no $GUEST_SYSTEM_EXT/apex mount point; PackageManagerService will fail on host system_ext apexes"
        fi
    fi
fi
# Native IServiceManager AP3A translator (libbinder{64,32}_ap3a.so + libo.so) for running
# unmodified prebuilt Android 15 QPR1+/16/17 AOSP or OEM GSIs on One UI 7 (SDK 35 AP3A) hosts.
# Placed after the system_ext overlay/no-overlayfs and sec_ims_farm_bind steps so replacing
# system_ext's top level (for images without system_ext/apex, e.g. LineageOS 24) cannot drop
# the libo.so bind mount; farm_dir uses --rbind so existing secims lib64 binds are preserved.
if [ -f "$STAGE/libbinder64_ap3a.so" ] && [ -f "$STAGE/libo_arm64.so" ] && [ -f "$ROOTFS/system/lib64/libbinder.so" ]; then
    SEXT_L64="$ROOTFS/system/system_ext/lib64"
    [ -d "$SEXT_L64" ] || SEXT_L64="$ROOTFS/system_ext/lib64"
    if [ -d "$SEXT_L64" ]; then
        chown 0:0 "$STAGE/libo_arm64.so" "$STAGE/libbinder64_ap3a.so" 2>/dev/null || true
        chmod 644 "$STAGE/libo_arm64.so" "$STAGE/libbinder64_ap3a.so" 2>/dev/null || true
        $BB chcon u:object_r:system_lib_file:s0 "$STAGE/libo_arm64.so" "$STAGE/libbinder64_ap3a.so" 2>/dev/null || true
        if farm_dir "$SEXT_L64" "$STAGE/ap3a_sext_lib64" libo.so &&
           $BB mount --bind "$STAGE/libo_arm64.so" "$SEXT_L64/libo.so" &&
           $BB mount --bind "$STAGE/libbinder64_ap3a.so" "$ROOTFS/system/lib64/libbinder.so"; then
            $BB mount -o remount,bind,ro "$SEXT_L64" 2>/dev/null || true
            $BB mount -o remount,bind,ro "$SEXT_L64/libo.so" 2>/dev/null || true
            $BB mount -o remount,bind,ro "$ROOTFS/system/lib64/libbinder.so" 2>/dev/null || true
            echo "AP3A ServiceManager bridge: bound disk-backed ro 64-bit libbinder.so + libo.so in $SEXT_L64"
        else
            unfarm_dir "$SEXT_L64" "$STAGE/ap3a_sext_lib64"
            echo "!!! AP3A ServiceManager bridge: 64-bit bind failed"
        fi
    fi
    if [ -f "$STAGE/libbinder32_ap3a.so" ] && [ -f "$STAGE/libo_arm32.so" ] && [ -f "$ROOTFS/system/lib/libbinder.so" ]; then
        SEXT_L32="$ROOTFS/system/system_ext/lib"
        [ -d "$SEXT_L32" ] || SEXT_L32="$ROOTFS/system_ext/lib"
        if [ -d "$SEXT_L32" ]; then
            chown 0:0 "$STAGE/libo_arm32.so" "$STAGE/libbinder32_ap3a.so" 2>/dev/null || true
            chmod 644 "$STAGE/libo_arm32.so" "$STAGE/libbinder32_ap3a.so" 2>/dev/null || true
            $BB chcon u:object_r:system_lib_file:s0 "$STAGE/libo_arm32.so" "$STAGE/libbinder32_ap3a.so" 2>/dev/null || true
            if farm_dir "$SEXT_L32" "$STAGE/ap3a_sext_lib32" libo.so &&
               $BB mount --bind "$STAGE/libo_arm32.so" "$SEXT_L32/libo.so" &&
               $BB mount --bind "$STAGE/libbinder32_ap3a.so" "$ROOTFS/system/lib/libbinder.so"; then
                $BB mount -o remount,bind,ro "$SEXT_L32" 2>/dev/null || true
                $BB mount -o remount,bind,ro "$SEXT_L32/libo.so" 2>/dev/null || true
                $BB mount -o remount,bind,ro "$ROOTFS/system/lib/libbinder.so" 2>/dev/null || true
                echo "AP3A ServiceManager bridge: bound disk-backed ro 32-bit libbinder.so + libo.so in $SEXT_L32"
            else
                unfarm_dir "$SEXT_L32" "$STAGE/ap3a_sext_lib32"
            fi
        fi
    fi
fi
if [ $INJ = 1 ]; then
    if ! grep -q " $GUEST_SYSTEM_EXT overlay ro[, ]" /proc/mounts; then
        INJ=0
        echo "Signal poll: off (no read-only overlay on $GUEST_SYSTEM_EXT, which the injection needs)"
    elif ! cmp -s "$GUEST_SYSTEM_EXT/framework/oneos-telephony.jar" "$STAGE/oneos-telephony.jar"; then
        INJ=0
        echo "Signal poll: off ($GUEST_SYSTEM_EXT/framework/oneos-telephony.jar missing or not the staged one)"
    fi
fi
# Display configs for the phone's two panels in a Pixel guest (run 49), in a
# read-only overlay on the guest's product/etc, made before anything is bound
# into product/etc (the seapp files below). Without a display_*.xml for these
# panels (One UI's vendor has Qualcomm reference files for other display ids)
# the Pixel framework maps its brightness linearly onto Samsung's composer
# float, which Samsung's composer maps linearly onto panel0-backlight
# 0..13510 (about 2650 nits at the top): adaptive brightness aimed at the wrong
# levels. And it had no proximity sensor: the phone's only
# android.sensor.proximity ("Palm Proximity Sensor", handle "_ear") lives in
# One UI's framework. Each file gives One UI's own nits -> float pairs (the
# table of patches/OneOSPanelBacklight.smali, from One UI's SurfaceFlinger
# logs; from 0.0026, the lowest level One UI uses, up to 520 nits, no high
# brightness mode yet) and names Samsung's IR proximity sensor
# (com.samsung.sensor.physical_proximity, wake-up; system_server passes its
# SSENSOR permission). DisplayDeviceConfig reads product/etc/displayconfig
# before vendor; display_port_147.xml is the inner panel, 148 the cover.
# The Z Fold8 Ultra gets both ports and the proximity sensor; every other
# phone (0.4.34) gets the curve for its own panel ports, an approximation of
# its panel that still beats the image's own phone's curve (below).
# ColorOS and Infinity-X (OPPO's framework) have their own brightness path
# (samsung_backlight_curve.py).
# ONEOS_GUEST_DISPLAY_CONFIG=0 leaves it out.
# ddc_xml wide: the same curve from the lowest float to 1.0, for a framework
# whose brightness range is wider than One UI's (HyperOS: 3.66255E-4 to 1.0;
# with the plain curve DisplayDeviceConfig threw "Min or max values are
# invalid" and system_server died at once, fifth HyperOS run). Samsung's
# composer maps the float linearly onto the panel's backlight, and the curve's
# own slope (0.196 = 520 nits, a quarter of the backlight about 660) puts 1.0
# at about 2600 nits, the panel's peak. DisplayDeviceConfig wants the curve's
# first float at or below the framework's config_screenBrightnessSettingMinimumFloat:
# vivo OriginOS's is 7.0E-5 ("raw min=3.66255E-4 ... backlight min=7.0E-5", second
# OriginOS run), so the wide curve started at 1.0E-5 (0.05 nits). LineageOS 24
# on the Galaxy A16 (MediaTek) has a minimum of 0.0 ("raw min=1.0E-5 ...
# backlight min=0.0", 0.5.07 report 83fa9a85, system_server died on
# android.display at every start), so since 0.5.08 the curve starts at 0.0, the
# lowest float any framework can ask for, with HyperOS's 3.66255E-4 point kept.
# Every panel by its own scale (0.4.35): Samsung's composer float is One UI's
# brightness over its brightnessMaximum (dumpsys display: the panel's peak
# over about 500 nits; the backlight's max over it is 255 or 2550 on every
# probe), so the Z Fold8 Ultra's floats (brightnessMaximum 5.2980394) times
# 5.2980394 / this panel's give the same nits. Up to 0.4.34 every phone took
# the Fold's floats: a Z Fold5 or Flip5 (3.0) or an S23 (2.4) got half to two
# thirds of the nits each step asked for. $2 is the panel's brightnessMaximum
# (display_modes_host.log); outside 1.5..8 the Fold's own floats.
# 0.5.57: Galaxy As whose composer takes no brightness (useSurfaceControl=false in the guest's display dump:
# A15, A16, A17, A24, A26, A34, A35, guest_start.sh's bridge comment). There the guest's float reaches the panel
# through Samsung's lights HAL as node 1 + 254 x float, and node 255 is One UI's slider top (A15 9eecc45a: node 255
# = 420 nits of a 483 range, One UI brightnessMaximum 1.894 = 483/255). The curve below and the range overlay were
# made for the composer path, where 1.0 is the panel's peak: on the A15 the guest's 100 % came out near node 76
# (OneOSBrightnessRange34's 0.294 top, chosen for the A36) and its default at node 8, 7 nits ("Brightness is very
# low"). The bridge (guest_start.sh) writes what it saw to the guest's data/oneos_bl_usc; until it has, the models
# above. ONEOS_GUEST_BL_LIGHTS=0/1 overrides.
BL_LIGHTS=0
case "$(head -n 1 "$STAGE/data/oneos_bl_usc" 2>/dev/null)" in
    false) BL_LIGHTS=1 ;;
    true) BL_LIGHTS=0 ;;
    *) case "$(getprop ro.product.model)" in SM-A155*|SM-A156*|SM-A165*|SM-A166*|SM-A175*|SM-A176*|SM-A245*|SM-A266*|SM-A346*|SM-A356*) BL_LIGHTS=1 ;; esac ;;
esac
case "${ONEOS_GUEST_BL_LIGHTS:-}" in 0|1) BL_LIGHTS=$ONEOS_GUEST_BL_LIGHTS ;; esac
# The curve by the lights HAL's scale: not for HyperOS or OriginOS (their own brightness code).
DDC_LIGHTS=$BL_LIGHTS
{ [ -e "$ROOTFS/system/framework/miui-services.jar" ] || [ -e "$ROOTFS/system/framework/vivo-services.jar" ]; } && DDC_LIGHTS=0
ddc_xml() {
    cat <<'DDCEOF'
<?xml version="1.0" encoding="utf-8"?>
<!-- OneOS (guest_prepare.sh): One UI's nits for Samsung's composer float on this panel, and Samsung's IR proximity sensor. -->
<displayConfiguration>
    <screenBrightnessMap>
DDCEOF
    # Only the Tab S9 FE's LCD (brightnessMaximum 1.176) scales from 1.0; every other phone from 1.5.
    # On a lights-HAL panel (DDC_LIGHTS) the caller passes 1.0: One UI's own floats, 1.0 = node 255.
    awk -v wide="$1" -v m="${2:-}" -v lo="$({ [ "${TAB_S9_FE_HOST:-0}" = 1 ] || [ "${DDC_LIGHTS:-0}" = 1 ]; } && echo 1.0 || echo 1.5)" 'BEGIN {
        ref = 5.2980394; k = 1
        if (m + 0 >= lo + 0 && m + 0 <= 8) k = ref / m
        n = split("0.0026:2.21 0.00333:3.0 0.005015:5.0 0.00694:7.5 0.008891:10.4 0.012079:15.0 0.015279:20.0 0.021151:30.0 0.026566:40.0 0.03701:60.0 0.045723:80.0 0.054391:100.0 0.068653:135.0 0.082069:170.0 0.093062:200.0 0.110574:250.0 0.127287:300.0 0.158918:400.0 0.188764:500.0 0.196299:520.0", pt, " ")
        if (wide == "wide") printf "        <point><value>0.0</value><nits>0.05</nits></point>\n        <point><value>0.000366255</value><nits>0.3</nits></point>\n"
        for (i = 1; i <= n; i++) {
            split(pt[i], v, ":"); f = v[1] * k
            if (f >= 1.0) break
            printf "        <point><value>%.6g</value><nits>%s</nits></point>\n", f, v[2]
        }
        # The top: the panel peak, 2600 nits on the Fold (490.75 per unit of brightnessMaximum).
        if (wide == "wide") printf "        <point><value>1.0</value><nits>%.1f</nits></point>\n", 2600.0 / k
    }'
    cat <<'DDCEOF'
    </screenBrightnessMap>
DDCEOF
    if [ -n "${3:-}" ] && [ -n "${4:-}" ] && [ -n "${5:-}" ]; then
        printf '    <densityMapping><density><width>%s</width><height>%s</height><density>%s</density></density></densityMapping>\n' "$3" "$4" "$5"
    fi
    cat <<'DDCEOF'
    <proxSensor>
        <type>com.samsung.sensor.physical_proximity</type>
    </proxSensor>
</displayConfiguration>
DDCEOF
}
# 0.5.57: auto brightness by One UI's nits. An AOSP framework's own auto-brightness curve
# (config_autoBrightnessLevels) maps lux straight to the brightness float, and on Samsung's composer 1.0 is the
# panel's peak: LineageOS on the A36 went to 1.0 (about 1670 nits) from 255 lux, 100 % at 307 and 821 lux
# indoors where One UI sits near 300 nits (owner, 2026-12-03: "the brightness goes to extreme Max"). This adds
# an <autoBrightness> lux -> float map (Android 15's luxToBrightnessMapping; older frameworks skip the unknown
# element) whose floats come from the file's own screenBrightnessMap, so each panel gets the same nits: about 145
# at 100 lux, 450 at 1000 lux, the peak only in direct sun (20000 lux). Not for a One UI guest (Samsung's own
# curves), HyperOS or OriginOS (their own brightness code). ONEOS_GUEST_AUTO_BRIGHTNESS=0 leaves it out.
ddc_auto() {
    awk '
/<point><value>/ {
    v = $0; sub(/.*<value>/, "", v); sub(/<\/value>.*/, "", v)
    n = $0; sub(/.*<nits>/, "", n); sub(/<\/nits>.*/, "", n)
    np++; fv[np] = v + 0; nv[np] = n + 0
}
/<\/displayConfiguration>/ && np > 1 && !done {
    split("0:4 1:8 5:20 10:35 20:55 40:85 70:115 100:145 200:210 300:260 500:330 1000:450 2000:550 4000:750 7000:1000 10000:1300 20000:9999", c, " ")
    print "    <autoBrightness enabled=\"true\">"
    print "        <luxToBrightnessMapping>"
    print "            <mode>default</mode>"
    print "            <setting>normal</setting>"
    print "            <map>"
    last = -1
    for (i = 1; i in c; i++) {
        split(c[i], p, ":"); want = p[2] + 0; f = fv[np]
        if (want <= nv[1]) f = fv[1]
        else for (j = 2; j <= np; j++) if (want <= nv[j]) { f = fv[j-1] + (fv[j] - fv[j-1]) * (want - nv[j-1]) / (nv[j] - nv[j-1]); break }
        if (f > 1.0) f = 1.0
        if (f <= last) continue
        last = f
        printf "                <point><first>%s</first><second>%.6g</second></point>\n", p[1], f
    }
    print "            </map>"
    print "        </luxToBrightnessMapping>"
    print "    </autoBrightness>"
    done = 1
}
{ print }' "$1"
}
PETC="$GUEST_PRODUCT/etc"
if [ -e "$ROOTFS/system/framework/oplus-services.jar" ] || [ -L "$ROOTFS/system/framework/oplus-services.jar" ]; then
    OPLUS_LUX_XML="$STAGE/data/system/multimedia_display_brightness_config.xml"
    if [ "${ONEOS_GUEST_DISPLAY_CONFIG:-1}" != 1 ] || [ "${ONEOS_GUEST_OPLUS_LUX_CURVE:-1}" != 1 ]; then
        rm -f "$OPLUS_LUX_XML"
        echo "Display config: ColorOS/Oplus auto-brightness curve left as image default"
    else
        mkdir -p "$STAGE/data/system" &&
        cat > "$OPLUS_LUX_XML" <<'OPLUSLUXEOF' &&
<?xml version="1.0" encoding="utf-8"?>
<filter-conf>
    <version>2099123101</version>
    <lux_table manufacture="unknown">
        <lux>0, 7.5</lux>
        <lux>1, 14.0</lux>
        <lux>2, 22.0</lux>
        <lux>4, 34.0</lux>
        <lux>8, 52.0</lux>
        <lux>15, 76.0</lux>
        <lux>30, 105.0</lux>
        <lux>60, 132.0</lux>
        <lux>120, 160.0</lux>
        <lux>250, 200.0</lux>
        <lux>500, 260.0</lux>
        <lux>1000, 365.0</lux>
        <lux>2000, 495.0</lux>
        <lux>3500, 520.0</lux>
    </lux_table>
    <hbm_lux_table manufacture="unknown">
        <lux enter="3500" exit="2500">3500, 750.0</lux>
        <lux enter="5000" exit="3800">5000, 1000.0</lux>
        <lux enter="8000" exit="6000">8000, 1300.0</lux>
        <lux enter="12000" exit="9000">12000, 1600.0</lux>
        <lux enter="20000" exit="15000">20000, 1950.0</lux>
    </hbm_lux_table>
</filter-conf>
OPLUSLUXEOF
        chown 1000:1000 "$OPLUS_LUX_XML" 2>/dev/null || true
        chmod 644 "$OPLUS_LUX_XML" &&
        $BB chcon u:object_r:system_data_file:s0 "$OPLUS_LUX_XML" 2>/dev/null || true
        echo "Display config: ColorOS/Oplus One UI lux & HBM curve written ($OPLUS_LUX_XML)"
    fi
fi
if [ "${ONEOS_GUEST_DISPLAY_CONFIG:-1}" != 1 ]; then
    echo "Display config: the image's own (ONEOS_GUEST_DISPLAY_CONFIG=0)"
elif [ ! -d "$PETC" ] || [ -L "$PETC" ]; then
    echo "Display config: no product/etc folder in the image, left out"
# Only our own overlay counts as an earlier prepare's (lowerdir = product_etc_ov). 0.5.14's Samsung Camera
# overlay on LineageOS's /system leaves its own overlay mount on system/product/etc, and this check took
# it for ours: no One UI curve, LineageOS's default one (100 % at 255 lux, the panel's peak) on every
# Galaxy (A36, 2026-11-15: full bright and full low by turns, heat). Over another mount ours stacks on top.
elif grep -q " $PETC overlay .*lowerdir=$STAGE/product_etc_ov/up:" /proc/mounts; then
    echo "Display config: overlay on product/etc already there (an earlier prepare), left as it is"
elif $BB awk -v m="$PETC/displayconfig" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
    echo "Display config: product/etc/displayconfig copy already bound (an earlier prepare), left as it is"
elif [ -e "$PETC/displayconfig/display_port_147.xml" ] || [ -e "$PETC/displayconfig/display_port_148.xml" ]; then
    echo "Display config: the image has its own display_port_147/148, left as it is"
else
    # An image with configs for its own panels only (HyperOS: display_id_<Xiaomi
    # panel>.xml) gets ours next to them in the merged folder; without a nits
    # mapping for the Fold's panels Xiaomi's brightness code ignored the slider
    # ("requesting nits when no mapping exists", 3 % brightness; 2026-10-25).
    # Always the wide curve. Up to 0.4.32 it was used only for an image that
    # ships its own product/etc/displayconfig, which says nothing about the
    # range its framework asks for: HyperOS happened to have both, Nothing OS
    # 5.0 has the wide range (0.035433073 = 4.5/127 to 1.0) and no folder, so
    # it got the plain curve and DisplayDeviceConfig threw the same
    # "Min or max values are invalid; raw min=0.0026; raw max=0.196299" as the
    # fifth HyperOS run -- system_server died on the android.display thread
    # before the first frame (first Nothing run, 2026-10-30).
    # Between 0.0026 and 0.196299 the curve is unchanged, so a framework whose
    # range sits inside One UI's reads exactly what it read before; the two
    # extra points only carry the same slope out to the ends of the float
    # range, which every Android brightness range is inside. There is no range
    # the plain curve covers and this one does not.
    DDC_RANGE=wide
    [ -e "$PETC/displayconfig" ] &&
        echo "Display config: the image's own product/etc/displayconfig ($(ls "$PETC/displayconfig" | tr '\n' ' ')) is kept; the Fold's two port files are added"
    DOV="$STAGE/product_etc_ov"
    mkdir -p "$DOV"
    if ! mount | grep -q " $DOV "; then
        $BB mount -t tmpfs -o size=8m,mode=755 tmpfs "$DOV" && $BB mount --make-private "$DOV" 2>/dev/null
    fi
    mkdir -p "$DOV/up/displayconfig"
    # Every other phone: the same One UI curve for the ports of its own built-in
    # panels, which the switch read from One UI's SurfaceFlinger
    # (display_modes_host.log), and no proximity entry (the sensor's name is the
    # Fold8 Ultra's). Samsung's composer maps the float onto the panel's
    # backlight linearly on every Galaxy, so an image's own curve (its phone's
    # panel) aims the slider and auto brightness at the wrong levels: Infinity-X
    # on the S25 Ultra took 0.28 for 98 nits and 0.0 for 1 nit (0.4.32/0.4.33
    # reports f0fffbb5, 9d0bf2e2, 3e9af08a), and HyperOS, with no mapping for the
    # panel at all, sent -1.0 from the slider and sat at 5 of 12750 (cfa53628).
    DDC_PORTS="147 148"
    DDC_PROX=1
    _HOST_PORTS=$(sed -n 's/^Display [0-9]* (HWC display [0-9]*): port=\([0-9]*\) .*/\1/p' "$STAGE/display_modes_host.log" 2>/dev/null | sort -u | tr '\n' ' ')
    if [ "${ONEOS_GUEST_FORM:-fold}" != fold ] || [ "${ONEOS_PROFILE:-f8u}" != f8u ] ||
       { [ -n "$_HOST_PORTS" ] && ! echo " $_HOST_PORTS " | grep -q ' 147 '; }; then
        DDC_PORTS="$_HOST_PORTS"
        if [ -e /sys/class/sensors/proximity_sensor ] &&
           LC_ALL=C /system/bin/grep -aqF "com.samsung.sensor.physical_proximity" /vendor/lib64/sensors*.so 2>/dev/null; then
            DDC_PROX=1
        else
            DDC_PROX=0
        fi
    fi
    [ -n "$DDC_PORTS" ] || echo "Display config: no panel ports from One UI's SurfaceFlinger (display_modes_host.log), none written"
    DDC_MAX=""
    for port in $DDC_PORTS; do
        # One UI's brightnessMaximum for this panel (dumpsys display, captured
        # by the switch while One UI was up).
        m=$(grep 'DisplayDeviceInfo{' "$STAGE/display_modes_host.log" 2>/dev/null | grep -E "port=$port[},]" |
            sed -n 's/.*brightnessMaximum \([0-9.]*\).*/\1/p' | head -n 1)
        [ "$DDC_LIGHTS" = 1 ] && m=1.0
        DDC_MAX="$DDC_MAX $port:${m:-?}"
        set --
        if [ "$ONEUI95_FOLD8" = 1 ]; then
            # DDC sets the physical density before SystemUI and Launcher read it.
            set -- $(sed -nE '/DisplayDeviceInfo\{/ { /port='"$port"'[},]/ s/.*uniqueId="local:[0-9]+", ([0-9]+) x ([0-9]+), .* density ([0-9]+),.*/\1 \2 \3/p; }' \
                "$STAGE/display_modes_host.log" 2>/dev/null | head -n 1)
            case "$*" in '2448 1848 420'|'1248 1972 420') ;; *) set -- ;; esac
            [ "$#" != 3 ] || echo "One UI 9.5: port $port stock panel $1 x $2 at $3 dpi"
        elif [ "$ONEUI95_TAB_S9_FE" = 1 ]; then
            set -- 1440 2304 280
            echo "One UI 9.5: port $port Tab S9 FE stock panel $1 x $2 at $3 dpi"
        fi
        if [ $DDC_PROX = 1 ]; then ddc_xml $DDC_RANGE "$m" "$@"
        else ddc_xml $DDC_RANGE "$m" "$@" | sed '/<proxSensor>/,/<\/proxSensor>/d'
        fi > "$DOV/up/displayconfig/display_port_$port.xml"
    done
    DDC_AUTO=0
    if [ "${ONEOS_GUEST_AUTO_BRIGHTNESS:-1}" = 1 ] && ! grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null &&
        [ ! -e "$ROOTFS/system/framework/miui-services.jar" ] && [ ! -e "$ROOTFS/system/framework/vivo-services.jar" ]; then
        for f in "$DOV/up/displayconfig/"display_port_*.xml; do
            [ -f "$f" ] || continue
            if ddc_auto "$f" > "$f.auto" && grep -q '<first>20000</first>' "$f.auto" && grep -q '</displayConfiguration>' "$f.auto"; then
                mv -f "$f.auto" "$f" && DDC_AUTO=1
            else
                rm -f "$f.auto"
            fi
        done
    fi
    chmod 755 "$DOV/up" "$DOV/up/displayconfig" && chmod 644 "$DOV/up/displayconfig/"*.xml
    $BB chcon -R u:object_r:system_file:s0 "$DOV/up" 2>/dev/null || true
    if $BB mount -t overlay overlay -o "ro,lowerdir=$DOV/up:$PETC" "$PETC"; then
        echo "Display config: product/etc/displayconfig/display_port_ for ports ${DDC_PORTS:-none} (One UI's nits curve$([ "$DDC_LIGHTS" = 1 ] && echo " on the lights HAL's scale"), brightnessMaximum${DDC_MAX:- none}$([ $DDC_PROX = 1 ] && echo ", Samsung's IR proximity")$([ $DDC_AUTO = 1 ] && echo ", One UI-like auto brightness"))"
    # 0.5.73: a kernel without overlayfs (Galaxy S22s on One UI 8: "Operation not supported", as for system_ext
    # above). HyperOS then had no mapping for the panel ("requesting nits when no mapping exists" 900 times,
    # R3139 S22 Ultra, S22 ZwnUi): very low brightness, slider dead. Its displayconfig folder is copied next to
    # ours (ours win) and the copy bound over it.
    elif [ -d "$PETC/displayconfig" ] && [ ! -L "$PETC/displayconfig" ] &&
        cp -a -n "$PETC/displayconfig/." "$DOV/up/displayconfig/" &&
        { $BB chcon -R u:object_r:system_file:s0 "$DOV/up/displayconfig" 2>/dev/null || true; } &&
        $BB mount --bind "$DOV/up/displayconfig" "$PETC/displayconfig"; then
        echo "Display config: no overlayfs; the image's displayconfig copied with display_port_ for ports ${DDC_PORTS:-none} (One UI's nits curve$([ "$DDC_LIGHTS" = 1 ] && echo " on the lights HAL's scale"), brightnessMaximum${DDC_MAX:- none}$([ $DDC_PROX = 1 ] && echo ", Samsung's IR proximity")$([ $DDC_AUTO = 1 ] && echo ", One UI-like auto brightness")) and bound over it"
    # 12-20: an image whose product is itself an overlay ("maximum fs stacking depth exceeded") and has no
    # displayconfig folder (Motorola Hello UI 17): DisplayDeviceConfig reads vendor's next, so ours goes over the
    # guest's view of One UI's /vendor/etc/displayconfig (an rslave bind: nothing reaches One UI). Without it the
    # framework's own curve took auto brightness to 100 % from 370 lux indoors. Only our display_port_ files:
    # Samsung's display_id_ ones would be read before them.
    # 12-21 Hello UI on every One UI 9 phone: the vendor folder's other files (display_layout_configuration.xml on
    # folds and flips, which guest_start.sh hides and rewrites for the guest) are copied next to ours first, so the
    # bind no longer hides them; ours win on a name clash.
    elif [ -d "$ROOTFS/vendor/etc/displayconfig" ] && [ ! -L "$ROOTFS/vendor/etc/displayconfig" ] &&
        ls "$DOV/up/displayconfig/"display_port_*.xml >/dev/null 2>&1 &&
        { DDC_KEPT=""
          for ddc_vf in "$ROOTFS/vendor/etc/displayconfig/"*; do
              ddc_vn=${ddc_vf##*/}
              case "$ddc_vn" in display_id_*) continue ;; esac
              [ -f "$ddc_vf" ] && [ ! -L "$ddc_vf" ] && [ ! -e "$DOV/up/displayconfig/$ddc_vn" ] &&
                  cp -p "$ddc_vf" "$DOV/up/displayconfig/$ddc_vn" && chmod 644 "$DOV/up/displayconfig/$ddc_vn" &&
                  DDC_KEPT="$DDC_KEPT $ddc_vn"
          done
          $BB chcon -R u:object_r:system_file:s0 "$DOV/up/displayconfig" 2>/dev/null; true; } &&
        $BB mount --bind "$DOV/up/displayconfig" "$ROOTFS/vendor/etc/displayconfig"; then
        echo "Display config: product/etc refused an overlay; display_port_ for ports ${DDC_PORTS:-none} (One UI's nits curve$([ "$DDC_AUTO" = 1 ] && echo ", auto brightness by nits")) bound over vendor/etc/displayconfig (vendor's kept:${DDC_KEPT:- none})"
    # When overlayfs on product/etc is refused (kernel 5.4 / no overlayfs) and neither
    # product/etc/displayconfig nor vendor/etc/displayconfig exists (e.g. LineageOS 24 on
    # Galaxy S21 One UI 7), build a read-only disk-backed bind-farm over product/etc that
    # preserves every original entry by bind-mount and adds product/etc/displayconfig.
    elif ls "$DOV/up/displayconfig/"display_port_*.xml >/dev/null 2>&1 &&
        { ddc_bind_farm_petc() {
              local _farm="$STAGE/product_etc_farm" _ddc="$STAGE/product_etc_ddc" _orig="$STAGE/product_etc_orig"
              local _e _n _ok=1
              rm -rf "$_farm" "$_ddc" "$_orig" 2>/dev/null
              mkdir -p "$_farm/displayconfig" "$_ddc" "$_orig" || return 1
              chmod 755 "$_farm" "$_farm/displayconfig" "$_ddc" || return 1
              $BB mount --bind "$PETC" "$_orig" || { rm -rf "$_farm" "$_ddc" "$_orig" 2>/dev/null; return 1; }
              for _e in "$_orig"/*; do
                  [ -e "$_e" ] || [ -L "$_e" ] || continue
                  _n=${_e##*/}
                  [ "$_n" = displayconfig ] && continue
                  if [ -L "$_e" ]; then
                      ln -s "$(readlink "$_e")" "$_farm/$_n" || { _ok=0; break; }
                  elif [ -d "$_e" ]; then
                      mkdir -p "$_farm/$_n" || { _ok=0; break; }
                  elif [ -f "$_e" ]; then
                      : > "$_farm/$_n" || { _ok=0; break; }
                  fi
              done
              if [ "$_ok" = 1 ]; then
                  cp -a "$DOV/up/displayconfig/." "$_ddc/" && chmod 644 "$_ddc/"*.xml || _ok=0
              fi
              if [ "$_ok" = 1 ]; then
                  $BB chcon -R u:object_r:system_file:s0 "$_farm" "$_ddc" 2>/dev/null || true
                  $BB mount --bind "$_farm" "$PETC" || _ok=0
              fi
              if [ "$_ok" = 1 ]; then
                  for _e in "$_orig"/*; do
                      [ -e "$_e" ] || continue
                      [ -L "$_e" ] && continue
                      _n=${_e##*/}
                      [ "$_n" = displayconfig ] && continue
                      if [ -d "$_e" ] || [ -f "$_e" ]; then
                          $BB mount --bind "$_e" "$PETC/$_n" || { _ok=0; break; }
                      fi
                  done
              fi
              if [ "$_ok" = 1 ]; then
                  $BB mount --bind "$_ddc" "$PETC/displayconfig" || _ok=0
              fi
              if [ "$_ok" = 1 ]; then
                  $BB mount -o remount,bind,ro "$PETC/displayconfig" 2>/dev/null || true
                  $BB mount -o remount,bind,ro "$PETC" 2>/dev/null || true
                  $BB umount "$_orig" 2>/dev/null || $BB umount -l "$_orig" 2>/dev/null || true
                  rmdir "$_orig" 2>/dev/null || true
                  $BB umount "$DOV" 2>/dev/null || true
                  return 0
              fi
              for _e in "$_orig"/*; do
                  [ -e "$_e" ] || continue
                  _n=${_e##*/}
                  $BB umount "$PETC/$_n" 2>/dev/null || true
              done
              $BB umount "$PETC/displayconfig" 2>/dev/null || true
              $BB umount "$PETC" 2>/dev/null || true
              $BB umount "$_orig" 2>/dev/null || $BB umount -l "$_orig" 2>/dev/null || true
              rm -rf "$_farm" "$_ddc" "$_orig" 2>/dev/null || true
              return 1
          }
          ddc_bind_farm_petc; }; then
        echo "Display config: product/etc bind-farm with display_port_ for ports ${DDC_PORTS:-none} (One UI's nits curve$([ "$DDC_LIGHTS" = 1 ] && echo " on the lights HAL's scale"), brightnessMaximum${DDC_MAX:- none}$([ $DDC_PROX = 1 ] && echo ", Samsung's IR proximity")$([ $DDC_AUTO = 1 ] && echo ", One UI-like auto brightness"))"
    else
        echo "Display config: read-only overlay on product/etc refused, left out"
    fi
fi
# 0.5.73: HyperOS's torch tile takes Android's torch (CameraManager) only where its device file says
# support_android_flashlight (miui.util.FeatureParser, product/etc/device_features/<ro.product.device>.xml);
# otherwise Xiaomi's own torch path, which a Galaxy doesn't have. A Galaxy has no such file, so a tap on the tile
# did nothing (S22 Ultra tester, test3: only the long-press menu, which asks CameraManager, lit the torch).
# A folder with only this phone's file is bound over the image's (its files are for Xiaomi's devices, never this
# one's name). ONEOS_GUEST_MI_TORCH=0: off.
MDEV=$(getprop ro.product.device 2>/dev/null | tr -cd 'A-Za-z0-9_-')
if [ "${ONEOS_GUEST_MI_TORCH:-1}" = 1 ] && [ -n "$MDEV" ] && [ -e "$ROOTFS/system_ext/framework/miui-framework.jar" ] &&
   [ -d "$PETC/device_features" ] && [ ! -L "$PETC/device_features" ] && [ ! -e "$PETC/device_features/$MDEV.xml" ]; then
    if $BB awk -v m="$PETC/device_features" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
        echo "HyperOS torch: device_features already bound (an earlier prepare), left as it is"
    else
        MDF="$STAGE/mi_device_features"
        mkdir -p "$MDF"
        if ! mount | grep -q " $MDF "; then
            $BB mount -t tmpfs -o size=64k,mode=755 tmpfs "$MDF" && $BB mount --make-private "$MDF" 2>/dev/null
        fi
        printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' '<features>' \
            '    <bool name="support_android_flashlight">true</bool>' '</features>' > "$MDF/$MDEV.xml" &&
            chmod 755 "$MDF" && chmod 644 "$MDF/$MDEV.xml" &&
            { $BB chcon -R u:object_r:system_file:s0 "$MDF" 2>/dev/null || true; } &&
            $BB mount --bind "$MDF" "$PETC/device_features" &&
            echo "HyperOS torch: device_features/$MDEV.xml with support_android_flashlight (the torch tile uses Android's torch)" ||
            echo "HyperOS torch: device_features not bound; the torch tile keeps Xiaomi's path"
    fi
fi
# Replace one media-chip model return with the existing null result.
# Offsets and CRCs are generated by scripts/oneui95-media-chip-patch.py.
oneui95_hide_media_chip() ( # <pinned SystemUI.apk> <temporary APK>
    case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
        fd1e6fb5daa5785d172d05c5c9ce8904e7fa2858661abd4664a0bddaef98b928)
            cp "$1" "$2" &&
            printf '\321\301\026\173' | $BB dd of="$2" bs=1 seek=14664 conv=notrunc 2>/dev/null &&
            printf '\007\333\214\132\320\055\251\267\360\367\000\105\006\206\011\354\272\044\361\321\016\055\232\234' | $BB dd of="$2" bs=1 seek=24938740 conv=notrunc 2>/dev/null &&
            printf '\002' | $BB dd of="$2" bs=1 seek=29559229 conv=notrunc 2>/dev/null &&
            printf '\321\301\026\173' | $BB dd of="$2" bs=1 seek=88814398 conv=notrunc 2>/dev/null || return 1
            expected=dc42d20eb10acc7bfc9e58254659b72f2f87c4c946a69cad4f3881f2ea205360
            ;;
        e553e3a094bcbab84279ca6d17741204ebfe9853bee60e52016c96cecfdc9b33)
            cp "$1" "$2" &&
            printf '\337\063\047\307' | $BB dd of="$2" bs=1 seek=88797198 conv=notrunc 2>/dev/null &&
            printf '\206\214\147\325\252\205\072\070\123\070\256\322\150\161\174\340\137\361\302\337\125\343\372\070' | $BB dd of="$2" bs=1 seek=113723616 conv=notrunc 2>/dev/null &&
            printf '\002' | $BB dd of="$2" bs=1 seek=118344105 conv=notrunc 2>/dev/null &&
            printf '\337\063\047\307' | $BB dd of="$2" bs=1 seek=142476094 conv=notrunc 2>/dev/null || return 1
            expected=4953db136ec59ad16a8cc0b05aefa610af85634ff02297344e3f786d3acac377
            ;;
        *) return 1 ;;
    esac
    [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
)

oneui95_bind_systemui() {
    chmod 644 "$1" &&
        $BB chcon u:object_r:system_file:s0 "$1" &&
        $BB mount --bind "$1" "$2" || return 1
    $BB mount -o remount,bind,ro "$1" "$2" 2>/dev/null || true
}

# Samsung's renderer matches the canvases of the main and sub QMGs to its
# physical displays. The donor has a phone-sized pair and no cover resources.
# Use the running Fold8 firmware's four assets in the guest only.
fold8_boot_media() (
    host_media=/proc/1/root/system/media
    guest_media="$ROOTFS/system/media"
    boot_media="$STAGE/oneui95-boot-media"
    [ -d "$guest_media" ] && [ ! -L "$guest_media" ] && [ ! -L "$ROOTFS/system" ] &&
        [ ! -L "$boot_media" ] || return 1
    for name in bootsamsung.qmg bootsamsungloop.qmg sub_bootsamsung.qmg sub_bootsamsungloop.qmg; do
        asset="$host_media/$name"
        [ -f "$asset" ] && [ ! -L "$asset" ] && [ -r "$asset" ] || return 1
        set -- $(od -An -tu2 -j6 -N4 "$asset")
        case "$name:$*" in
            bootsamsung*.qmg:2448\ 1848|sub_bootsamsung*.qmg:1248\ 1972) ;;
            *) return 1 ;;
        esac
    done
    mkdir -p "$boot_media" &&
        $BB mount -t tmpfs -o size=2m,mode=755 tmpfs "$boot_media" &&
        $BB mount --make-private "$boot_media" &&
        cp "$host_media/bootsamsung.qmg" "$host_media/bootsamsungloop.qmg" \
            "$host_media/sub_bootsamsung.qmg" "$host_media/sub_bootsamsungloop.qmg" "$boot_media/" &&
        chmod 644 "$boot_media/"*.qmg &&
        $BB chcon -R u:object_r:system_file:s0 "$boot_media" &&
        $BB mount -t overlay overlay -o "ro,lowerdir=$boot_media:$guest_media" "$guest_media"
)
if [ "$ONEUI95_FOLD8" = 1 ]; then
    if fold8_boot_media; then
        echo "One UI 9.5: mounted native Fold8 inner and cover boot animations"
    else
        echo "!!! One UI 9.5: Fold8 boot animation assets unavailable, using donor resources"
    fi
fi

# Fold8 framework resources are applied by an immutable RRO before zygote.
# The S26 Ultra product overlay remains available for all unrelated resources.
if [ "$ONEUI95_FOLD8" = 1 ]; then
    product_overlay="$GUEST_PRODUCT/overlay"
    fold8_rro="$STAGE/Fold8OneUI95Framework.apk"
    # The F8U (SM-F976, 0.5.57): the same resources with its own panels' values (its One UI 9.0 product RRO:
    # inner camera at 192.7 dp r 13.7, cover cutout 23.3 x 36 dp, status bar 113 px; the Fold8's are 243 dp, 26.7 x
    # 39.6 dp, 110 px). Same device states (0 CLOSED, 1 TENT, 2 HALF_OPENED, 3 OPENED).
    [ "${ONEOS_PROFILE:-}" = f8u ] && [ -s "$STAGE/F8UOneUI95Framework.apk" ] && fold8_rro="$STAGE/F8UOneUI95Framework.apk"
    fold8_overlay="$STAGE/oneui95-product-overlay"
    if [ -s "$fold8_rro" ] && [ -d "$product_overlay" ] && [ ! -L "$product_overlay" ] &&
       [ ! -e "$product_overlay/config/config.xml" ]; then
        # A casefold-capable /data filesystem cannot be an overlayfs lower.
        # Keep this small resource APK on a private tmpfs, like the panel DDC.
        if mkdir -p "$fold8_overlay" &&
           $BB mount -t tmpfs -o size=128k,mode=755 tmpfs "$fold8_overlay" &&
           $BB mount --make-private "$fold8_overlay" &&
           cp "$fold8_rro" "$fold8_overlay/${fold8_rro##*/}" &&
           # The status bar chips (Dynamic Island player) at inner-screen sizes (sw600dp; owner 12-02, F8U: the pill
           # stayed phone-sized on the unfolded screen). Optional: a set without it mounts the framework RRO alone.
           { [ ! -s "$STAGE/FoldOneUI95SystemUIChips.apk" ] || cp "$STAGE/FoldOneUI95SystemUIChips.apk" "$fold8_overlay/"; } &&
           chmod 755 "$fold8_overlay" && chmod 644 "$fold8_overlay"/*.apk &&
           $BB chcon -R u:object_r:system_file:s0 "$fold8_overlay" &&
           $BB mount -t overlay overlay -o "ro,lowerdir=$fold8_overlay:$product_overlay" "$product_overlay"; then
            echo "One UI 9.5: mounted stock ${fold8_rro##*/} cutout, status-bar and posture resources"
        else
            echo "!!! One UI 9.5: Fold8 framework RRO could not be mounted"
        fi
    fi
fi
# Tab S9 FE (SM-X510) One UI 9.5 LCD brightness floor: applied via an immutable product RRO
# before zygote (matching Fold8's product/overlay pattern), overriding only the 5 scalar limits
# (min=8 / 0.03137255, dim=8, extendedMax=300) while leaving S26 Ultra's nits/privacy arrays intact.
if [ "$ONEUI95_TAB_S9_FE" = 1 ] && [ "${ONEOS_GUEST_TAB_S9_FE_BRIGHTNESS:-1}" = 1 ]; then
    product_overlay="$GUEST_PRODUCT/overlay"
    t9_rro="$STAGE/OneOSTabS9FeBrightness.apk"
    t9_overlay="$STAGE/oneui95-tabs9fe-product-overlay"
    if [ -s "$t9_rro" ] && [ ! -L "$t9_rro" ] && [ -d "$product_overlay" ] && [ ! -L "$product_overlay" ] &&
       [ ! -e "$product_overlay/config/config.xml" ]; then
        if mkdir -p "$t9_overlay" &&
           $BB mount -t tmpfs -o size=64k,mode=755 tmpfs "$t9_overlay" &&
           $BB mount --make-private "$t9_overlay" &&
           cp "$t9_rro" "$t9_overlay/OneOSTabS9FeBrightness.apk" &&
           chmod 755 "$t9_overlay" && chmod 644 "$t9_overlay/OneOSTabS9FeBrightness.apk" &&
           $BB chcon -R u:object_r:system_file:s0 "$t9_overlay" &&
           $BB mount -t overlay overlay -o "ro,lowerdir=$t9_overlay:$product_overlay" "$product_overlay"; then
            echo "One UI 9.5: mounted Tab S9 FE LCD brightness RRO in product/overlay (OneOSTabS9FeBrightness.apk)"
        else
            echo "!!! One UI 9.5: Tab S9 FE LCD brightness RRO could not be mounted"
        fi
    fi
fi
if [ "$ONEUI95_FOLD8" = 1 ]; then
    fold8_settings="$STAGE/Fold8OneUI95Settings.apk"
    donor_settings="$ROOTFS/system/priv-app/SecSettings/SecSettings.apk"
    if [ -s "$fold8_settings" ] && [ -f "$donor_settings" ] && [ ! -L "$donor_settings" ] &&
       { h=$($BB sha256sum "$donor_settings" | cut -d' ' -f1); [ "$h" = "9dac1d996527cd60f897425ced141235554224d23b5e961df09f76536b010e95" ]; }; then
        if chmod 644 "$fold8_settings" &&
           $BB chcon u:object_r:system_file:s0 "$fold8_settings" &&
           $BB mount --bind "$fold8_settings" "$donor_settings"; then
            $BB mount -o remount,bind,ro "$fold8_settings" "$donor_settings" 2>/dev/null || true
            echo "One UI 9.5: mounted Settings with the Fold8 Continue apps on cover screen page"
        else
            echo "!!! One UI 9.5: Fold8 Settings could not be mounted"
        fi
    fi
    fold8_home="$STAGE/Fold8OneUI95Home.apk"
    donor_home="$ROOTFS/system/priv-app/TouchWizHome_2017/TouchWizHome_2017.apk"
    if [ -s "$fold8_home" ] && [ -f "$donor_home" ] && [ ! -L "$donor_home" ] &&
       { h=$($BB sha256sum "$donor_home" | cut -d' ' -f1); [ "$h" = "55d5c1b9ac02f3f20fb54cf01763bf57f06ed059f433213dc8b34e42fa070faf" ]; }; then
        if chmod 644 "$fold8_home" &&
           $BB chcon u:object_r:system_file:s0 "$fold8_home" &&
           $BB mount --bind "$fold8_home" "$donor_home"; then
            $BB mount -o remount,bind,ro "$fold8_home" "$donor_home" 2>/dev/null || true
            echo "One UI 9.5: mounted One UI Home with Fold8 cover taskbar teardown"
        else
            echo "!!! One UI 9.5: Fold8 One UI Home could not be mounted"
        fi
    fi
fi

# Use the Fold8 replacement where available, and otherwise patch the donor.
if [ "$ONEUI95_IMAGE" = 1 ]; then
    oneui_systemui="$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk"
    systemui_source="$oneui_systemui"
    if [ -f "$oneui_systemui" ] && [ ! -L "$oneui_systemui" ]; then
        fold8_systemui="$STAGE/Fold8OneUI95SystemUI.apk"
        if [ "$ONEUI95_FOLD8" = 1 ] && [ -s "$fold8_systemui" ] &&
           case "$($BB sha256sum "$oneui_systemui" | cut -d' ' -f1)" in
               # beta 3 (S948BXXU7ZZLC) only: set r13 has Josh's changes ported onto beta 3's own SystemUI, Settings and Home
               # (r6-r12 had them on beta 2's; his beta 1 builds died over beta 2 on its resource ids, F8U 12-02:
               # Resources$NotFoundException 0x10505f5).
               9c2d16d77a71844f34090643ec8c8e71d721dab6405bcf9fa50399ce3be7099f) true ;;
               *) false ;; esac; then
            systemui_source="$fold8_systemui"
        fi
        media_bound=0
        if [ "${ONEOS_ONEUI95_MEDIA_CHIP:-1}" = 0 ]; then
            media_apk=$($BB mktemp "$STAGE/.oneui95-media.XXXXXX")
            if [ -n "$media_apk" ] && oneui95_hide_media_chip "$systemui_source" "$media_apk" &&
               oneui95_bind_systemui "$media_apk" "$oneui_systemui"; then
                media_bound=1
                echo "One UI 9.5: Dynamic Island player off"
            else
                echo "!!! One UI 9.5: could not turn off the Dynamic Island player"
            fi
            [ -z "$media_apk" ] || rm -f "$media_apk"
        fi
        if [ "$systemui_source" != "$oneui_systemui" ]; then
            if [ "$media_bound" = 1 ] || oneui95_bind_systemui "$systemui_source" "$oneui_systemui"; then
                echo "One UI 9.5: restored stock Fold8 landscape navigation and Quick Settings modes"
            else
                echo "!!! One UI 9.5: Fold8 SystemUI could not be mounted"
            fi
        fi
    fi
fi
# The guest's /mnt is a tmpfs of its own (0.4.63), with One UI's folders bound in
# one by one, except the storage views guest_start.sh drops and rebuilds anyway
# (user, pass_through, installer, androidwritable, runtime). Until 0.4.62 it was
# a recursive bind of One UI's /mnt, so the guest's vold and zygote made and
# chmod'ed /mnt/user/0 in One UI's own /mnt (the guest's vold tears down the
# mounts under /mnt/ at its start, our tmpfs on /mnt/user/0 included). On the
# Galaxy A54 that file system was read-only for both systems: every session died
# at the first fork (fs_prepare_dir failed on /mnt/user/0: Read-only file system;
# 0.4.60/0.4.61 fe657556, 89641598, 7f813b0e, 84669c97, ColorOS and Infinity-X)
# and One UI's vold could not remake /mnt/user/0/self after the return.
# ONEOS_GUEST_OWN_MNT=0 keeps the recursive bind.
if mount | grep -q "$ROOTFS/mnt "; then
    :
elif [ "${ONEOS_GUEST_OWN_MNT:-1}" = 1 ] &&
     $BB mount -t tmpfs -o mode=0755,uid=0,gid=1000 tmpfs "$ROOTFS/mnt" && $BB mount --make-private "$ROOTFS/mnt"; then
    $BB chcon u:object_r:tmpfs:s0 "$ROOTFS/mnt" 2>/dev/null || true
    MNT_BOUND=""
    for d in /mnt/* /mnt/.[!.]*; do
        [ -e "$d" ] || [ -L "$d" ] || continue
        name=${d#/mnt/}
        case "$name" in
            user|pass_through|installer|androidwritable|runtime) mkdir -p "$ROOTFS/mnt/$name"; continue ;;
        esac
        if [ -L "$d" ]; then
            ln -s "$(readlink "$d")" "$ROOTFS/mnt/$name" 2>/dev/null
        elif [ -d "$d" ]; then
            # rslave at once: an umount on the way back must never reach One UI's mounts.
            mkdir -p "$ROOTFS/mnt/$name" && $BB mount --rbind "$d" "$ROOTFS/mnt/$name" &&
                $BB mount --make-rslave "$ROOTFS/mnt/$name" 2>/dev/null && MNT_BOUND="$MNT_BOUND $name"
        fi
    done
    # init.rc's folders for those views, made the way init makes them (0.4.65): the
    # guest's vold makes its mount points inside them (/mnt/runtime/default/emulated
    # and the rest) and does not make the parents. With the bind, One UI's init-made
    # folders stayed after guest_start.sh dropped the mounts; in the new tmpfs
    # /mnt/runtime was empty, vold failed "emulated;0 failed to create mount points"
    # and the guest had no internal storage (0.4.63 S25+ HyperOS a4000feeb958acf5,
    # "full storage", /storage/emulated/0 missing). Mode, owner and SELinux label are
    # One UI's for the same folder (Fold8 Ultra: runtime 700 root storage_file, user,
    # installer, androidwritable 750 root:media_rw mnt_user_file, pass_through 700
    # root mnt_pass_through_file); init.rc's mode and root when One UI has none.
    MNT_MADE=0
    for spec in runtime:700 runtime/default:755 runtime/default/self:755 runtime/read:755 runtime/read/self:755 \
                runtime/write:755 runtime/write/self:755 runtime/full:755 runtime/full/self:755 \
                pass_through:700 user:750 installer:750 androidwritable:750; do
        p=${spec%:*}
        mode=${spec#*:} own=0:0
        if [ -d "/mnt/$p" ]; then
            m=$(stat -c %a "/mnt/$p" 2>/dev/null) && [ -n "$m" ] && mode=$m
            o=$(stat -c %u:%g "/mnt/$p" 2>/dev/null) && [ -n "$o" ] && own=$o
        fi
        mkdir -p "$ROOTFS/mnt/$p" && chmod "$mode" "$ROOTFS/mnt/$p" && chown "$own" "$ROOTFS/mnt/$p" || continue
        ctx=$(ls -dZ "/mnt/$p" 2>/dev/null | awk '{print $1}')
        case "$ctx" in u:object_r:*) $BB chcon "$ctx" "$ROOTFS/mnt/$p" 2>/dev/null ;; esac
        MNT_MADE=$((MNT_MADE + 1))
    done
    echo "Guest /mnt: its own tmpfs; One UI's$MNT_BOUND bound in (storage views rebuilt by the guest; $MNT_MADE of init's 13 storage folders made)"
elif $BB mount --rbind /mnt "$ROOTFS/mnt"; then
    # rslave at once: /mnt is a recursive bind of the host's shared storage
    # (/mnt/vendor/efs, /mnt/user/0/emulated); an early-exit umount on the way
    # back must never propagate to those host mounts.
    $BB mount --make-rslave "$ROOTFS/mnt" 2>/dev/null || true
    echo "Guest /mnt: One UI's, a recursive bind (ONEOS_GUEST_OWN_MNT=${ONEOS_GUEST_OWN_MNT:-1})"
fi
guarded_services="$STAGE/services_patched.jar"
fold8_services="$STAGE/Fold8OneUI95Services.jar"
# Josh's Fold8 jar is the set's services_patched.jar plus the Fold8 paths (the
# S26 Ultra build's fold wallpaper routing is R8-stripped to `throw null`).
# 0.5.42-0.5.44 checked only r1's hash: set r2 changed services_patched.jar (screen
# lock) and the Fold8 got the plain jar, system_server NPE in
# setWallpaperPhysicalDisplayId at the first wallpaper (F971U 486f3ee7).
case "$($BB sha256sum "$guarded_services" 2>/dev/null | cut -d' ' -f1)" in
    # 0.5.57: set oneui95-f8 r4 (beta 2): its Fold8 jar is set oneui95 r13's services_patched.jar plus Josh's Fold8 paths.
    # 0.5.78: set oneui95-f8 r13 (beta 3): set oneui95 r15's services_patched.jar plus the same paths, merged onto it.
    # 0.5.80: set oneui95-f8 r14: r13's jars + the vibrator's DEFAULT_AMPLITUDE resolved (patches/guest_vibrator_default_amplitude.py) in both.
    # 0.5.79 test 14: set oneui95-f8 r16: + root audioserver real-time priority (patches/guest_sched_policy_root.py) in both.
    # 0.5.79 test 13: set oneui95-f8 r15: r14's jars + the guest's own fingerprints on HIDL sensors (patches/guest_fp_own_hidl.py) in both.
    ce59d491204e82af0e8d40fc1da07867ace9fbe116ecef2b296c261983eb80f2|90ab78f0a3fbb175c4607883f7359ed7ab305257e816ae27dabf3af527a88d6a|5aa6f0b1ba34db2cffb8f2b6df824ac97d46ec07496eb06c0fd564b89ad94e7a|9379e9bfd905217d021cb270ef8b3d93ee5752875dc127907326746c761568d8|8c5f705c3a3ecf5f43a5b6f96ead05f1f5f26e46bbf0e94c47d7b001ce2a4489|56d6822bcab813681cf8138f3a8782e46c66dab844322c4e0ac6263f77ab60bb|ec9a6ff89d835b16ba46b164a82f9e4a23775fef2aee07e528f69dafb15296bd)
        [ "$ONEUI95_FOLD8" = 1 ] && [ -s "$fold8_services" ] && guarded_services="$fold8_services" ;;
    *) [ "$ONEUI95_FOLD8" = 1 ] && echo "!!! Fold8 services.jar: services_patched.jar is not one the Fold8 jar was built on; the plain one" ;;
esac
# ColorOS services.jar runtime binary patches (scripts/coloros-services-fod-wake-patch.py):
# 1) Optical-UDFPS dark-screen first-touch unlock & scan reliability (classes2.dex OneOSFpTouch):
#    wake the STATE_OFF panel via oplusTouch(true) and wait up to 360 ms for backlight > 0 before
#    writing local_hbm=2 and calling onPointerDown(), drop duplicate oplusTouch(true) in pointer(),
#    actively poll scanning() up to 200 ms for stationary fingers, and clean up via release() without
#    sticking mIgnored if pointer(true) transiently returns false.
# 2) AOSP cgroup v2 background freezer enablement on non-HANS kernels (classes.dex CachedAppOptimizer):
#    ColorOS's CachedAppOptimizerExtImpl.checkFreezeProc() unconditionally aborts AOSP app freezing
#    because ColorOS expects OPPO's HANS kernel module (/dev/hans, absent on Samsung kernels) to
#    freeze apps instead, leaving Apps frozen = 0 forever. NOPing the two checkFreezeProc() guard
#    blocks restores standard AOSP CachedAppOptimizer cgroup v2 freezing when HANS is absent.
coloros_services_fod_wake_expected() {
    case "$1:${2:-1:0}" in
        091bb1664c3057e0b60ae656a2160e74528f1443c1e288fa19b23cdbeba1e5d9:1:0)
            echo 6fee4640e0721af72761b94d28bbd308d87e4143b5b644dcba382ffd38ef5d3a ;;
        091bb1664c3057e0b60ae656a2160e74528f1443c1e288fa19b23cdbeba1e5d9:0:1)
            echo ac39e3758a8d2c3fd43b0db096cd6448e2ef03ce0a8fed6164a8361ea5448877 ;;
        091bb1664c3057e0b60ae656a2160e74528f1443c1e288fa19b23cdbeba1e5d9:1:1)
            echo 8b8f1462337da7e92ec84d2e7767fb2dbc696c5dd31e7feabc1297624daac3df ;;
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae:1:0)
            echo 26132857dfab871519d490fdc96216b2255756c93be7b929d290609eda192cd0 ;;
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae:0:1)
            echo 9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305 ;;
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae:1:1)
            echo edd8ec3ecfcebafd586fb8a622c4367207f2f54535e7ce7176df958ab18b1005 ;;
        *) return 1 ;;
    esac
}
coloros_services_fod_wake_patch() ( # <pinned services_patched.jar> <temporary JAR> [skip_verify]
    case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
        091bb1664c3057e0b60ae656a2160e74528f1443c1e288fa19b23cdbeba1e5d9)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\147\346\110\300' | $BB dd of="$2" bs=1 seek=12172935 conv=notrunc 2>/dev/null &&
            printf '\017\333\176\224\210\237\357\030\067\272\327\076\361\173\050\134\030\202\356\242\104\264\302\326' | $BB dd of="$2" bs=1 seek=12172971 conv=notrunc 2>/dev/null &&
            printf '\070\013\012\000\125\240\135\005\070\000\003\000\016\000\023\013\030\000\050\004\016\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17926767 conv=notrunc 2>/dev/null &&
            printf '\075\002\004\000\016\000\000\000\330\013\013\377\075\013\003\000\050\002\016\000\026\000\017\000\161\040\233\347\020\000\022\002\050\337\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17926961 conv=notrunc 2>/dev/null &&
            printf '\071\003\062\000\122\003\152\005\063\023\007\000\131\001\137\005\131\002\152\005\016\000\131\001\152\005\023\006\012\000\026\004\024\000\161\040\355\027\124\000\160\020\001\045\000\000\012\003\071\003\032\000\330\006\006\377\074\006\363\377\131\001\137\005\131\002\152\005\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17927499 conv=notrunc 2>/dev/null &&
            printf '\160\020\376\044\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17927671 conv=notrunc 2>/dev/null &&
            printf '\160\040\373\044\103\000\160\040\365\044\103\000\032\000\230\044\161\020\003\045\000\000\000\000' | $BB dd of="$2" bs=1 seek=17927743 conv=notrunc 2>/dev/null &&
            printf '\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17929031 conv=notrunc 2>/dev/null &&
            printf '\147\346\110\300' | $BB dd of="$2" bs=1 seek=44779124 conv=notrunc 2>/dev/null || return 1
            expected=6fee4640e0721af72761b94d28bbd308d87e4143b5b644dcba382ffd38ef5d3a
            ;;
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\237\331\372\261' | $BB dd of="$2" bs=1 seek=4438 conv=notrunc 2>/dev/null &&
            printf '\134\057\007\215\076\275\047\255\330\363\005\343\027\146\223\114\230\265\166\362\123\071\165\056' | $BB dd of="$2" bs=1 seek=4501 conv=notrunc 2>/dev/null &&
            printf '\026\004\210\023\161\040\221\107\124\000\000\000\000\000\156\020\110\340\006\000\014\003\022\004\162\060\064\341\143\004\016\000' | $BB dd of="$2" bs=1 seek=11446701 conv=notrunc 2>/dev/null &&
            printf '\123\334\320\077' | $BB dd of="$2" bs=1 seek=12173375 conv=notrunc 2>/dev/null &&
            printf '\041\115\344\304\122\063\306\365\304\356\136\346\355\001\021\072\317\202\264\152\362\036\106\116' | $BB dd of="$2" bs=1 seek=12173437 conv=notrunc 2>/dev/null &&
            printf '\016\000\000\000' | $BB dd of="$2" bs=1 seek=17928125 conv=notrunc 2>/dev/null &&
            printf '\070\013\041\000\075\002\004\000\016\000\000\000\125\240\132\005\071\000\374\377\022\020\063\013\007\000\160\040\375\044\272\000\023\013\032\000\330\013\013\377\066\013\003\000\050\356\026\000\017\000\161\040\256\347\020\000\022\002\050\322\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17928457 conv=notrunc 2>/dev/null &&
            printf '\160\020\377\044\011\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17929019 conv=notrunc 2>/dev/null &&
            printf '\160\040\367\044\103\000\032\000\232\044\161\020\004\045\000\000\161\000\000\045\000\000\000\000' | $BB dd of="$2" bs=1 seek=17929061 conv=notrunc 2>/dev/null &&
            printf '\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17932881 conv=notrunc 2>/dev/null &&
            printf '\032\001\204\044\161\020\017\045\001\000\014\002\032\000\232\044\156\040\135\347\040\000\012\000\071\000\051\000\026\002\030\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=17933287 conv=notrunc 2>/dev/null &&
            printf '\032\001\211\044\161\040\022\045\020\000' | $BB dd of="$2" bs=1 seek=17934193 conv=notrunc 2>/dev/null &&
            printf '\237\331\372\261' | $BB dd of="$2" bs=1 seek=44782871 conv=notrunc 2>/dev/null &&
            printf '\123\334\320\077' | $BB dd of="$2" bs=1 seek=44782952 conv=notrunc 2>/dev/null || return 1
            expected=26132857dfab871519d490fdc96216b2255756c93be7b929d290609eda192cd0
            ;;
        *) return 1 ;;
    esac
    [ "${3:-0}" = 1 ] || [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
)
coloros_services_freezer_patch() ( # <source services_patched.jar> <temporary JAR>
    case "$1" in
        091bb1664c3057e0b60ae656a2160e74528f1443c1e288fa19b23cdbeba1e5d9)
            printf '\333\120\117\310' | $BB dd of="$2" bs=1 seek=4406 conv=notrunc 2>/dev/null &&
            printf '\103\232\170\275\075\104\127\077\215\041\135\327\037\031\331\125\243\333\127\350\150\061\072\334' | $BB dd of="$2" bs=1 seek=4441 conv=notrunc 2>/dev/null &&
            printf '\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=9644227 conv=notrunc 2>/dev/null &&
            printf '\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=9644451 conv=notrunc 2>/dev/null &&
            printf '\333\120\117\310' | $BB dd of="$2" bs=1 seek=44779067 conv=notrunc 2>/dev/null || return 1
            ;;
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae)
            printf '\204\270\100\314' | $BB dd of="$2" bs=1 seek=4438 conv=notrunc 2>/dev/null &&
            printf '\337\042\020\023\047\315\105\154\330\247\011\053\357\274\274\217\265\327\340\327\231\303\167\121' | $BB dd of="$2" bs=1 seek=4501 conv=notrunc 2>/dev/null &&
            printf '\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=9644443 conv=notrunc 2>/dev/null &&
            printf '\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=9644667 conv=notrunc 2>/dev/null &&
            printf '\026\004\210\023\161\040\221\107\124\000\000\000\000\000\156\020\110\340\006\000\014\003\022\004\162\060\064\341\143\004\016\000' | $BB dd of="$2" bs=1 seek=11446701 conv=notrunc 2>/dev/null &&
            printf '\204\270\100\314' | $BB dd of="$2" bs=1 seek=44782871 conv=notrunc 2>/dev/null || return 1
            ;;
        *) return 1 ;;
    esac
)
# 3) Face ID enrollment hint filtering (scripts/coloros-face-enroll-runtime-patch.py):
#    guards AidlResponseHandler.lambda$onEnrollmentFrame$3 against Samsung AIDL Face HAL
#    vendor hints (acquiredInfo=22, vendorCode>=1000) across all four r21 FOD/freezer states.
coloros_face_enroll_expected() {
    case "$1" in
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae)
            echo cac7331e6933fce7335d85fad156987739623ce197c1a69102718bf461572722 ;;
        26132857dfab871519d490fdc96216b2255756c93be7b929d290609eda192cd0)
            echo 14c71e9afffa33c7bcfc05078fe21fff049769951921592fed129ad0e5bd88cb ;;
        9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305)
            echo 5f36fb7d1beb512b5e5c1e63b68be059f5c26cc7e6e3cf228f110df61374003d ;;
        edd8ec3ecfcebafd586fb8a622c4367207f2f54535e7ce7176df958ab18b1005)
            echo 3902c9e97ac8fa1ede2821095a44b9f3d7774d75aec741952b5d2f362d395f87 ;;
        *) return 1 ;;
    esac
}
coloros_face_enroll_patch() ( # <source services jar> <temporary JAR>
    case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
        f025a06d1c99809129ea56643825e3a002d159e7cc149843563b03908ee594ae)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\150\274\276\115' | $BB dd of="$2" bs=1 seek=4438 conv=notrunc 2>/dev/null &&
            printf '\243\043\071\016\254\124\170\226\102\064\051\367\101\171\156\211\076\246\057\151\115\315\274\153' | $BB dd of="$2" bs=1 seek=4501 conv=notrunc 2>/dev/null &&
            printf '\071\004\020\000\161\000\146\365\000\000\012\004\070\004\036\000\023\004\026\000\063\102\032\000\023\004\350\003\064\103\026\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=11420037 conv=notrunc 2>/dev/null &&
            printf '\150\274\276\115' | $BB dd of="$2" bs=1 seek=44782871 conv=notrunc 2>/dev/null || return 1
            expected=cac7331e6933fce7335d85fad156987739623ce197c1a69102718bf461572722
            ;;
        26132857dfab871519d490fdc96216b2255756c93be7b929d290609eda192cd0)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\215\224\030\205' | $BB dd of="$2" bs=1 seek=4438 conv=notrunc 2>/dev/null &&
            printf '\364\044\357\310\220\373\115\067\062\346\370\042\351\214\252\373\011\156\327\102\175\340\004\307' | $BB dd of="$2" bs=1 seek=4501 conv=notrunc 2>/dev/null &&
            printf '\071\004\020\000\161\000\146\365\000\000\012\004\070\004\036\000\023\004\026\000\063\102\032\000\023\004\350\003\064\103\026\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=11420037 conv=notrunc 2>/dev/null &&
            printf '\215\224\030\205' | $BB dd of="$2" bs=1 seek=44782871 conv=notrunc 2>/dev/null || return 1
            expected=14c71e9afffa33c7bcfc05078fe21fff049769951921592fed129ad0e5bd88cb
            ;;
        9a9773d50dff21135d1654b8045ef0d27d29e18e2740a2568e8e37353db52305)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\102\033\237\216' | $BB dd of="$2" bs=1 seek=4438 conv=notrunc 2>/dev/null &&
            printf '\026\025\274\321\076\320\375\217\200\241\265\107\064\355\010\316\131\265\261\010\156\167\045\046' | $BB dd of="$2" bs=1 seek=4501 conv=notrunc 2>/dev/null &&
            printf '\071\004\020\000\161\000\146\365\000\000\012\004\070\004\036\000\023\004\026\000\063\102\032\000\023\004\350\003\064\103\026\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=11420037 conv=notrunc 2>/dev/null &&
            printf '\102\033\237\216' | $BB dd of="$2" bs=1 seek=44782871 conv=notrunc 2>/dev/null || return 1
            expected=5f36fb7d1beb512b5e5c1e63b68be059f5c26cc7e6e3cf228f110df61374003d
            ;;
        edd8ec3ecfcebafd586fb8a622c4367207f2f54535e7ce7176df958ab18b1005)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\102\033\237\216' | $BB dd of="$2" bs=1 seek=4438 conv=notrunc 2>/dev/null &&
            printf '\026\025\274\321\076\320\375\217\200\241\265\107\064\355\010\316\131\265\261\010\156\167\045\046' | $BB dd of="$2" bs=1 seek=4501 conv=notrunc 2>/dev/null &&
            printf '\071\004\020\000\161\000\146\365\000\000\012\004\070\004\036\000\023\004\026\000\063\102\032\000\023\004\350\003\064\103\026\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=11420037 conv=notrunc 2>/dev/null &&
            printf '\102\033\237\216' | $BB dd of="$2" bs=1 seek=44782871 conv=notrunc 2>/dev/null || return 1
            expected=3902c9e97ac8fa1ede2821095a44b9f3d7774d75aec741952b5d2f362d395f87
            ;;
        *) return 1 ;;
    esac
    [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
)
SRV_DO_FOD=0
[ "${ONEOS_GUEST_FOD_WAKE:-1}" = 1 ] && [ -f /sys/class/lcd/panel/local_hbm ] && SRV_DO_FOD=1
SRV_DO_FRZ=0
[ "${ONEOS_GUEST_AOSP_FREEZER:-1}" = 1 ] && [ "$(getprop sys.hans.enable)" != true ] && [ ! -e /dev/hans ] && SRV_DO_FRZ=1
SRV_DO_FACE=0
[ "${ONEOS_GUEST_FACE_ENROLL_FIX:-1}" = 1 ] && SRV_DO_FACE=1
if { [ "$SRV_DO_FOD" = 1 ] || [ "$SRV_DO_FRZ" = 1 ] || [ "$SRV_DO_FACE" = 1 ]; } && [ -f "$guarded_services" ] && [ ! -L "$guarded_services" ]; then
    SRV_SRC_SHA=$($BB sha256sum "$guarded_services" 2>/dev/null | cut -d' ' -f1)
    SRV_EXP_SHA=""
    if [ "$SRV_DO_FOD" = 1 ] || [ "$SRV_DO_FRZ" = 1 ]; then
        SRV_EXP_SHA=$(coloros_services_fod_wake_expected "$SRV_SRC_SHA" "$SRV_DO_FOD:$SRV_DO_FRZ" 2>/dev/null || true)
    fi
    if [ -z "$SRV_EXP_SHA" ] && [ "$SRV_DO_FOD" = 1 ] && [ "$SRV_DO_FRZ" = 1 ]; then
        # Upstream r21+ services_patched.jar already carries OneOSFpTouch/OneOSSehTouch 12-02;
        # apply the AOSP cgroup v2 freezer bypass alone.
        SRV_EXP_SHA=$(coloros_services_fod_wake_expected "$SRV_SRC_SHA" "0:1" 2>/dev/null || true)
        [ -n "$SRV_EXP_SHA" ] && SRV_DO_FOD=0
    fi
    SRV_DO_FACE_STEP=0
    if [ "$SRV_DO_FACE" = 1 ]; then
        SRV_FACE_EXP=$(coloros_face_enroll_expected "${SRV_EXP_SHA:-$SRV_SRC_SHA}" 2>/dev/null || true)
        if [ -n "$SRV_FACE_EXP" ]; then
            SRV_EXP_SHA="$SRV_FACE_EXP"
            SRV_DO_FACE_STEP=1
        fi
    fi
    if [ -n "$SRV_EXP_SHA" ]; then
        SRV_OUT="$STAGE/oneos_services_patched.jar"
        SRV_FRESH=0
        if [ ! -f "$SRV_OUT" ] || [ -L "$SRV_OUT" ] ||
           [ "$($BB sha256sum "$SRV_OUT" 2>/dev/null | cut -d' ' -f1)" != "$SRV_EXP_SHA" ]; then
            rm -f "$SRV_OUT"
            SRV_TMP=$($BB mktemp "$STAGE/.oneos-srv-fod.XXXXXX")
            SRV_OK=0
            if [ -n "$SRV_TMP" ]; then
                SRV_OK=1
                if [ "$SRV_DO_FOD" = 1 ]; then
                    coloros_services_fod_wake_patch "$guarded_services" "$SRV_TMP" "$SRV_DO_FRZ" || SRV_OK=0
                else
                    cp "$guarded_services" "$SRV_TMP" || SRV_OK=0
                fi
                if [ "$SRV_OK" = 1 ] && [ "$SRV_DO_FRZ" = 1 ]; then
                    coloros_services_freezer_patch "$SRV_SRC_SHA" "$SRV_TMP" || SRV_OK=0
                fi
                if [ "$SRV_OK" = 1 ] && [ "$SRV_DO_FACE_STEP" = 1 ]; then
                    coloros_face_enroll_patch "$SRV_TMP" "$SRV_TMP" || SRV_OK=0
                fi
                if [ "$SRV_OK" = 1 ] && [ "$($BB sha256sum "$SRV_TMP" 2>/dev/null | cut -d' ' -f1)" != "$SRV_EXP_SHA" ]; then
                    SRV_OK=0
                fi
            fi
            if [ "$SRV_OK" = 1 ]; then
                mv -f "$SRV_TMP" "$SRV_OUT" && SRV_FRESH=1
            else
                [ -z "$SRV_TMP" ] || rm -f "$SRV_TMP"
                echo "WARNING: ColorOS services.jar runtime patch failed; keeping guarded build"
            fi
        fi
        if [ -f "$SRV_OUT" ] && [ ! -L "$SRV_OUT" ]; then
            chmod 644 "$SRV_OUT"
            $BB chcon u:object_r:system_file:s0 "$SRV_OUT" 2>/dev/null || true
            if [ "$SRV_FRESH" = 1 ]; then
                rm -f "$STAGE"/data/dalvik-cache/*/*services* \
                      "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*services* 2>/dev/null || true
            fi
            guarded_services="$SRV_OUT"
            SRV_DESC=""
            [ "$SRV_DO_FOD" = 1 ] && SRV_DESC="OneOSFpTouch dark-screen panel wake wait"
            [ "$SRV_DO_FRZ" = 1 ] && SRV_DESC="${SRV_DESC:+$SRV_DESC + }CachedAppOptimizer AOSP freezer bypass (no HANS)"
            [ "$SRV_DO_FACE_STEP" = 1 ] && SRV_DESC="${SRV_DESC:+$SRV_DESC + }Face ID enrollment hint filter"
            echo "ColorOS services.jar: $SRV_DESC patch bound"
        fi
    fi
fi
if [ -f "$guarded_services" ]; then
    $BB umount -l "$ROOTFS/system/framework/services.jar" 2>/dev/null || true
    $BB mount --bind "$guarded_services" "$ROOTFS/system/framework/services.jar"
    echo "Bound ${guarded_services#"$STAGE/"} -> $ROOTFS/system/framework/services.jar"
fi
# The guarded jar is what keeps the guest away from One UI's data.
if [ "$(stat -c %d:%i "$ROOTFS/system/framework/services.jar")" != "$(stat -c %d:%i "$guarded_services")" ]; then
    echo "ERROR: the guarded services.jar is not in place; not starting the guest"
    exit 3
fi
# Patched guest surfaceflinger (no Qualcomm composer extension client; see
# scripts/make-overlays.sh). Inside the container only.
if [ -f "$STAGE/surfaceflinger_patched" ] && [ "${ONEOS_STOCK_SF:-0}" != "1" ]; then
    chmod 755 "$STAGE/surfaceflinger_patched"
    $BB umount -l "$ROOTFS/system/bin/surfaceflinger" 2>/dev/null || true
    $BB mount --bind "$STAGE/surfaceflinger_patched" "$ROOTFS/system/bin/surfaceflinger"
    echo "Bound surfaceflinger_patched -> $ROOTFS/system/bin/surfaceflinger"
fi
# Pixel Fold's device state policy without tent mode (scripts/patch-yogi-tent.py):
# it keeps the cover on until the hinge passes 90 degrees whenever it guesses a
# tent (screen kept on, rotated, or the second accelerometer a Galaxy has not).
# Off by default since test build 8: Samsung's hinge_angle sensor, the one the
# policy reads, reports every 4-6 s in coarse steps (180, 90/115, 0/5), and
# without tent mode Pixel followed those late readings: the inner panel came on
# about 5 s after opening, and a switch made folded started on the inner panel
# (owner, 11-06). ONEOS_GUEST_TENT=0 binds it again.
if [ "${ONEOS_GUEST_TENT:-1}" = 0 ] && [ -f "$STAGE/yogi-services_patched.jar" ]; then
    for YS in "$ROOTFS/system/system_ext/framework/yogi-services.jar" "$ROOTFS/system_ext/framework/yogi-services.jar"; do
        [ -f "$YS" ] && [ ! -L "$YS" ] || continue
        $BB umount -l "$YS" 2>/dev/null || true
        $BB mount --bind "$STAGE/yogi-services_patched.jar" "$YS" &&
            echo "Bound yogi-services_patched.jar -> $YS (no tent mode: the inner panel as soon as the hinge opens)"
        break
    done
fi
# The guest's boot animation on every panel (scripts/patch-bootanim-multidisplay.py):
# built without Android's multidisplay flag it drew on the first display only,
# the Fold's inner panel, and the cover stayed black when the switch started
# folded, though the guest's surfaceflinger lights every panel. The library
# keeps the image's name. Looks only: a missing or odd file leaves the image's
# own. ONEOS_GUEST_BOOTANIM_ALL=0 keeps it.
if [ "${ONEOS_GUEST_BOOTANIM_ALL:-1}" = 1 ]; then
    for l in libbootanimation_preapex libbootanimation; do
        BAL="$ROOTFS/system/lib64/$l.so"
        if [ -f "$STAGE/${l}_patched.so" ] && [ -f "$BAL" ] && [ ! -L "$BAL" ] && [ ! -L "$ROOTFS/system/lib64" ]; then
            $BB umount -l "$BAL" 2>/dev/null || true
            $BB mount --bind "$STAGE/${l}_patched.so" "$BAL" &&
                echo "Bound ${l}_patched.so -> $BAL (boot animation on every display)"
        fi
    done
fi
# The guest's own vold as "gvld" (run 44; scripts/make-overlays.sh,
# docs/inplace-return.md): vold_patched registers "gvld" and not
# android.system.vold.IVold/default, so One UI's vold keeps both its names all
# session (it cannot be restarted; the return without a reboot needs them).
# service.incremental_patched.so and the guarded services.jar look up "gvld".
# All three or none, as guards.txt lists them (hashes checked above): a
# services.jar that looks up "vold" next to this vold would get One UI's.
# guest_start.sh reads oneos_vold_name and checks both names before going on.
rm -f "$STAGE/data/oneos_vold_name"
VG=$(awk '/^#/ { next } $2 == "vold_patched" { v = 1 } $2 == "service.incremental_patched.so" { i = 1 } END { print v + i }' "$STAGE/guards.txt")
if [ "$VG" = 2 ]; then
    chmod 755 "$STAGE/vold_patched"
    chmod 644 "$STAGE/service.incremental_patched.so"
    for b in vold_patched:/system/bin/vold service.incremental_patched.so:/system/lib64/service.incremental.so; do
        src="$STAGE/${b%%:*}"; dst="$ROOTFS${b#*:}"
        $BB umount -l "$dst" 2>/dev/null || true
        $BB mount --bind "$src" "$dst"
        if [ "$(stat -c %d:%i "$dst" 2>/dev/null)" != "$(stat -c %d:%i "$src")" ]; then
            echo "ERROR: ${b%%:*} is not in place at $dst (guards.txt lists it); not starting the guest"
            exit 3
        fi
        echo "Bound ${b%%:*} -> $dst"
    done
    echo gvld > "$STAGE/data/oneos_vold_name"
    echo "Guest vold: registers gvld; One UI's vold keeps vold and android.system.vold.IVold/default"
elif [ "$VG" != 0 ]; then
    echo "ERROR: guards.txt lists only one of vold_patched and service.incremental_patched.so (a half-built set); not starting the guest"
    exit 3
elif [ -f "$STAGE/vold_patched" ]; then
    echo "Guest vold: vold_patched is staged but guards.txt does not list it (another overlay set): not bound, the guest vold takes vold"
else
    echo "Guest vold: no vold_patched for this image, the guest vold takes vold (no return without a reboot)"
fi
# vivo OriginOS: vivo-services.jar runs in system_server; its guarded build
# (patches/vivo_guards.py: vivo's IOemNetd never reaches One UI's netd, HAL
# extensions only when vivo's; the storage guards) must be in place, or the
# guest does not start.
VSJ="$ROOTFS/system/framework/vivo-services.jar"
if [ -e "$VSJ" ] || [ -L "$VSJ" ]; then
    if [ -f "$STAGE/vivo-services_patched.jar" ] && [ -f "$VSJ" ] && [ ! -L "$VSJ" ] && [ ! -L "$ROOTFS/system/framework" ]; then
        $BB umount -l "$VSJ" 2>/dev/null || true
        $BB mount --bind "$STAGE/vivo-services_patched.jar" "$VSJ"
    fi
    VJ=$(stat -c %d:%i "$VSJ" 2>/dev/null)
    if [ -z "$VJ" ] || [ "$VJ" != "$(stat -c %d:%i "$STAGE/vivo-services_patched.jar" 2>/dev/null)" ] ||
        ! awk '/^#/ { next } $2 == "vivo-services_patched.jar" { f = 1 } END { exit !f }' "$STAGE/guards.txt"; then
        echo "ERROR: the guarded vivo-services.jar is not in place; not starting the guest"
        exit 3
    fi
    echo "Bound vivo-services_patched.jar -> $VSJ"
fi
# vivo-telephony-common-platform-ex.jar (vivo OriginOS, MediaTek build): the phone
# process's MtkRIL waited for MediaTek's mtkradioex services, which a Samsung
# vendor lacks, and never connected to One UI's radio (seventh run: no SIM, no
# signal). The guarded build (patches/vivo_telephony.py) needs only the AOSP
# IRadio services; listed in guards.txt and checked above.
VTX="$ROOTFS/system/framework/vivo-telephony-common-platform-ex.jar"
if [ -f "$STAGE/vivo-telephony-common-platform-ex_patched.jar" ] && [ -f "$VTX" ] && [ ! -L "$VTX" ] && [ ! -L "$ROOTFS/system/framework" ]; then
    $BB umount -l "$VTX" 2>/dev/null || true
    $BB mount --bind "$STAGE/vivo-telephony-common-platform-ex_patched.jar" "$VTX" &&
        echo "Bound vivo-telephony-common-platform-ex_patched.jar -> $VTX (MtkRIL without mtkradioex)"
fi
# vivo-framework_patched.jar (boot class path, phone builds): vivo's brightness and
# sensor code keeps its normal tables (patches/vivo_brightness.py); with a device
# state above 0 (fold mode's OPEN, or the vendor's 3 in slab mode) it took
# "unfolded" tables a phone build lacks (ninth CN run: system_server died).
VFJ="$ROOTFS/system/framework/vivo-framework.jar"
if [ -f "$STAGE/vivo-framework_patched.jar" ] && [ -f "$VFJ" ] && [ ! -L "$VFJ" ] && [ ! -L "$ROOTFS/system/framework" ]; then
    $BB umount -l "$VFJ" 2>/dev/null || true
    $BB mount --bind "$STAGE/vivo-framework_patched.jar" "$VFJ" &&
        echo "Bound vivo-framework_patched.jar -> $VFJ (brightness on the phone build's tables)"
fi
# oplus-framework_patched.jar (boot class path, ColorOS and OxygenOS): outgoing calls
# over IMS where the carrier asks for VoLTE provisioning, which Samsung's IMS service
# answers with 0 (patches/oplus_ims_provision.py; Z Fold8 Spectrum 295249c3 dialled
# every call as GSM). guards.txt pins it (the check above).
OFJ="$ROOTFS/system/framework/oplus-framework.jar"
if [ -f "$STAGE/oplus-framework_patched.jar" ] && [ -f "$OFJ" ] && [ ! -L "$OFJ" ] && [ ! -L "$ROOTFS/system/framework" ]; then
    chmod 644 "$STAGE/oplus-framework_patched.jar"
    $BB umount -l "$OFJ" 2>/dev/null || true
    $BB mount --bind "$STAGE/oplus-framework_patched.jar" "$OFJ" &&
        echo "Bound oplus-framework_patched.jar -> $OFJ (IMS calls without the carrier's VoLTE provisioning)"
fi
# vivo's display and input side read their device type from ro.oneos.vivo.dtype
# (guest_props.sh; make-overlays.sh renamed the property in them): "foldable" for
# both panels while the apps keep the phone build's "phone" (fold mode 2).
for VL in libinputflinger libinputservice libandroid_servers; do
    VLF="$ROOTFS/system/lib64/$VL.so"
    [ -f "$STAGE/${VL}_patched.so" ] && [ -f "$VLF" ] && [ ! -L "$VLF" ] && [ ! -L "$ROOTFS/system/lib64" ] || continue
    chmod 644 "$STAGE/${VL}_patched.so"
    $BB umount -l "$VLF" 2>/dev/null || true
    $BB mount --bind "$STAGE/${VL}_patched.so" "$VLF" && echo "Bound ${VL}_patched.so -> $VLF (vivo's device type from ro.oneos.vivo.dtype)"
done
# framework-adapter_patched.jar (vivo OriginOS, boot class path): About phone's
# processor from the generic CPU nodes (patches/vivo_guards.py framework-adapter;
# "Processor null GHz" with One UI's vendor version). Cosmetic: a missing one
# leaves the image's.
FAJ="$ROOTFS/system/framework/framework-adapter.jar"
if [ -f "$STAGE/framework-adapter_patched.jar" ] && [ -f "$FAJ" ] && [ ! -L "$FAJ" ] && [ ! -L "$ROOTFS/system/framework" ]; then
    $BB umount -l "$FAJ" 2>/dev/null || true
    $BB mount --bind "$STAGE/framework-adapter_patched.jar" "$FAJ" &&
        echo "Bound framework-adapter_patched.jar -> $FAJ (CPU info from the generic nodes)"
fi
# BBKLauncher2_patched.apk (vivo OriginOS on a Fold): the bar phone's launcher
# stays one with ro.vivo.device.type=foldable (guest_props.sh): it reads a
# property no build sets instead (patches/vivo_launcher.py), and framework.jar's
# FtDeviceInfo answers "phone" in its process (vivo_guards.py). As a foldable it
# exited at start (eighth run), then crashed in foldable paths its build lacks
# (ninth run). Only over a build it was written for (the X500 Pro Max global,
# the CN PD2609MA), and only over the very APK it was made from
# (BBKLauncher2_patched.apk.src_sha256, written by make-overlays.sh): a global
# set's launcher must never go over the CN image's, or the other way round.
VLA="$ROOTFS/system/app/BBKLauncher2/BBKLauncher2.apk"
if [ -f "$STAGE/BBKLauncher2_patched.apk" ] && [ -f "$VLA" ] && [ ! -L "$VLA" ] && [ ! -L "$ROOTFS/system/app" ]; then
    $BB umount -l "$VLA" 2>/dev/null || true
    VLA_SUM=$(sha256sum "$VLA" 2>/dev/null | cut -d' ' -f1)
    VLA_SRC=$(cat "$STAGE/BBKLauncher2_patched.apk.src_sha256" 2>/dev/null)
    case "$VLA_SUM" in
        4927b1690e9b60884a495f71d9ba71086cf047f2c37f5f59e210c8fd6cb38a0a|cc6bb458eae1c0fc3f452df439089cf4fa95419516e3bac2c4d7c329ce38e03a) ;;
        *) VLA_SUM="" ;;
    esac
    if [ -z "$VLA_SUM" ]; then
        echo "vivo launcher: this image's BBKLauncher2.apk is another build; its own stays"
    elif [ "$VLA_SRC" != "$VLA_SUM" ]; then
        echo "vivo launcher: the staged BBKLauncher2_patched.apk was made from another BBKLauncher2.apk (${VLA_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/BBKLauncher2_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/BBKLauncher2_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/BBKLauncher2_patched.apk" "$VLA" &&
            $BB mount -o remount,bind,ro "$STAGE/BBKLauncher2_patched.apk" "$VLA" 2>/dev/null
        if [ "$(stat -c %d:%i "$VLA" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/BBKLauncher2_patched.apk")" ]; then
            echo "Bound BBKLauncher2_patched.apk -> $VLA (the bar phone's launcher keeps its device type)"
        else
            echo "!!! WARNING: BBKLauncher2_patched.apk is not in place; vivo's launcher may take foldable paths it lacks"
        fi
    fi
fi
# FingerprintUI_patched.apk (OriginOS, 0.5.77; switcher/patches/vivo_fpui_ext_check.py): vivo's FingerprintUI took
# the Galaxy fingerprint HAL's extension (Samsung's ISehBiometricsFingerprint) for vivo's own and its first call
# failed, so the persistent com.vivo.biometrics process (FaceUI + FingerprintUI) died and restarted every 0.5-5 s
# (owner's A36 12-15: 1,204 crashes in one session, system_server 94-130 % CPU, every animation stuttering). Only
# over the very APK it was made from (FingerprintUI_patched.apk.src_sha256, written by make-overlays.sh).
# ONEOS_GUEST_VIVO_FPUI=0 keeps the image's.
VFU="$ROOTFS/system/app/FingerprintUI/FingerprintUI.apk"
if [ -f "$STAGE/FingerprintUI_patched.apk" ] && [ ! -L "$STAGE/FingerprintUI_patched.apk" ] && [ -f "$VFU" ] && [ ! -L "$VFU" ] &&
   [ ! -L "$ROOTFS/system/app" ] && [ "${ONEOS_GUEST_VIVO_FPUI:-1}" = 1 ]; then
    $BB umount -l "$VFU" 2>/dev/null || true
    VFU_SUM=$(sha256sum "$VFU" 2>/dev/null | cut -d' ' -f1)
    VFU_SRC=$(cat "$STAGE/FingerprintUI_patched.apk.src_sha256" 2>/dev/null)
    if [ -z "$VFU_SUM" ] || [ "$VFU_SRC" != "$VFU_SUM" ]; then
        echo "vivo FingerprintUI: the staged FingerprintUI_patched.apk was made from another FingerprintUI.apk (${VFU_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/FingerprintUI_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/FingerprintUI_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/FingerprintUI_patched.apk" "$VFU" &&
            $BB mount -o remount,bind,ro "$STAGE/FingerprintUI_patched.apk" "$VFU" 2>/dev/null
        if [ "$(stat -c %d:%i "$VFU" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/FingerprintUI_patched.apk")" ]; then
            echo "Bound FingerprintUI_patched.apk -> $VFU (Samsung's fingerprint HAL extension not taken for vivo's)"
        else
            echo "!!! WARNING: FingerprintUI_patched.apk is not in place; com.vivo.biometrics may crash in a loop"
        fi
    fi
fi
# OplusGestureUI_patched.apk (ColorOS, 0.5.32; switcher/patches/coloros_lift_wake.py): raise to wake from the
# Galaxy's pick-up gesture sensor. ColorOS's gesture service took every Galaxy tilt for "put down" (OPPO's sensor
# sends 0 for a lift, Samsung's 1.0 for any tilt), so the screen never woke (S24 FE, report 44afc238). Only over
# the very APK it was made from (OplusGestureUI_patched.apk.src_sha256, written by make-overlays.sh).
OGU="$ROOTFS/system/system_ext/app/OplusGestureUI/OplusGestureUI.apk"
if [ -f "$STAGE/OplusGestureUI_patched.apk" ] && [ -f "$OGU" ] && [ ! -L "$OGU" ] && [ "${ONEOS_GUEST_LIFT_WAKE:-1}" = 1 ]; then
    $BB umount -l "$OGU" 2>/dev/null || true
    OGU_SUM=$(sha256sum "$OGU" 2>/dev/null | cut -d' ' -f1)
    OGU_SRC=$(cat "$STAGE/OplusGestureUI_patched.apk.src_sha256" 2>/dev/null)
    if [ -z "$OGU_SUM" ] || [ "$OGU_SRC" != "$OGU_SUM" ]; then
        echo "ColorOS raise to wake: the staged OplusGestureUI_patched.apk was made from another OplusGestureUI.apk (${OGU_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/OplusGestureUI_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/OplusGestureUI_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/OplusGestureUI_patched.apk" "$OGU" &&
            $BB mount -o remount,bind,ro "$STAGE/OplusGestureUI_patched.apk" "$OGU" 2>/dev/null
        if [ "$(stat -c %d:%i "$OGU" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/OplusGestureUI_patched.apk")" ]; then
            echo "Bound OplusGestureUI_patched.apk -> $OGU (raise to wake from the pick-up sensor)"
        else
            echo "!!! WARNING: OplusGestureUI_patched.apk is not in place; raise to wake stays off on this phone"
        fi
    fi
fi
if [ -f "$STAGE/oplus-services_patched.jar" ] && [ -f "$ROOTFS/system/framework/oplus-services.jar" ]; then
    $BB umount -l "$ROOTFS/system/framework/oplus-services.jar" 2>/dev/null || true
    $BB mount --bind "$STAGE/oplus-services_patched.jar" "$ROOTFS/system/framework/oplus-services.jar"
    echo "Bound oplus-services_patched.jar -> $ROOTFS/system/framework/oplus-services.jar"
fi
# OneOS: checked like services.jar. This jar carries guards too (storage,
# installd callers, sysrq; scripts/make-overlays.sh), and a failed bind used
# to start the guest with ColorOS's own. An image without it (Pixel) has no
# OPPO framework to guard.
if [ -e "$ROOTFS/system/framework/oplus-services.jar" ] || [ -L "$ROOTFS/system/framework/oplus-services.jar" ]; then
    OSJ=$(stat -c %d:%i "$ROOTFS/system/framework/oplus-services.jar" 2>/dev/null)
    if [ -z "$OSJ" ] || [ "$OSJ" != "$(stat -c %d:%i "$STAGE/oplus-services_patched.jar" 2>/dev/null)" ] ||
        ! awk '/^#/ { next } $2 == "oplus-services_patched.jar" { f = 1 } END { exit !f }' "$STAGE/guards.txt"; then
        echo "ERROR: the guarded oplus-services.jar is not in place; not starting the guest"
        exit 3
    fi
else
    echo "No oplus-services.jar in the guest image: only services.jar carries guards"
fi
# Bluetooth A2DP and USB outputs for a guest that reads Samsung's plain audio
# policy file. On the Exynos phones with a HIDL audio HAL (A16 5G, A34, A35,
# S24, S24+) /vendor/etc/audio_policy_configuration.xml is the short file
# Samsung ships for the vendor tests: speaker, earpiece, wired headset and
# Bluetooth calls, no A2DP device, no Bluetooth module and no USB one (the
# _sec file One UI's own audioserver loads has them in its primary module). A
# guest that reads the plain file connects earbuds, the Bluetooth audio bridge
# starts the session, and audio policy has nowhere to send the sound ("could
# not find HW module for device type 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP'", A35
# sessions 631945a2 and b06d044f; the same for AUDIO_DEVICE_OUT_USB_HEADSET
# in b06d044f, where only the modules primary and r_submix were loaded).
#
# apm_copy <vendor file> <out file> <1: outputs may be added> writes the file
# with its relative xi:include hrefs made absolute, since the copy no longer
# sits next to the files they name, and then adds what the file lacks.
#
# Bluetooth A2DP (apm_a2dp): where the file and the files it includes name no
# A2DP output, a vendor manifest names an AIDL Bluetooth audio factory
# (Samsung's, for the bridge, or Android's: with the older HIDL one of the
# A25, A33 and S23 FE the guest's Bluetooth has no audio session to give the
# HAL, and sound would leave the speaker for nothing) and ONEOS_GUEST_APM_A2DP
# is not 0. One of two ways:
#   - The vendor's own Bluetooth module: Android's
#     bluetooth_audio_policy_configuration.xml (the _7_0 one for a 7.x policy
#     file that has it) included at the end of <modules>, where the vendor has
#     that file and the library the module loads (audio.bluetooth.*.so) and
#     the phone is not a Qualcomm one. This is a user's fix: on his Galaxy A35
#     with OxygenOS 16 he included this file and the USB one in a copy bound
#     over the guest's file, with a script of his own, and Bluetooth and USB
#     headphones played. 0.4.90 does the same before the guest starts.
#     ONEOS_GUEST_APM_BT_MODULE=0 takes the other way, =1 takes this one on a
#     Qualcomm phone too. The S23 family (SM8550) takes it as well (0.5.00):
#     with 0.4.99 the bridge handed the guest's hardware-offload A2DP session
#     to Samsung's provider, but no port of the HIDL HAL's PAL ever watched it
#     ("has NO port state observer") and every start failed ("Rx device start
#     failed with status -38", ColorOS reports 7eeafc87 and 5528e31a; Pixel
#     e353ca45 played on the speaker), while One UI on the same phone plays
#     through a software A2DP session and this module. The S24 and S24+
#     (SM8650) play on the primary module (Nothing OS 32b35f59, ColorOS and
#     Pixel reports), so they keep that way. The S24 Ultra (SM-S928*) with the
#     Pixel, PixelOS, LineageOS and Infinity-X images takes the module (pull
#     request #358, ankaserdev: on the primary module those played on the
#     speaker), and where the vendor lacks it gets no A2DP outputs rather than
#     the primary module's; the Bluetooth audio bridge then watches for the
#     name being taken (oneos_switch.sh, --watch-replacements). guest_props.sh
#     then turns A2DP offload off in the guest (the marker $STAGE/guest_bt_sw),
#     so it opens the software session.
#   - Otherwise, where One UI's _sec or _base file has an A2DP output, three
#     A2DP devices in the primary module as that file has them (16-bit PCM,
#     48 kHz stereo), fed by the speaker's own mix ports except the mmap ones
#     (0.4.85; it played on a Qualcomm vendor, Nothing OS session 32b35f59,
#     and no report says it did on an Exynos one).
#
# USB (apm_usb): where the file and the files it includes name no USB output
# and the vendor has Android's usb_audio_policy_configuration.xml and the
# library its module loads (audio.usb.*.so), that file is included the same
# way. ONEOS_GUEST_APM_USB=0 leaves it out.
#
# Speaker, earpiece, headset and microphones stay as the file has them.
# APM_NOTE says what was done for Bluetooth and APM_USB what was done for USB
# (empty: nothing); APM_ADDED is 1 when the copy has more in it than the
# vendor's file. A file whose layout these do not follow is left as it is.

# apm_hw_lib <module>: the vendor has the audio HAL library a policy module of
# that name loads (audio.<module>.<variant>.so).
apm_hw_lib() {
    for apm_d in /vendor/lib64/hw /vendor/lib/hw /odm/lib64/hw /odm/lib/hw; do
        for apm_f in "$apm_d/audio.$1."*.so; do
            [ -f "$apm_f" ] && return 0
        done
    done
    return 1
}

# apm_format <copy>: the version the policy file says it is written in ("7.0":
# lists with spaces; "1.0": with commas).
apm_format() {
    $BB tr '\n\t' '  ' < "$1" | $BB sed -n 's/.*<audioPolicyConfiguration[^>]* version="\([0-9.]*\)".*/\1/p'
}

# apm_include <copy> <module file> <why>: the module file included at the end
# of the copy's <modules>, under a comment that says why. Only in a file that
# declares xi: and has one </modules> outside its comments.
apm_include() {
    rm -f "$1.inc"
    if awk -v inc="$2" -v why="$3" '
        function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
        { doc = doc $0 "\n" }
        END {
            w = doc
            while ((i = index(w, "<!--")) > 0) {
                j = index(substr(w, i), "-->"); if (!j) exit 1
                w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
            }
            if (!index(w, "xmlns:xi=")) exit 1
            p = index(w, "</modules>"); if (!p || index(substr(w, p + 1), "</modules>")) exit 1
            # The indentation of </modules>, where it stands alone on its line.
            b = p; while (b > 1 && substr(doc, b - 1, 1) != "\n") b--
            ind = substr(doc, b, p - b); lead = ""
            if (ind !~ /^[ \t]*$/) { ind = "    "; lead = "\n" ind }
            printf "%s", substr(doc, 1, p - 1) lead "    <!-- OneOS: " why " -->\n" ind "    <xi:include href=\"" inc "\"/>\n" ind substr(doc, p)
        }' "$1" > "$1.inc" && [ "$($BB grep -c "<xi:include href=\"$2\"/>" "$1.inc")" = 1 ]; then
        cat "$1.inc" > "$1"
        rm -f "$1.inc"
        return 0
    fi
    rm -f "$1.inc"
    return 1
}

# apm_s24u_module: a Galaxy S24 Ultra (SM-S928*, SM8650) with one of the
# images that play A2DP only through the vendor's Bluetooth module (see above).
# 12-21 Hello UI on every One UI 9 phone: helloui17-wukong too, like its PixelOS siblings.
apm_s24u_module() {
    case "$(getprop ro.product.model):$(getprop ro.soc.model)" in SM-S928*:SM8650) ;; *) return 1 ;; esac
    $BB grep -qs -E '^  "image": "(pixel9proxl-komodo|pixelos17-onyx|lineage24-infiniti|infinityx41-findx9u|evox17-garnet|pixel18-panther|helloui17-wukong)",$' "$STAGE/.oneos_stage"
}

# apm_a2dp <vendor file> <copy>: the Bluetooth A2DP outputs, see above.
apm_a2dp() {
    if [ "${ONEOS_GUEST_APM_A2DP:-1}" != 1 ]; then
        APM_NOTE="no A2DP outputs added (ONEOS_GUEST_APM_A2DP=$ONEOS_GUEST_APM_A2DP)"; return 0
    fi
    apm_inc=$($BB grep -o 'href="/[^" ]*"' "$2" | $BB sed -e 's/^href="//' -e 's/"$//')
    if $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP' "$2" $apm_inc; then
        APM_NOTE="it has A2DP outputs of its own"; return 0
    fi
    apm_s24u=0
    case "${ONEOS_GUEST_APM_BT_MODULE:-auto}" in
        0) apm_mod=0 ;;
        1) apm_mod=1 ;;
        *) apm_mod=1
           case "$(getprop ro.soc.manufacturer):$(getprop ro.soc.model)" in
               QTI:SM8550|QTI:SM8450|QTI:SM8350) ;;
               QTI:*) apm_mod=0 ;;
           esac
           if apm_s24u_module; then apm_mod=1; apm_s24u=1; fi ;;
    esac
    if [ "$apm_mod" = 1 ]; then
        apm_bt=/vendor/etc/bluetooth_audio_policy_configuration.xml
        apm_fmt=$(apm_format "$2")
        case "$apm_fmt" in
            7.*) if $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP"' "${apm_bt%.xml}_7_0.xml"; then apm_bt="${apm_bt%.xml}_7_0.xml"; fi ;;
        esac
        if $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP"' "$apm_bt" && apm_hw_lib bluetooth \
           && $BB grep -rqs -E 'ISehBluetoothAudioProviders?Factory|IBluetoothAudioProviderFactory' /vendor/etc/vintf/; then
            case "$apm_fmt:$apm_bt" in
                7.*:*_7_0.xml) ;;
                7.*:*)
                    if $BB grep -qE '(samplingRates|channelMasks|encodedFormats)="[^"]*,[^"]*"' "$apm_bt"; then
                        rm -f "$2.bt7"
                        if awk '
                            function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
                            { doc = doc $0 "\n" }
                            END {
                                w = doc
                                while ((i = index(w, "<!--")) > 0) {
                                    j = index(substr(w, i), "-->"); if (!j) exit 1
                                    w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
                                }
                                p = index(w, "</modules>"); if (!p || index(substr(w, p + 1), "</modules>")) exit 1
                                b = p; while (b > 1 && substr(doc, b - 1, 1) != "\n") b--
                                ind = substr(doc, b, p - b); lead = ""
                                if (ind !~ /^[ \t]*$/) { ind = "    "; lead = "\n" ind }
                                printf "%s", substr(doc, 1, p - 1) lead "    <!-- OneOS: Bluetooth A2DP through the vendor'\''s own Bluetooth audio module (7.0 syntax) -->\n" \
                                    ind "    <module name=\"bluetooth\" halVersion=\"2.0\">\n" \
                                    ind "        <mixPorts>\n" \
                                    ind "            <mixPort name=\"a2dp output\" role=\"source\"/>\n" \
                                    ind "            <mixPort name=\"hearing aid output\" role=\"source\">\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\"\n" \
                                    ind "                         samplingRates=\"24000 16000\"\n" \
                                    ind "                         channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "            </mixPort>\n" \
                                    ind "        </mixPorts>\n" \
                                    ind "        <devicePorts>\n" \
                                    ind "            <devicePort tagName=\"BT A2DP Out\" type=\"AUDIO_DEVICE_OUT_BLUETOOTH_A2DP\" role=\"sink\">\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_24_BIT_PACKED\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_8_24_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_32_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "            </devicePort>\n" \
                                    ind "            <devicePort tagName=\"BT A2DP Headphones\" type=\"AUDIO_DEVICE_OUT_BLUETOOTH_A2DP_HEADPHONES\" role=\"sink\">\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_24_BIT_PACKED\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_8_24_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_32_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "            </devicePort>\n" \
                                    ind "            <devicePort tagName=\"BT A2DP Speaker\" type=\"AUDIO_DEVICE_OUT_BLUETOOTH_A2DP_SPEAKER\" role=\"sink\">\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_24_BIT_PACKED\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_8_24_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "                <profile name=\"\" format=\"AUDIO_FORMAT_PCM_32_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                                    ind "            </devicePort>\n" \
                                    ind "            <devicePort tagName=\"BT Hearing Aid Out\" type=\"AUDIO_DEVICE_OUT_HEARING_AID\" role=\"sink\"/>\n" \
                                    ind "        </devicePorts>\n" \
                                    ind "        <routes>\n" \
                                    ind "            <route type=\"mix\" sink=\"BT A2DP Out\" sources=\"a2dp output\"/>\n" \
                                    ind "            <route type=\"mix\" sink=\"BT A2DP Headphones\" sources=\"a2dp output\"/>\n" \
                                    ind "            <route type=\"mix\" sink=\"BT A2DP Speaker\" sources=\"a2dp output\"/>\n" \
                                    ind "            <route type=\"mix\" sink=\"BT Hearing Aid Out\" sources=\"hearing aid output\"/>\n" \
                                    ind "        </routes>\n" \
                                    ind "    </module>\n" ind substr(doc, p)
                            }' "$2" > "$2.bt7" && [ "$($BB grep -c 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP' "$2.bt7")" -ge 3 ]; then
                            cat "$2.bt7" > "$2"
                            rm -f "$2.bt7"
                            APM_NOTE="Bluetooth A2DP outputs added with the vendor's Bluetooth module (inlined 7.0)"
                            APM_ADDED=1
                            return 0
                        fi
                        rm -f "$2.bt7"
                    fi ;;
            esac
            if apm_include "$2" "$apm_bt" "Bluetooth A2DP through the vendor's own Bluetooth audio module"; then
                APM_NOTE="Bluetooth A2DP outputs added with the vendor's Bluetooth module (${apm_bt##*/})"
                APM_ADDED=1
                return 0
            fi
        fi
        if [ "$apm_s24u" = 1 ]; then
            APM_NOTE="no A2DP outputs added (S24 Ultra: the vendor's Bluetooth module is missing, and the primary module's play on the speaker)"; return 0
        fi
    fi
    if ! $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP"' /vendor/etc/audio_policy_configuration_sec.xml /vendor/etc/audio_policy_configuration_base.xml; then
        APM_NOTE="no A2DP outputs added (One UI's own policy file has none)"; return 0
    fi
    if ! $BB grep -rqs -E 'ISehBluetoothAudioProviderFactory|IBluetoothAudioProviderFactory' /vendor/etc/vintf/; then
        APM_NOTE="no A2DP outputs added (no AIDL Bluetooth audio HAL on this phone)"; return 0
    fi
    if awk '
        function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
        function attr(tag, name,  v, q) {
            if (!match(tag, "[ \t\n]" name "[ \t\n]*=[ \t\n]*\"[^\"]*\"")) return ""
            v = substr(tag, RSTART, RLENGTH); q = index(v, "\"")
            return substr(v, q + 1, length(v) - q - 1)
        }
        # The first <el ...> tag whose attribute key is val: its attribute want.
        function tagwith(m, el, key, val, want,  p, i, j, tag) {
            p = m
            while ((i = index(p, "<" el)) > 0) {
                p = substr(p, i); j = index(p, ">"); if (!j) return ""
                tag = substr(p, 1, j)
                if (attr(tag, key) == val) return attr(tag, want)
                p = substr(p, j + 1)
            }
            return ""
        }
        { doc = doc $0 "\n" }
        END {
            # Comments blanked in a working copy, so that positions stay those of the file.
            w = doc
            while ((i = index(w, "<!--")) > 0) {
                j = index(substr(w, i), "-->"); if (!j) exit 1
                w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
            }
            if (index(w, "OneOS BT A2DP")) exit 1
            if (!match(w, "<module[^>]*[ \t\n]name[ \t\n]*=[ \t\n]*\"primary\"[^>]*>")) exit 1
            ms = RSTART; me = index(substr(w, ms), "</module>"); if (!me) exit 1
            m = substr(w, ms, me - 1)
            spk = tagwith(m, "devicePort", "type", "AUDIO_DEVICE_OUT_SPEAKER", "tagName"); if (spk == "") exit 1
            src = tagwith(m, "route", "sink", spk, "sources"); if (src == "") exit 1
            n = split(src, a, ","); out = ""
            for (k = 1; k <= n; k++) {
                s = a[k]; gsub(/^[ \t\n]+/, "", s); gsub(/[ \t\n]+$/, "", s)
                if (s == "" || tolower(s) ~ /mmap/) continue
                if (tagwith(m, "mixPort", "name", s, "role") != "source") exit 1
                out = out (out == "" ? "" : ",") s
            }
            if (out == "") exit 1
            dp = index(m, "</devicePorts>"); rt = index(m, "</routes>"); if (!dp || rt < dp) exit 1
            dp = ms + dp - 1; rt = ms + rt - 1
            ind = "            "
            split("Out Headphones Speaker", nm, " "); split("x _HEADPHONES _SPEAKER", ty, " "); ty[1] = ""
            ports = "<!-- OneOS: Bluetooth A2DP through the primary module, as in the policy file One UI itself loads -->\n" ind
            routes = ""
            for (k = 1; k <= 3; k++) {
                ports = ports "<devicePort tagName=\"OneOS BT A2DP " nm[k] "\" type=\"AUDIO_DEVICE_OUT_BLUETOOTH_A2DP" ty[k] "\" role=\"sink\">\n" \
                    ind "    <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" \
                    ind "</devicePort>\n" ind
                routes = routes "<route type=\"mix\" sink=\"OneOS BT A2DP " nm[k] "\" sources=\"" out "\"/>\n" ind
            }
            printf "%s", substr(doc, 1, dp - 1) ports substr(doc, dp, rt - dp) routes substr(doc, rt)
        }' "$2" > "$2.a2dp" && [ "$($BB grep -c 'tagName="OneOS BT A2DP ' "$2.a2dp")" = 3 ]; then
        APM_NOTE="Bluetooth A2DP outputs added on $($BB sed -n 's/.*sink="OneOS BT A2DP Out" sources="\([^"]*\)".*/\1/p' "$2.a2dp")"
        cat "$2.a2dp" > "$2"
        APM_ADDED=1
    else
        APM_NOTE="no A2DP outputs added (the layout of $1 is not one this knows)"
    fi
    rm -f "$2.a2dp"
}

# apm_usb <copy>: the USB outputs, see above.
# 0.5.33 (Galaxy A35, LineageOS: USB-C headphones silent; a tester's module fixed it with a policy file that has
# them in the primary module): "a USB output" means a USB device or headset. The A35's
# usb_audio_policy_configuration.xml names only AUDIO_DEVICE_OUT_USB_ACCESSORY ("USB Host Out"), which the old
# check took for USB headphones, so it logged "USB outputs added" and the guest had none (A35 OxygenOS 5a57891c:
# the usb module held the accessory port alone). That file is still included where it names any USB output (the
# accessory stays as it was). Where no file names a USB device or headset after that, and One UI's own policy
# file (_sec or _base) has them, Samsung's primary HAL plays USB audio, as on One UI: the primary module gets
# the tester's layout - USB device and headset ports both ways (no profiles: the HAL reports them when they are
# plugged), the hifi_playback and hifi_input mix ports, the outputs fed by every output mix port of the module
# and hifi_playback, the inputs added to the module's capture route and to hifi_input.
apm_usb() {
    [ "${ONEOS_GUEST_APM_USB:-1}" = 1 ] || return 0
    apm_dev='AUDIO_DEVICE_OUT_USB_(DEVICE|HEADSET)"'
    apm_inc=$($BB grep -o 'href="/[^" ]*"' "$1" | $BB sed -e 's/^href="//' -e 's/"$//')
    if $BB grep -qs -E "$apm_dev" "$1" $apm_inc; then return 0; fi
    apm_uf=/vendor/etc/usb_audio_policy_configuration.xml
    if ! $BB grep -qs 'AUDIO_DEVICE_OUT_USB_' "$1" $apm_inc && $BB grep -qs 'AUDIO_DEVICE_OUT_USB_' "$apm_uf" && apm_hw_lib usb \
       && apm_include "$1" "$apm_uf" "USB headphones through the vendor's own usb audio module"; then
        APM_USB="USB outputs added with the vendor's usb module (${apm_uf##*/})"
        APM_ADDED=1
        $BB grep -qs -E "$apm_dev" "$apm_uf" && return 0
        APM_USB="the vendor's usb module (${apm_uf##*/}) included, but it has no USB device or headset"
    fi
    $BB grep -qs -E "$apm_dev" /vendor/etc/audio_policy_configuration_sec.xml /vendor/etc/audio_policy_configuration_base.xml || return 0
    rm -f "$1.usb"
    if awk '
        function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
        function attr(tag, name,  v, q) {
            if (!match(tag, "[ \t\n]" name "[ \t\n]*=[ \t\n]*\"[^\"]*\"")) return ""
            v = substr(tag, RSTART, RLENGTH); q = index(v, "\"")
            return substr(v, q + 1, length(v) - q - 1)
        }
        { doc = doc $0 "\n" }
        END {
            w = doc
            while ((i = index(w, "<!--")) > 0) {
                j = index(substr(w, i), "-->"); if (!j) exit 1
                w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
            }
            if (index(w, "OneOS USB")) exit 1
            if (!match(w, "<module[^>]*[ \t\n]name[ \t\n]*=[ \t\n]*\"primary\"[^>]*>")) exit 1
            ms = RSTART; me = index(substr(w, ms), "</module>"); if (!me) exit 1
            m = substr(w, ms, me - 1)
            # Output and input mix ports of the module, in their order.
            outs = ""; cap = ""; p = m
            while ((i = index(p, "<mixPort")) > 0) {
                p = substr(p, i); j = index(p, ">"); if (!j) exit 1
                tag = substr(p, 1, j); n = attr(tag, "name"); r = attr(tag, "role")
                if (n == "hifi_playback" || n == "hifi_input") exit 1
                if (r == "source" && n != "") outs = outs (outs == "" ? "" : ",") n
                if (r == "sink" && n != "" && cap == "") cap = n
                p = substr(p, j + 1)
            }
            if (outs == "" || cap == "") exit 1
            # The capture route: <route ... sink="<first input mix port>" ...>, its sources attribute.
            p = m; cr = 0
            while ((i = index(p, "<route")) > 0) {
                j = index(substr(p, i), ">"); if (!j) exit 1
                tag = substr(p, i, j)
                if (attr(tag, "sink") == cap) { cr = (length(m) - length(p)) + i; crl = j; break }
                p = substr(p, i + j)
            }
            if (!cr) exit 1
            ctag = substr(m, cr, crl)
            if (!match(ctag, "[ \t\n]sources[ \t\n]*=[ \t\n]*\"[^\"]*\"")) exit 1
            sq = RSTART + RLENGTH - 1                       # the closing quote of sources, in ctag
            mp = index(m, "</mixPorts>"); dp = index(m, "</devicePorts>"); rt = index(m, "</routes>")
            if (!mp || !dp || !rt || !(mp < dp && dp < rt && cr < rt)) exit 1
            ind = "            "
            mixes = "<!-- OneOS USB: USB audio through the primary module, as in the policy file One UI itself loads -->\n" ind \
                "<mixPort name=\"hifi_playback\" role=\"source\"/>\n" ind "<mixPort name=\"hifi_input\" role=\"sink\"/>\n" ind
            ports = "<!-- OneOS USB devices -->\n" ind \
                "<devicePort tagName=\"OneOS USB Device Out\" type=\"AUDIO_DEVICE_OUT_USB_DEVICE\" role=\"sink\"/>\n" ind \
                "<devicePort tagName=\"OneOS USB Headset Out\" type=\"AUDIO_DEVICE_OUT_USB_HEADSET\" role=\"sink\"/>\n" ind \
                "<devicePort tagName=\"OneOS USB Device In\" type=\"AUDIO_DEVICE_IN_USB_DEVICE\" role=\"source\"/>\n" ind \
                "<devicePort tagName=\"OneOS USB Headset In\" type=\"AUDIO_DEVICE_IN_USB_HEADSET\" role=\"source\"/>\n" ind
            src = outs ",hifi_playback"
            routes = "<!-- OneOS USB routes -->\n" ind \
                "<route type=\"mix\" sink=\"OneOS USB Device Out\" sources=\"" src "\"/>\n" ind \
                "<route type=\"mix\" sink=\"OneOS USB Headset Out\" sources=\"" src "\"/>\n" ind \
                "<route type=\"mix\" sink=\"hifi_input\" sources=\"OneOS USB Device In,OneOS USB Headset In\"/>\n" ind
            # Absolute positions in doc (comments were blanked in place, so positions agree).
            MP = ms + mp - 1; DP = ms + dp - 1; RT = ms + rt - 1; SQ = ms + cr - 1 + sq - 1
            printf "%s", substr(doc, 1, MP - 1) mixes substr(doc, MP, DP - MP) ports substr(doc, DP, SQ - DP) \
                ",OneOS USB Device In,OneOS USB Headset In" substr(doc, SQ, RT - SQ) routes substr(doc, RT)
        }' "$1" > "$1.usb" && [ "$($BB grep -c 'tagName="OneOS USB ' "$1.usb")" = 4 ]; then
        cat "$1.usb" > "$1"
        APM_USB="USB outputs added on the primary module (${APM_USB:+$APM_USB; }as in One UI's own policy file)"
        APM_ADDED=1
    else
        APM_USB="${APM_USB:+$APM_USB; }no USB outputs added on the primary module (its layout is not one this knows)"
    fi
    rm -f "$1.usb"
    return 0
}

# apm_speaker_deep_buffer <copy>: route 24-bit deep-buffer output to Speaker when One UI's own policy
# (_sec) declares AUDIO_OUTPUT_FLAG_DEEP_BUFFER + AUDIO_FORMAT_PCM_8_24_BIT on Speaker, while the plain
# /vendor/etc/audio_policy_configuration.xml left Speaker at 16-bit primary/fast (S24 FE ColorOS: without
# this, YouTube Music played on 16-bit fast_out with XRUNs/underruns and bypassed the 24-bit deep-buffer chain).
apm_speaker_deep_buffer() {
    # ColorOS/OxygenOS guests only, where it was tested (0.5.37 review of pull request #355);
    # ONEOS_GUEST_APM_DEEP_BUFFER=1 forces it for another image, 0 turns it off.
    apm_dd=0; { [ -d "$ROOTFS/my_product" ] || [ -e "$ROOTFS/system/framework/oplus-services.jar" ]; } && apm_dd=1
    [ "${ONEOS_GUEST_APM_DEEP_BUFFER:-$apm_dd}" = 1 ] || return 0
    apm_sec=${APM_SEC_XML:-/vendor/etc/audio_policy_configuration_sec.xml}
    [ -f "$apm_sec" ] || return 0
    $BB grep -qs 'AUDIO_OUTPUT_FLAG_DEEP_BUFFER' "$apm_sec" || return 0
    $BB grep -qs 'AUDIO_FORMAT_PCM_8_24_BIT' "$apm_sec" || return 0
    rm -f "$1.deep"
    awk '
        function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
        function attr(tag, name,  v, q) {
            if (!match(tag, "[ \t\n]" name "[ \t\n]*=[ \t\n]*\"[^\"]*\"")) return ""
            v = substr(tag, RSTART, RLENGTH); q = index(v, "\"")
            return substr(v, q + 1, length(v) - q - 1)
        }
        { doc = doc $0 "\n" }
        END {
            w = doc
            while ((i = index(w, "<!--")) > 0) {
                j = index(substr(w, i), "-->"); if (!j) exit 1
                w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
            }
            if (!match(w, "<module[^>]*[ \t\n]name[ \t\n]*=[ \t\n]*\"primary\"[^>]*>")) exit 1
            ms = RSTART; me = index(substr(w, ms), "</module>"); if (!me) exit 1
            m = substr(w, ms, me - 1)

            # Find deep-buffer source mixPort with 24-bit PCM profile.
            deep = ""; p = m
            while ((i = index(p, "<mixPort")) > 0) {
                p = substr(p, i); j = index(p, ">"); if (!j) exit 1
                tag = substr(p, 1, j)
                if (substr(tag, length(tag) - 1, 2) != "/>" &&
                    attr(tag, "role") == "source" &&
                    index(attr(tag, "flags"), "AUDIO_OUTPUT_FLAG_DEEP_BUFFER") > 0) {
                    mc = index(p, "</mixPort>"); if (!mc) exit 1
                    blk = substr(p, 1, mc)
                    if (index(blk, "AUDIO_FORMAT_PCM_8_24_BIT") > 0) {
                        deep = attr(tag, "name")
                        break
                    }
                }
                p = substr(p, j + 1)
            }
            if (deep == "") exit 1

            # Find Speaker devicePort (AUDIO_DEVICE_OUT_SPEAKER).
            spk = ""; spkEndAbs = 0; needProf = 0; p = m; off = 0
            while ((i = index(p, "<devicePort")) > 0) {
                off += i - 1; p = substr(p, i); j = index(p, ">"); if (!j) exit 1
                tag = substr(p, 1, j)
                if (attr(tag, "type") == "AUDIO_DEVICE_OUT_SPEAKER") {
                    spk = attr(tag, "tagName")
                    if (substr(tag, length(tag) - 1, 2) == "/>") exit 1
                    dc = index(p, "</devicePort>"); if (!dc) exit 1
                    blk = substr(p, 1, dc)
                    needProf = (index(blk, "AUDIO_FORMAT_PCM_8_24_BIT") == 0)
                    spkEndAbs = ms + off + dc - 1
                    break
                }
                off += j; p = substr(p, j + 1)
            }
            if (spk == "" || !spkEndAbs) exit 1

            # Find <route type="mix" sink="<Speaker>" sources="..."/>.
            rtSqAbs = 0; needRoute = 0; p = m; off = 0
            while ((i = index(p, "<route")) > 0) {
                off += i - 1; p = substr(p, i); j = index(p, ">"); if (!j) exit 1
                tag = substr(p, 1, j)
                if (attr(tag, "sink") == spk) {
                    src = attr(tag, "sources")
                    n = split(src, a, /[, \t\n]+/); found = 0
                    for (k = 1; k <= n; k++) if (a[k] == deep) found = 1
                    needRoute = !found
                    if (!match(tag, "[ \t\n]sources[ \t\n]*=[ \t\n]*\"[^\"]*\"")) exit 1
                    rtSqAbs = ms + off + RSTART + RLENGTH - 2
                    break
                }
                off += j; p = substr(p, j + 1)
            }
            if (!rtSqAbs) exit 1
            if (!needProf && !needRoute) exit 2

            # Emit updated doc cleanly (devicePorts always precede routes; guard if reversed).
            if (needProf && needRoute && spkEndAbs >= rtSqAbs) exit 1
            profIns = needProf ? "    <profile name=\"\" format=\"AUDIO_FORMAT_PCM_8_24_BIT\" samplingRates=\"48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\" />\n                " : ""
            if (needProf && needRoute) {
                printf "%s", substr(doc, 1, spkEndAbs - 1) profIns substr(doc, spkEndAbs, rtSqAbs - spkEndAbs) "," deep substr(doc, rtSqAbs)
            } else if (needProf) {
                printf "%s", substr(doc, 1, spkEndAbs - 1) profIns substr(doc, spkEndAbs)
            } else {
                printf "%s", substr(doc, 1, rtSqAbs - 1) "," deep substr(doc, rtSqAbs)
            }
        }' "$1" > "$1.deep"
    rc=$?
    if [ "$rc" = 0 ] && [ -s "$1.deep" ] && $BB grep -qs 'AUDIO_FORMAT_PCM_8_24_BIT' "$1.deep"; then
        cat "$1.deep" > "$1"
        APM_DEEP="Speaker 24-bit deep-buffer route added"
        APM_ADDED=1
    elif [ "$rc" = 2 ]; then
        APM_DEEP=""
    fi
    rm -f "$1.deep"
    return 0
}

# apm_sco <copy>: add AUDIO_DEVICE_OUT_BLUETOOTH_SCO (and _CARKIT) when the
# vendor's plain policy file only declares _SCO_HEADSET.
apm_sco() {
    [ "${ONEOS_GUEST_APM_SCO:-1}" = 1 ] || return 0
    apm_inc=$($BB grep -o 'href="/[^" ]*"' "$1" | $BB sed -e 's/^href="//' -e 's/"$//')
    $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_SCO"' "$1" $apm_inc && return 0
    $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_SCO_HEADSET"' "$1" || return 0
    rm -f "$1.sco"
    if awk '
        function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
        function attr(tag, name,  v, q) {
            if (!match(tag, "[ \t\n]" name "[ \t\n]*=[ \t\n]*\"[^\"]*\"")) return ""
            v = substr(tag, RSTART, RLENGTH); q = index(v, "\"")
            return substr(v, q + 1, length(v) - q - 1)
        }
        function tagwith(m, el, key, val, want,  p, i, j, tag) {
            p = m
            while ((i = index(p, "<" el)) > 0) {
                p = substr(p, i); j = index(p, ">"); if (!j) return ""
                tag = substr(p, 1, j)
                if (attr(tag, key) == val) return attr(tag, want)
                p = substr(p, j + 1)
            }
            return ""
        }
        { doc = doc $0 "\n" }
        END {
            w = doc
            while ((i = index(w, "<!--")) > 0) {
                j = index(substr(w, i), "-->"); if (!j) exit 1
                w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
            }
            if (index(w, "OneOS BT SCO")) exit 1
            if (!match(w, "<module[^>]*[ \t\n]name[ \t\n]*=[ \t\n]*\"primary\"[^>]*>")) exit 1
            ms = RSTART; me = index(substr(w, ms), "</module>"); if (!me) exit 1
            m = substr(w, ms, me - 1)
            if (index(m, "AUDIO_DEVICE_OUT_BLUETOOTH_SCO\"") > 0) exit 1
            hs = tagwith(m, "devicePort", "type", "AUDIO_DEVICE_OUT_BLUETOOTH_SCO_HEADSET", "tagName")
            if (hs == "") exit 1
            src = tagwith(m, "route", "sink", hs, "sources")
            if (src == "") exit 1
            dp = index(m, "</devicePorts>"); rt = index(m, "</routes>")
            if (!dp || rt < dp) exit 1
            DP = ms + dp - 1; RT = ms + rt - 1
            ind = "                "
            ports = "<!-- OneOS BT SCO: add missing SCO output device types -->\n" ind \
                "<devicePort role=\"sink\" tagName=\"OneOS BT SCO\" type=\"AUDIO_DEVICE_OUT_BLUETOOTH_SCO\">\n" \
                ind "    <profile channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\" format=\"AUDIO_FORMAT_PCM_16_BIT\" name=\"\" samplingRates=\"48000\" />\n" \
                ind "</devicePort>\n" ind
            routes = "<route sink=\"OneOS BT SCO\" sources=\"" src "\" type=\"mix\" />\n" ind
            if (index(m, "AUDIO_DEVICE_OUT_BLUETOOTH_SCO_CARKIT\"") == 0) {
                ports = ports "<devicePort role=\"sink\" tagName=\"OneOS BT SCO Car Kit\" type=\"AUDIO_DEVICE_OUT_BLUETOOTH_SCO_CARKIT\">\n" \
                    ind "    <profile channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\" format=\"AUDIO_FORMAT_PCM_16_BIT\" name=\"\" samplingRates=\"48000\" />\n" \
                    ind "</devicePort>\n" "            "
                routes = routes "<route sink=\"OneOS BT SCO Car Kit\" sources=\"" src "\" type=\"mix\" />\n" "            "
            }
            printf "%s", substr(doc, 1, DP - 1) ports substr(doc, DP, RT - DP) routes substr(doc, RT)
        }' "$1" > "$1.sco" && [ "$($BB grep -c 'tagName="OneOS BT SCO' "$1.sco")" -ge 1 ]; then
        cat "$1.sco" > "$1"
        APM_SCO="Bluetooth SCO (0x10/0x40) outputs added on $($BB sed -n 's/.*sink="OneOS BT SCO" sources="\([^"]*\)".*/\1/p' "$1.sco")"
        APM_ADDED=1
    fi
    rm -f "$1.sco"
    return 0
}

# apm_voip <copy>: the VoIP mix ports (voip_rx, voip_tx) that Samsung's plain policy file lacks, on a
# Qualcomm vendor whose own policy file (sku_<sku>_qssi, the one ColorOS and HyperOS read) has them.
# S24 Ultra, Pixel 18 and EvoX (Noah, reports 5c0cc378, cca78516, 460513d0, 7494185e, 79251eb3, 726c5c1f):
# without them a Telegram call's mic (VOICE_COMMUNICATION, source 7) opened as a plain recording
# (flags 0, "InPrimary usecase(22: audio-record)", graph "..._StreamTX_PCM_Record", no echo canceller,
# no noise suppression, no voice gain) and the far end on low-latency/primary: the other side heard a
# quiet voice, loud background and, on the speaker, an echo. One UI (flags 0x20) and ColorOS reading the
# sku file get "audio-record-voip" ("DevicePP_Tx_Voip_ECNS_StreamTX_Voip_Tx") and "audio-playback-voip"
# ("StreamRX_Voip_Rx_..._DevicePP_Rx_Voip_DV"). Profiles as the sku file has them (PCM 16-bit, 8/16/32/48 kHz,
# stereo out, mono in). Outputs on the earpiece, speaker, wired and SCO devices; the mic route from the
# built-in, back, wired and SCO mics.
# 0.5.79 test 4: OFF unless ONEOS_GUEST_APM_VOIP=1. Noah's S24 Ultra on test 2 (fd474297, Pixel 18): every
# Telegram call played on the loudspeaker and could not be moved to the earpiece (the policy engine found
# no device for the call strategy, "getDevicesForStrategyInt no device found for strategy 8", and the
# active communication device stayed the speaker), the echo stayed, and the call still opened
# primary-playback, not the voip port. Back to the image's routing until it is proven on the S24 Ultra.
# 0.5.79 test 4, cause found: on the 7.0-format copy apm_sep (" ", right for samplingRates) also joined the
# route sources, "mmap_no_irq_out voip_rx"; APM::Serializer: 'no source found with name "mmap_no_irq_out
# voip_rx"', "Could not load audio policy ... -22", and audioserver ran on its built-in default (speaker and
# bottom mic only): the loudspeaker calls, no voip port. Route sources and the mic list are comma lists in
# every format. Noah's ColorOS session on the same phone (R3702, 443515f0) shows the target: an Instagram call
# on "audio-playback-voip" / "audio-record-voip", no echo. On again (ONEOS_GUEST_APM_VOIP=0 leaves it out).
apm_voip() {
    [ "${ONEOS_GUEST_APM_VOIP:-1}" = 1 ] || return 0
    APM_VOIP=""
    [ "$(getprop ro.soc.manufacturer)" = QTI ] || return 0
    apm_q=""
    for f in /vendor/etc/audio/sku_*_qssi/audio_policy_configuration.xml; do
        [ -f "$f" ] && $BB grep -qs 'AUDIO_INPUT_FLAG_VOIP_TX' "$f" && $BB grep -qs 'AUDIO_OUTPUT_FLAG_VOIP_RX' "$f" && { apm_q=$f; break; }
    done
    [ -n "$apm_q" ] || return 0
    $BB grep -qs -E 'AUDIO_INPUT_FLAG_VOIP_TX|AUDIO_OUTPUT_FLAG_VOIP_RX|name="voip_(rx|tx)"' "$1" && return 0
    case "$(apm_format "$1")" in 7.*) apm_sep=" " ;; *) apm_sep="," ;; esac
    rm -f "$1.voip"
    if awk -v sep="$apm_sep" '
        function blank(n,  s) { s = ""; while (n-- > 0) s = s " "; return s }
        function attr(tag, name,  v, q) {
            if (!match(tag, "[ \t\n]" name "[ \t\n]*=[ \t\n]*\"[^\"]*\"")) return ""
            v = substr(tag, RSTART, RLENGTH); q = index(v, "\"")
            return substr(v, q + 1, length(v) - q - 1)
        }
        { doc = doc $0 "\n" }
        END {
            w = doc
            while ((i = index(w, "<!--")) > 0) {
                j = index(substr(w, i), "-->"); if (!j) exit 1
                w = substr(w, 1, i - 1) blank(j + 2) substr(w, i + j + 2)
            }
            if (!match(w, "<module[^>]*[ \t\n]name[ \t\n]*=[ \t\n]*\"primary\"[^>]*>")) exit 1
            ms = RSTART; me = index(substr(w, ms), "</module>"); if (!me) exit 1
            m = substr(w, ms, me - 1)
            # Device names by type: the outputs a call can use, the mics a call can use.
            outs["AUDIO_DEVICE_OUT_EARPIECE"]; outs["AUDIO_DEVICE_OUT_SPEAKER"]
            outs["AUDIO_DEVICE_OUT_WIRED_HEADSET"]; outs["AUDIO_DEVICE_OUT_WIRED_HEADPHONE"]
            outs["AUDIO_DEVICE_OUT_BLUETOOTH_SCO"]; outs["AUDIO_DEVICE_OUT_BLUETOOTH_SCO_HEADSET"]
            outs["AUDIO_DEVICE_OUT_BLUETOOTH_SCO_CARKIT"]
            ins["AUDIO_DEVICE_IN_BUILTIN_MIC"]; ins["AUDIO_DEVICE_IN_BACK_MIC"]
            ins["AUDIO_DEVICE_IN_WIRED_HEADSET"]; ins["AUDIO_DEVICE_IN_BLUETOOTH_SCO_HEADSET"]
            p = m; mics = ""
            while ((i = index(p, "<devicePort")) > 0) {
                p = substr(p, i); j = index(p, ">"); if (!j) exit 1
                tag = substr(p, 1, j); t = attr(tag, "type"); n = attr(tag, "tagName")
                if (t in outs) sink[n] = 1
                if (t in ins) mics = mics (mics == "" ? "" : ",") n
                p = substr(p, j + 1)
            }
            if (mics == "") exit 1
            mp = index(m, "</mixPorts>"); rt = index(m, "</routes>")
            if (!mp || !rt || rt < mp) exit 1
            ind = "                "
            ports = "<!-- OneOS VoIP: the sku file'"'"'s voip ports (Qualcomm HAL: audio-playback-voip, audio-record-voip) -->\n" ind \
                "<mixPort name=\"voip_rx\" role=\"source\" flags=\"AUDIO_OUTPUT_FLAG_VOIP_RX\">\n" ind \
                "    <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\" samplingRates=\"8000" sep "16000" sep "32000" sep "48000\" channelMasks=\"AUDIO_CHANNEL_OUT_STEREO\"/>\n" ind \
                "</mixPort>\n" ind \
                "<mixPort name=\"voip_tx\" role=\"sink\" flags=\"AUDIO_INPUT_FLAG_VOIP_TX\">\n" ind \
                "    <profile name=\"\" format=\"AUDIO_FORMAT_PCM_16_BIT\" samplingRates=\"8000" sep "16000" sep "32000" sep "48000\" channelMasks=\"AUDIO_CHANNEL_IN_MONO\"/>\n" ind \
                "</mixPort>\n" "            "
            # voip_rx joins the sources of every route whose sink is one of those outputs.
            out = substr(doc, 1, ms + mp - 2) ports
            rest = substr(doc, ms + mp - 1, rt - mp); rw = substr(w, ms + mp - 1, rt - mp)
            added = 0
            while ((i = index(rw, "<route")) > 0) {
                j = index(substr(rw, i), ">"); if (!j) exit 1
                tag = substr(rw, i, j)
                if ((attr(tag, "sink") in sink) && match(tag, "[ \t\n]sources[ \t\n]*=[ \t\n]*\"[^\"]*\"")) {
                    q = i + RSTART + RLENGTH - 2
                    out = out substr(rest, 1, q - 1) "," "voip_rx"
                    rest = substr(rest, q); rw = substr(rw, q); added++
                    continue
                }
                out = out substr(rest, 1, i + j - 1); rest = substr(rest, i + j); rw = substr(rw, i + j)
            }
            if (!added) exit 1
            out = out rest "<route type=\"mix\" sink=\"voip_tx\" sources=\"" mics "\"/>\n" "            "
            printf "%s", out substr(doc, ms + rt - 1)
        }' "$1" > "$1.voip" && $BB grep -qs 'sink="voip_tx"' "$1.voip"; then
        cat "$1.voip" > "$1"
        APM_VOIP="VoIP ports (voip_rx, voip_tx) added as $apm_q has them"
        APM_ADDED=1
    fi
    rm -f "$1.voip"
    return 0
}

apm_copy() {
    APM_NOTE=""
    APM_USB=""
    APM_DEEP=""
    APM_SCO=""
    APM_VOIP=""
    APM_ADDED=0
    rm -f "$2" "$2.a2dp" "$2.inc" "$2.deep" "$2.sco"
    [ -f "$1" ] || return 1
    $BB sed -e "s#href=\"\([^/\"][^\"]*\)\"#href=\"${1%/*}/\1\"#g" "$1" > "$2" || return 1
    [ -s "$2" ] || return 1
    [ "$3" = 1 ] || return 0
    apm_a2dp "$1" "$2"
    apm_usb "$2"
    apm_speaker_deep_buffer "$2"
    apm_sco "$2"
    apm_voip "$2"
    [ -s "$2" ]
}

# apm_variants <copy> binds the guest's policy copy over the Bluetooth-offload
# variants of the policy file that this phone's vendor ships. AOSP's
# audio_get_audio_policy_config_file() (and Xiaomi's loader) takes
# audio_policy_configuration_le_offload_disabled.xml (or the a2dp_offload_disabled
# / bluetooth_legacy_hal one) before the plain name when the Bluetooth offload
# props ask for it. Newer S24 / S24+ firmware has the LE one in /vendor/etc: it
# is One UI's file, whose volume curves are flat (0 to 0.15 dB: Samsung's HAL
# sets the volume itself), so Nothing OS, LineageOS and HyperOS played at full
# volume at any slider position ("Config source: ..._le_offload_disabled.xml",
# S24+ reports d98f425d, 5d625e0e, 8ca56b25, 61e4af7b), while ColorOS read our
# copy of the plain file and had working curves (134b27b7). Only variants that
# exist are covered; One UI's /vendor is not touched (a bind in the guest's view).
# ONEOS_GUEST_APM_VARIANTS=0 leaves them.
apm_variants() {
    [ "${ONEOS_GUEST_APM_VARIANTS:-1}" = 1 ] && [ -s "$1" ] || return 0
    for v in audio_policy_configuration_le_offload_disabled.xml \
             audio_policy_configuration_a2dp_offload_disabled.xml \
             audio_policy_configuration_bluetooth_legacy_hal.xml; do
        for f in /vendor/etc/$v /vendor/etc/audio/$v; do
            [ -f "$ROOTFS$f" ] && [ ! -L "$ROOTFS$f" ] || continue
            mount | grep -q " $ROOTFS$f " && continue
            if $BB mount --bind "$1" "$ROOTFS$f"; then
                $BB mount -o remount,ro,bind "$ROOTFS$f" 2>/dev/null || true
                echo "Guest audio policy: the same copy on $f (read before the plain file when Bluetooth offload is off)"
            else
                echo "!!! WARNING: guest audio policy: the bind on $f was refused; the guest may read One UI's file there (volume at its maximum)"
            fi
        done
    done
}

# HyperOS: Xiaomi's miui-services.jar (recovery, factory resets, preinstall
# copiers, vold, netd) and apprecovery.proinstaller.jar (installs apps by
# itself), both on the system server class path, guarded like
# oplus-services.jar (patches/miui_guards.py, docs/hyperos.md), and
# miui-wifi-service.jar, whose casts of One UI's Wi-Fi HAL extensions only
# take Xiaomi's (patches/hyperos_hal_ext.py), and miui-telephony-common.jar,
# whose IMS controller works without an IMS phone (patches/hyperos_telephony.py). Bound on the guest's system_ext
# after its overlay above; an image with miui-services.jar starts only with
# both guarded jars in place.
MIUI_FW="$GUEST_SYSTEM_EXT/framework"
if [ -e "$MIUI_FW/miui-services.jar" ] || [ -L "$MIUI_FW/miui-services.jar" ]; then
    for j in miui-services apprecovery.proinstaller miui-wifi-service miui-telephony-common; do
        if [ -f "$STAGE/${j}_patched.jar" ] && [ -f "$MIUI_FW/$j.jar" ] && [ ! -L "$MIUI_FW/$j.jar" ]; then
            $BB umount -l "$MIUI_FW/$j.jar" 2>/dev/null || true
            $BB mount --bind "$STAGE/${j}_patched.jar" "$MIUI_FW/$j.jar"
        fi
        MJ=$(stat -c %d:%i "$MIUI_FW/$j.jar" 2>/dev/null)
        if [ -z "$MJ" ] || [ "$MJ" != "$(stat -c %d:%i "$STAGE/${j}_patched.jar" 2>/dev/null)" ] ||
            ! awk -v n="${j}_patched.jar" '/^#/ { next } $2 == n { f = 1 } END { exit !f }' "$STAGE/guards.txt"; then
            echo "ERROR: the guarded $j.jar is not in place; not starting the guest"
            exit 3
        fi
        echo "Bound ${j}_patched.jar -> $MIUI_FW/$j.jar"
    done
    # framework.jar with AOSP's CameraStatus parcel (patches/hyperos_framework.py):
    # Xiaomi's two extra fields made every status from One UI's cameraserver
    # after the first null, and system_server died in BiometricService.
    HFW="$ROOTFS/system/framework/framework.jar"
    if [ -f "$STAGE/$CAM_FW" ] && [ -f "$HFW" ] && [ ! -L "$HFW" ] && [ ! -L "$ROOTFS/system/framework" ]; then
        $BB umount -l "$HFW" 2>/dev/null || true
        $BB mount --bind "$STAGE/$CAM_FW" "$HFW"
    fi
    MJ=$(stat -c %d:%i "$HFW" 2>/dev/null)
    if [ -z "$MJ" ] || [ "$MJ" != "$(stat -c %d:%i "$STAGE/$CAM_FW" 2>/dev/null)" ] ||
        ! awk -v n="$CAM_FW" '/^#/ { next } $2 == n { f = 1 } END { exit !f }' "$STAGE/guards.txt"; then
        echo "ERROR: HyperOS's framework.jar with One UI's camera status format is not in place; not starting the guest"
        exit 3
    fi
    echo "Bound $CAM_FW -> $HFW"
    # (from vdcoolok's feat/guest-local-pin, ported 11-19)
    # miui-framework.jar: DisplayFeatureManager's no-op instance when the
    # "displayfeature" service is absent (patches/hyperos_displayfeature_stub.py).
    # HyperOS registers that service only with Xiaomi's displayfeature vendor
    # HAL, so on a Samsung vendor getInstance() returned null and the
    # fingerprint-on-display overlay's setScreenEffect() NPE'd SystemUI: the
    # lockscreen crash-looped under the FOD glyph (S25 Ultra, 2026-11-15).
    # Optional: a stage from before the patch keeps the image's jar.
    MDF="$MIUI_FW/miui-framework.jar"
    if [ -f "$STAGE/miui-framework_patched.jar" ] && [ -f "$MDF" ] && [ ! -L "$MDF" ]; then
        $BB umount -l "$MDF" 2>/dev/null || true
        if $BB mount --bind "$STAGE/miui-framework_patched.jar" "$MDF"; then
            echo "Bound miui-framework_patched.jar -> $MDF (DisplayFeatureManager a no-op without Xiaomi's displayfeature service)"
        else
            echo "!!! miui-framework_patched.jar not bound; the FOD overlay may crash SystemUI on the lockscreen"
        fi
    fi
    # The SIM on a HIDL radio (0.4.70; patches/hyperos_hidl_radio.py): Xiaomi's VendorRIL waited for
    # its AIDL radio forever on the MediaTek A07, A16 4G and A17 ("getRadioServiceProxy wait for rild
    # ready", no SIM: 0.4.67 5357ba6a, d946ff36, c3630d06). Sets from r25 carry the jar; older ones
    # keep the image's.
    XOT="$MIUI_FW/xiaomi-opt-telephony.jar"
    if [ -f "$STAGE/xiaomi-opt-telephony_patched.jar" ] && [ -f "$XOT" ] && [ ! -L "$XOT" ]; then
        $BB umount -l "$XOT" 2>/dev/null || true
        if $BB mount --bind "$STAGE/xiaomi-opt-telephony_patched.jar" "$XOT"; then
            echo "Bound xiaomi-opt-telephony_patched.jar -> $XOT (VendorRIL takes a HIDL radio)"
        else
            echo "!!! xiaomi-opt-telephony_patched.jar not bound; a HIDL radio keeps waiting for Xiaomi's AIDL rild"
        fi
    fi
    # Calls and SMS over Samsung IMS (0.4.62). HyperOS's ImsFactory loads
    # Xiaomi's XmImsFactory from xiaomi-opt-ims.jar, and its XmImsManager wants
    # Xiaomi's own IMS service, which a Galaxy does not have: at the first
    # connectionReady it threw "XmImsService is unavailable(106)" (createImsService
    # binder is null), and ImsSmsDispatcher and ImsPhoneCallTracker dropped
    # Samsung's IMS service for the whole session (S23 HyperOS 36e46e14, Jio:
    # IMS REGISTERED with mmtel and smsip, every text went to the radio as
    # IMS_SEND_SMS and came back error 44, calls failed). Without the jar
    # ImsFactory falls back to AOSP's ImsManager by itself ("failed to load ims
    # factory"), which talks to the bound ImsService as on the other systems.
    # Nothing else loads the jar (no app declares the library). An empty file
    # over it for the session; ONEOS_GUEST_XIAOMI_IMS=1 keeps it.
    XIMS="$MIUI_FW/xiaomi-opt-ims.jar"
    if [ "${ONEOS_GUEST_XIAOMI_IMS:-0}" != 1 ] && [ -f "$XIMS" ] && [ ! -L "$XIMS" ]; then
        rm -f "$STAGE/xiaomi-opt-ims.empty"
        : > "$STAGE/xiaomi-opt-ims.empty" && chmod 644 "$STAGE/xiaomi-opt-ims.empty"
        $BB chcon u:object_r:system_file:s0 "$STAGE/xiaomi-opt-ims.empty" 2>/dev/null || true
        $BB umount -l "$XIMS" 2>/dev/null || true
        if $BB mount --bind "$STAGE/xiaomi-opt-ims.empty" "$XIMS" && [ ! -s "$XIMS" ]; then
            echo "Hid xiaomi-opt-ims.jar: HyperOS uses AOSP's ImsManager with Samsung IMS (calls and SMS)"
        else
            echo "!!! could not hide xiaomi-opt-ims.jar; HyperOS's calls and SMS over IMS may fail"
        fi
    fi
    # Xiaomi's SurfaceFlinger with the display mode group read whole
    # (patches/hyperos_sf_group.py): it compared a mode's group with the default
    # mode's low byte, and One UI numbers the groups by panel width on the S23,
    # S24 Ultra and Z Flip5 (1440 against 160): no mode matched and SurfaceFlinger
    # aborted at the first display, a black screen every session there.
    # 0.4.40: and its DolbyRenderer no longer queries Xiaomi's Xring buffer
    # metadata through a mapper the older Samsung vendors never load
    # (patches/hyperos_dolby_mapper.py; S24 Ultra, S23, A57: SIGSEGV at the
    # first GPU-composed frame, with or without the shader pre-warm).
    HSF="$GUEST_SYSTEM_EXT/lib64/libsurfaceflinger.so"
    if [ -f "$STAGE/libsurfaceflinger_patched.so" ] && [ -f "$HSF" ] && [ ! -L "$HSF" ]; then
        chmod 644 "$STAGE/libsurfaceflinger_patched.so"
        $BB chcon u:object_r:system_lib_file:s0 "$STAGE/libsurfaceflinger_patched.so" 2>/dev/null || true
        $BB umount -l "$HSF" 2>/dev/null || true
        $BB mount --bind "$STAGE/libsurfaceflinger_patched.so" "$HSF"
        if [ "$(stat -c %d:%i "$HSF" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/libsurfaceflinger_patched.so")" ]; then
            echo "Bound libsurfaceflinger_patched.so -> $HSF (mode groups read whole)"
        else
            echo "ERROR: HyperOS's SurfaceFlinger with whole mode groups is not in place; not starting the guest"
            exit 3
        fi
    fi
    # HyperOS's audioserver without an audio HAL adapter vendor extension
    # (patches/hyperos_audio_ext.py): only One UI's own audioserver serves one,
    # it is stopped for the session, and HyperOS's waited for it with no time
    # limit. Sound only, so a missing or odd file leaves the image's library.
    HAH="$ROOTFS/system/lib64/libaudiohal@aidl.so"
    if [ -f "$STAGE/libaudiohal_aidl_patched.so" ] && [ -f "$HAH" ] && [ ! -L "$HAH" ] && [ ! -L "$ROOTFS/system/lib64" ]; then
        $BB umount -l "$HAH" 2>/dev/null || true
        $BB mount --bind "$STAGE/libaudiohal_aidl_patched.so" "$HAH" &&
            echo "Bound libaudiohal_aidl_patched.so -> $HAH (no audio HAL adapter vendor extension)"
    fi
    # HyperOS's audio policy file. Xiaomi's AudioPolicyConfig
    # (system/lib64/libaudiopolicycomponents.so, the same code in both policy
    # engines) never asks for AOSP's audio_policy_configuration.xml: with
    # ro.miui.ui.version.code set it looks for a Bluetooth-offload variant
    # (audio_policy_configuration_le_offload_disabled.xml and the like) and then
    # audio_policy_configuration_mi.xml, in /odm/etc, /odm/etc/audio/sku_<sku>,
    # /vendor/etc/audio/sku_<sku>, /vendor/etc/audio, /vendor/etc and
    # /system/etc. Where the audio HAL is AIDL (S25, S26, Z Fold7/8, A36/A56/A57)
    # the policy comes from the HAL and no file is read. On the HIDL ones (S23,
    # S24, Z Fold5/Flip5, Z Fold6/Flip6, A26) no Samsung file has those names, so
    # HyperOS's audioserver fell back to AudioPolicyConfig::setDefault: speaker
    # and bottom mic only, no earpiece, no Bluetooth module, no volume curves.
    # Earbuds connected and the Bluetooth audio bridge started the A2DP session,
    # but AudioService could not make them a sound device ("could not find HW
    # module for device type 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP'", S24 Ultra
    # session 4e9c9333; the same default on S23 and S23 Ultra up to 0.4.55).
    # One UI's own policy file (the _sec or _base one its audioserver loads, with
    # Samsung's bluetooth module) goes into the guest's vendor/etc/audio
    # (vendor/etc where there is none) under Xiaomi's name, through a read-only
    # overlay on a small tmpfs as for Nothing's ringtones: One UI's /vendor is
    # not touched. Relative xi:include hrefs are made absolute, since the copy
    # no longer sits next to the files they name. ONEOS_GUEST_APM_XML=<vendor
    # file> picks the file, ONEOS_GUEST_APM_XML=0 leaves HyperOS's default.
    APM_X="${ONEOS_GUEST_APM_XML:-}"
    APM_A2DP=0
    if [ "$APM_X" != 0 ] && ! "$BB" grep -rqs 'android.hardware.audio.core' /vendor/etc/vintf/; then
        if [ -z "$APM_X" ]; then
            SKU=$(getprop ro.boot.product.vendor.sku)
            # 0.4.63: Qualcomm's SKU file first. HyperOS's parser rejected Samsung's
            # _sec and _base files ("APM::Serializer: deserialize: bad type 00000000",
            # "Could not load audio policy ... -22") and fell back to setDefault, whose
            # streams have a maximum index of 0: every app's volume maths was 0/0 and
            # SystemUI's volume slider crashed on NaN (S23 a8d01e17 and 36e46e14, Flip5
            # fbd248fc). The QCOM file is the format Xiaomi's own derives from, and
            # ColorOS's AOSP parser loads it on the same phones (S23 Ultra 7d694dd5).
            # 0.4.87: without a SKU file (the Exynos phones) Samsung's plain file
            # before its _sec and _base ones. The parser stops at the _sec file's
            # Samsung-only device type AUDIO_DEVICE_IN_2MIC ("bad type", -22) there
            # too: volume stuck at the maximum, no headset, no Bluetooth audio (A35
            # 8aeb6707, A16 5G c9cd977d). The plain file is plain AOSP, the one
            # ColorOS loads on the same phones; apm_copy adds the A2DP outputs it
            # lacks.
            for f in ${SKU:+/vendor/etc/audio/sku_${SKU}_qssi/audio_policy_configuration.xml /vendor/etc/audio/sku_$SKU/audio_policy_configuration.xml} \
                /vendor/etc/audio_policy_configuration.xml \
                /vendor/etc/audio_policy_configuration_sec.xml /vendor/etc/audio_policy_configuration_base.xml; do
                [ -f "$f" ] && { APM_X=$f; break; }
            done
            [ "$APM_X" = /vendor/etc/audio_policy_configuration.xml ] && APM_A2DP=1
        fi
        APM_D=/vendor/etc/audio
        [ -d "$ROOTFS$APM_D" ] || APM_D=/vendor/etc
        APM_OV="$STAGE/hyperos_apm"
        if [ -z "$APM_X" ] || [ ! -f "$APM_X" ]; then
            echo "!!! WARNING: HyperOS audio policy: no vendor policy file; HyperOS keeps its default (speaker only, no Bluetooth audio)"
        elif mount | grep -q " $ROOTFS$APM_D type overlay"; then
            echo "HyperOS audio policy: overlay on $APM_D already there"
        else
            mkdir -p "$APM_OV" && { mount | grep -q " $APM_OV " || $BB mount -t tmpfs -o size=2m,mode=755 tmpfs "$APM_OV"; } &&
                $BB mount --make-private "$APM_OV" 2>/dev/null
            rm -rf "$APM_OV/up" && mkdir -p "$APM_OV/up" &&
                apm_copy "$APM_X" "$APM_OV/up/audio_policy_configuration_mi.xml" $APM_A2DP &&
                chown -R 0:0 "$APM_OV/up" && chmod 755 "$APM_OV/up" && chmod 644 "$APM_OV/up/audio_policy_configuration_mi.xml"
            $BB chcon -R u:object_r:vendor_configs_file:s0 "$APM_OV/up" 2>/dev/null || true
            if [ -s "$APM_OV/up/audio_policy_configuration_mi.xml" ] &&
               $BB mount -t overlay overlay -o "ro,lowerdir=$APM_OV/up:$ROOTFS$APM_D" "$ROOTFS$APM_D"; then
                echo "HyperOS audio policy: $APM_X as $APM_D/audio_policy_configuration_mi.xml (no AIDL audio HAL)${APM_NOTE:+; $APM_NOTE}${APM_USB:+; $APM_USB}${APM_DEEP:+; $APM_DEEP}"
                apm_variants "$APM_OV/up/audio_policy_configuration_mi.xml"
            else
                echo "!!! WARNING: HyperOS audio policy: the overlay on $APM_D was refused; HyperOS keeps its default (speaker only, no Bluetooth audio)"
            fi
        fi
    fi
fi

# The other systems read AOSP's file name: /odm/etc, /vendor/etc/audio/sku_<sku>
# and then /vendor/etc/audio_policy_configuration.xml. Where that last one is
# the file the guest gets and apm_copy has Bluetooth A2DP or USB outputs to
# add to it (see there: Exynos, HIDL audio HAL), the copy is bound over it in
# the guest's vendor, from a small tmpfs as above; One UI's /vendor is not
# touched and a file apm_copy adds nothing to is left alone.
# ONEOS_GUEST_APM_A2DP=0 and ONEOS_GUEST_APM_USB=0 together leave the vendor's
# file; each alone leaves out its own outputs.
GAPM=/vendor/etc/audio_policy_configuration.xml
rm -f "$STAGE/guest_bt_sw" "$STAGE/guest_bt_mod" "$STAGE/oneos_primary_a2dp_sw.xml" "$STAGE/exynos_a2dp_sw_xml"
if [ ! -e "$MIUI_FW/miui-services.jar" ] && [ ! -L "$MIUI_FW/miui-services.jar" ] \
   && { [ "${ONEOS_GUEST_APM_A2DP:-1}" = 1 ] || [ "${ONEOS_GUEST_APM_USB:-1}" = 1 ] || [ "${ONEOS_GUEST_APM_DEEP_BUFFER:-1}" = 1 ]; } \
   && [ -f "$GAPM" ] && [ -f "$ROOTFS$GAPM" ] && [ ! -L "$ROOTFS$GAPM" ] \
   && ! "$BB" grep -rqs 'android.hardware.audio.core' /vendor/etc/vintf/; then
    SKU=$(getprop ro.boot.product.vendor.sku)
    GAPM_OV="$STAGE/guest_apm"
    GAPM_FIRST=""
    for f in /odm/etc/audio_policy_configuration.xml ${SKU:+/vendor/etc/audio/sku_$SKU/audio_policy_configuration.xml}; do
        [ -e "$ROOTFS$f" ] && { GAPM_FIRST=$f; break; }
    done
    if [ -n "$GAPM_FIRST" ]; then
        echo "Guest audio policy: the guest reads $GAPM_FIRST; left alone"
    elif mount | grep -q " $ROOTFS$GAPM "; then
        echo "Guest audio policy: copy on $GAPM already there"
    else
        mkdir -p "$GAPM_OV" && { mount | grep -q " $GAPM_OV " || $BB mount -t tmpfs -o size=2m,mode=755 tmpfs "$GAPM_OV"; } &&
            $BB mount --make-private "$GAPM_OV" 2>/dev/null
        if mount | grep -q " $GAPM_OV " && apm_copy "$GAPM" "$GAPM_OV/audio_policy_configuration.xml" 1; then
            if [ "$APM_ADDED" = 1 ]; then
                # What the copy has more, Bluetooth first, and what a refused bind costs.
                GAPM_SAID=""
                GAPM_LOST=""
                case "$APM_NOTE" in
                    "Bluetooth A2DP outputs added"*)
                        GAPM_SAID="$APM_NOTE"
                        GAPM_LOST="no Bluetooth audio" ;;
                esac
                case "$APM_USB" in
                    "USB outputs added"*|"the vendor's usb module"*)
                        GAPM_SAID="${GAPM_SAID:+$GAPM_SAID; }$APM_USB"
                        GAPM_LOST="${GAPM_LOST:+$GAPM_LOST, }no USB audio" ;;
                esac
                if [ -n "$APM_DEEP" ]; then
                    GAPM_SAID="${GAPM_SAID:+$GAPM_SAID; }$APM_DEEP"
                    GAPM_LOST="${GAPM_LOST:+$GAPM_LOST, }Speaker stays 16-bit primary/fast"
                fi
                if [ -n "$APM_SCO" ]; then
                    GAPM_SAID="${GAPM_SAID:+$GAPM_SAID; }$APM_SCO"
                    GAPM_LOST="${GAPM_LOST:+$GAPM_LOST, }BT SCO calls unavailable"
                fi
                if [ -n "$APM_VOIP" ]; then
                    GAPM_SAID="${GAPM_SAID:+$GAPM_SAID; }$APM_VOIP"
                    GAPM_LOST="${GAPM_LOST:+$GAPM_LOST, }no echo canceller or noise suppression in internet calls"
                fi
                [ -n "$GAPM_SAID" ] || GAPM_SAID="${APM_NOTE}${APM_USB:+; $APM_USB}"
                [ -n "$GAPM_LOST" ] || GAPM_LOST="custom audio routing"
                chown 0:0 "$GAPM_OV/audio_policy_configuration.xml" && chmod 644 "$GAPM_OV/audio_policy_configuration.xml"
                $BB chcon u:object_r:vendor_configs_file:s0 "$GAPM_OV/audio_policy_configuration.xml" 2>/dev/null || true
                if $BB mount --bind "$GAPM_OV/audio_policy_configuration.xml" "$ROOTFS$GAPM"; then
                    $BB mount -o remount,ro,bind "$ROOTFS$GAPM" 2>/dev/null || true
                    echo "Guest audio policy: $GAPM with $GAPM_SAID (no AIDL audio HAL)"
                    apm_variants "$GAPM_OV/audio_policy_configuration.xml"
                    case "$APM_NOTE" in
                        *"vendor's Bluetooth module"*)
                            # Software A2DP for the module's stream on Qualcomm (see apm_a2dp),
                            # and record guest_bt_mod on any SoC so guest_props.sh never overrides
                            # HIDL Exynos (e.g. S24 FE) into AIDL A2DP hardware offload mode.
                            echo module > "$STAGE/guest_bt_mod"
                            if [ "$(getprop ro.soc.manufacturer)" = QTI ] ||
                               { ! $BB grep -rqs -E 'ISehBluetoothAudioProviderFactory|IBluetoothAudioProviderFactory' /vendor/etc/vintf/ &&
                                 $BB grep -rqs 'ISehBluetoothAudioProvidersFactory' /vendor/etc/vintf/; }; then
                                echo module > "$STAGE/guest_bt_sw"
                            fi
                            # ColorOS and OxygenOS (libaudiopolicycomponents) read
                            # /vendor/etc/audio/sku_<sku>_qssi/ before this file: every
                            # S23 ColorOS session loaded sku_kalama_qssi's (Config source
                            # in dumpsys media.audio_policy, e305b2a1 and 30 others) and
                            # opened A2DP on the primary module's DSP path ("Rx device
                            # start failed with status -38"), while the Pixel system read
                            # this copy and played (0e019498). The same copy goes there
                            # too; other systems never read that path.
                            for q in ${SKU:+/vendor/etc/audio/sku_${SKU}_qssi/audio_policy_configuration.xml} \
                                     /vendor/etc/audio/sku_*_qssi/audio_policy_configuration.xml; do
                                [ -f "$ROOTFS$q" ] && [ ! -L "$ROOTFS$q" ] || continue
                                mount | grep -q " $ROOTFS$q " && break
                                if $BB mount --bind "$GAPM_OV/audio_policy_configuration.xml" "$ROOTFS$q"; then
                                    $BB mount -o remount,ro,bind "$ROOTFS$q" 2>/dev/null || true
                                    echo "Guest audio policy: the same copy on $q (ColorOS's and OxygenOS's first choice)"
                                else
                                    echo "!!! WARNING: guest audio policy: the bind on $q was refused; ColorOS and OxygenOS keep it (no Bluetooth audio there)"
                                fi
                                break
                            done ;;
                    esac
                else
                    echo "!!! WARNING: guest audio policy: the bind on $GAPM was refused; the guest keeps the vendor's file ($GAPM_LOST)"
                fi
            else
                echo "Guest audio policy: $GAPM left as it is${APM_NOTE:+: $APM_NOTE}"
            fi
        else
            echo "!!! WARNING: guest audio policy: no copy of $GAPM could be made; the guest keeps the vendor's file"
        fi
    fi
fi

# Exynos AIDL hosts (e.g. Galaxy A56 SM-A566B / s5e8855 with SCSC BT controller,
# Android 17): vendor.audio-hal-aidl loads /vendor/etc/audio_policy_configuration_sec_on_gsi.xml,
# which <xi:include>s both primary_audio_policy_configuration_sec_on_gsi.xml (with
# encodedFormats="AUDIO_FORMAT_AAC AUDIO_FORMAT_SBC" BT A2DP ports) and
# bluetooth_audio_policy_configuration_7_0.xml (PCM BT A2DP ports on IModule/bluetooth).
# ColorOS's QCOM BT stack sends proprietary HCI VSC 0xfc0a on offload start, which Samsung
# SCSC rejects with UNKNOWN_HCI_COMMAND(0x01), stalling waitControlResult for 4 s.
# Staging a primary GSI XML with BT A2DP ports/routes removed lets guest AudioPolicyManager
# route A2DP cleanly through Samsung's native IModule/bluetooth (A2DP_SOFTWARE_ENCODING_DATAPATH),
# matching One UI without offload HCI commands. Host /vendor untouched here; oneos_switch.sh
# bind-mounts during HAL restart and return_to_oneui.sh restores before One UI restarts.
# ONEOS_GUEST_BT_OFFLOAD=1 skips this and keeps hardware offload.
case "$(getprop ro.soc.manufacturer)" in Samsung|S.LSI) _ex_sam=1 ;; *) _ex_sam=0 ;; esac
if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ "$_ex_sam" = 1 ] && [ ! -f "$STAGE/guest_bt_sw" ]; then
    EX_GSI_XML=/vendor/etc/audio_policy_configuration_sec_on_gsi.xml
    EX_PRI_XML=/vendor/etc/primary_audio_policy_configuration_sec_on_gsi.xml
    EX_SW_XML="$STAGE/oneos_primary_a2dp_sw.xml"
    EX_SW_TMP="$STAGE/oneos_primary_a2dp_sw.xml.tmp"
    rm -f "$EX_SW_TMP"
    if [ -f "$EX_GSI_XML" ] && [ -f "$EX_PRI_XML" ] && [ ! -L "$EX_PRI_XML" ]; then
        if $BB awk -v m="$EX_PRI_XML" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
            $BB umount -l "$EX_PRI_XML" 2>/dev/null || true
        fi
        _ex_bt_href=""
        _ex_bt_xml=""
        if $BB grep -qs 'primary_audio_policy_configuration_sec_on_gsi\.xml' "$EX_GSI_XML"; then
            _ex_bt_href=$($BB grep -v '<!--' "$EX_GSI_XML" 2>/dev/null | $BB sed -n 's/.*href[ \t]*=[ \t]*"\([^"]*bluetooth_audio_policy_configuration[^"]*\)".*/\1/p' | head -n 1)
            case "$_ex_bt_href" in
                "") _ex_bt_xml="" ;;
                /*) _ex_bt_xml="$_ex_bt_href" ;;
                *) _ex_bt_xml="/vendor/etc/$_ex_bt_href" ;;
            esac
        fi
        if [ -n "$_ex_bt_xml" ] && [ -f "$_ex_bt_xml" ] &&
           $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP' "$_ex_bt_xml" &&
           $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP' "$EX_PRI_XML" &&
           $BB timeout 3 service check android.hardware.audio.core.IModule/bluetooth 2>/dev/null | $BB grep -q ": found"; then
            if $BB awk '
                BEGIN { state = 0; blk = "" }
                function flush_dp(  tn) {
                    if (blk ~ /AUDIO_DEVICE_OUT_BLUETOOTH_A2DP/) {
                        if (match(blk, /tagName="[^"]*"/)) {
                            tn = substr(blk, RSTART + 9, RLENGTH - 10)
                            drop_sink[tn] = 1
                        }
                    } else {
                        printf "%s", blk
                    }
                    blk = ""; state = 0
                }
                function flush_rt(  sn) {
                    sn = ""
                    if (match(blk, /sink="[^"]*"/)) {
                        sn = substr(blk, RSTART + 6, RLENGTH - 7)
                    }
                    if ((sn != "" && (sn in drop_sink)) || sn ~ /^BT A2DP/) {
                        # Drop BT A2DP route on primary so AudioPolicyManager binds A2DP to IModule/bluetooth.
                    } else {
                        printf "%s", blk
                    }
                    blk = ""; state = 0
                }
                {
                    line = $0 "\n"
                    if (state == 0) {
                        if ($0 ~ /<devicePort([ \t>]|$)/) {
                            blk = line
                            if ($0 ~ /<\/devicePort>/) {
                                flush_dp()
                            } else if ($0 ~ /\/>[ \t\r]*$/ && $0 !~ /<profile/) {
                                flush_dp()
                            } else if ($0 ~ />[ \t\r]*$/) {
                                state = 2
                            } else {
                                state = 1
                            }
                            next
                        }
                        if ($0 ~ /<route([ \t>]|$)/) {
                            blk = line
                            if ($0 ~ /\/>[ \t\r]*$/ || $0 ~ /<\/route>/) {
                                flush_rt()
                            } else {
                                state = 3
                            }
                            next
                        }
                        printf "%s", line
                    } else if (state == 1) {
                        blk = blk line
                        if ($0 ~ /<\/devicePort>/) {
                            flush_dp()
                        } else if ($0 ~ /\/>[ \t\r]*$/ && $0 !~ /<profile/) {
                            flush_dp()
                        } else if ($0 ~ />[ \t\r]*$/) {
                            state = 2
                        }
                    } else if (state == 2) {
                        blk = blk line
                        if ($0 ~ /<\/devicePort>/) {
                            flush_dp()
                        }
                    } else if (state == 3) {
                        blk = blk line
                        if ($0 ~ /\/>[ \t\r]*$/ || $0 ~ /<\/route>/) {
                            flush_rt()
                        }
                    }
                }
                END {
                    if (blk != "") {
                        if (state == 1 || state == 2) flush_dp()
                        else if (state == 3) flush_rt()
                        else printf "%s", blk
                    }
                }
            ' "$EX_PRI_XML" > "$EX_SW_TMP" &&
               [ -s "$EX_SW_TMP" ] &&
               $BB grep -qs '</module>' "$EX_SW_TMP" &&
               $BB grep -qs 'AUDIO_DEVICE_OUT_SPEAKER' "$EX_SW_TMP" &&
               { ! $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_SCO' "$EX_PRI_XML" || $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_SCO' "$EX_SW_TMP"; } &&
               ! $BB grep -qs 'AUDIO_DEVICE_OUT_BLUETOOTH_A2DP' "$EX_SW_TMP" &&
               ! $BB grep -qs 'sink="BT A2DP' "$EX_SW_TMP" &&
               mv -f "$EX_SW_TMP" "$EX_SW_XML" &&
               chmod 644 "$EX_SW_XML"; then
                echo exynos_aidl > "$STAGE/guest_bt_sw"
                echo exynos_aidl > "$STAGE/guest_bt_mod"
                echo "Guest audio policy: staged Exynos AIDL primary A2DP strip -> software A2DP via IModule/bluetooth"
            else
                rm -f "$EX_SW_TMP" "$EX_SW_XML"
                echo "!!! WARNING: guest audio policy: failed to stage A2DP-free copy of $EX_PRI_XML"
            fi
        fi
    fi
fi

# ims-ext-common.jar with a 60 s QtiImsExtConnector bind retry instead of 500 ms
# (patches/qti_ims_ext_backoff.py). The guest skips Qualcomm's ims.apk (it needs
# persist.oplus.qspa.modem=enabled), so in run 34 com.android.phone's main thread
# retried bindService 6 times a second for the whole session.
# ONEOS_GUEST_IMS_EXT_BACKOFF=0 keeps ColorOS's jar.
if [ "${ONEOS_GUEST_IMS_EXT_BACKOFF:-1}" = 1 ] && [ -f "$STAGE/ims-ext-common_patched.jar" ] \
   && [ -f "$GUEST_PRODUCT/framework/ims-ext-common.jar" ]; then
    $BB umount -l "$GUEST_PRODUCT/framework/ims-ext-common.jar" 2>/dev/null || true
    # Read-only: telephony's component factory loads its jars only from read-only file systems
    # (TelephonyComponentFactory.getValidatedPaths, statvfs ST_RDONLY). HyperOS Global lists this jar
    # there; bound read-write from /data it was dropped, and com.android.phone died 114 times in one
    # session (11-19 A36 test: NoClassDefFoundError org.codeaurora.ims.QtiImsExtListenerBaseImpl).
    # A file bind cannot be remounted read-only from here, so the jar is bound from a read-only tmpfs.
    IMSRO="$STAGE/ims_ext_ro"
    mkdir -p "$IMSRO"
    $BB umount -l "$IMSRO" 2>/dev/null || true
    SRC="$STAGE/ims-ext-common_patched.jar"
    # HyperOS only for now: the systems that ran fine with it read-write keep that (untested otherwise).
    # Nothing OS 5 on One UI 8 too (pull request #416): qti-telephony-utils_patched.jar below is read-only as well.
    if { [ -e "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ] || [ -e "$ROOTFS/system/system_ext/framework/miui-services.jar" ] || [ $NT_A16 = 1 ]; } &&
       $BB mount -t tmpfs -o size=8m,mode=755 tmpfs "$IMSRO" &&
       cp "$STAGE/ims-ext-common_patched.jar" "$IMSRO/ims-ext-common.jar" && chmod 644 "$IMSRO/ims-ext-common.jar" &&
       { $BB chcon u:object_r:system_file:s0 "$IMSRO/ims-ext-common.jar" 2>/dev/null || true; } &&
       $BB mount -o remount,ro "$IMSRO"; then
        SRC="$IMSRO/ims-ext-common.jar"
    else
        [ -e "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ] && echo "!!! ims-ext-common_patched.jar: no read-only copy (telephony may drop it); bound from the stage"
    fi
    $BB mount --bind "$SRC" "$GUEST_PRODUCT/framework/ims-ext-common.jar"
    echo "Bound ims-ext-common_patched.jar -> $GUEST_PRODUCT/framework/ims-ext-common.jar ($([ "$SRC" = "$STAGE/ims-ext-common_patched.jar" ] && echo read-write || echo read-only))"
fi

# Nothing OS 5 on One UI 8 (pull request #416, ItsJustJoshDev): qti-telephony-utils.jar with ims-ext-common_patched.jar's
# dex as classes2.dex (set nothing-a-a16's qti-telephony-utils_patched.jar), so TelephonyComponentFactory's class loader
# sees org.codeaurora.ims.QtiImsExtListenerBaseImpl without ims-ext-common.jar on the boot class path. Bound from a
# read-only tmpfs: telephony loads these jars only from read-only file systems (see ims-ext-common above).
# ONEOS_GUEST_QTI_UTILS=0 keeps the image's own jar.
if [ $NT_A16 = 1 ] && [ "${ONEOS_GUEST_QTI_UTILS:-1}" = 1 ] && [ -f "$STAGE/qti-telephony-utils_patched.jar" ] \
   && [ -f "$GUEST_SYSTEM_EXT/framework/qti-telephony-utils.jar" ]; then
    QTIRO="$STAGE/qti_utils_ro"
    mkdir -p "$QTIRO"
    $BB umount -l "$GUEST_SYSTEM_EXT/framework/qti-telephony-utils.jar" 2>/dev/null || true
    $BB umount -l "$QTIRO" 2>/dev/null || true
    if $BB mount -t tmpfs -o size=2m,mode=755 tmpfs "$QTIRO" &&
       cp "$STAGE/qti-telephony-utils_patched.jar" "$QTIRO/qti-telephony-utils.jar" && chmod 644 "$QTIRO/qti-telephony-utils.jar" &&
       { $BB chcon u:object_r:system_file:s0 "$QTIRO/qti-telephony-utils.jar" 2>/dev/null || true; } &&
       $BB mount -o remount,ro "$QTIRO" &&
       $BB mount --bind "$QTIRO/qti-telephony-utils.jar" "$GUEST_SYSTEM_EXT/framework/qti-telephony-utils.jar"; then
        echo "Bound qti-telephony-utils_patched.jar -> $GUEST_SYSTEM_EXT/framework/qti-telephony-utils.jar (read-only)"
    else
        echo "!!! qti-telephony-utils_patched.jar: no read-only copy; the image's own jar stays"
    fi
fi

# nt-telephony-common.jar with extphonelib's dex alongside it as classes2.dex
# (scripts/make-overlays.sh). Nothing loads this one jar in a class loader of
# its own, and a class in it extends com.qti.extphone.ExtPhoneCallbackBase,
# which that loader could not otherwise see: com.android.phone died at every
# start and the guest had no telephony at all ("Emergency calls only", first
# Nothing run). ONEOS_GUEST_NT_TELEPHONY=0 keeps the image's own jar.
if [ "${ONEOS_GUEST_NT_TELEPHONY:-1}" = 1 ] && [ -f "$STAGE/nt-telephony-common_patched.jar" ] \
   && [ -f "$GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar" ]; then
    chmod 644 "$STAGE/nt-telephony-common_patched.jar"
    $BB umount -l "$GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar" 2>/dev/null || true
    $BB mount --bind "$STAGE/nt-telephony-common_patched.jar" "$GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar"
    if [ "$(stat -c %d:%i "$GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar" 2>/dev/null)" = \
         "$(stat -c %d:%i "$STAGE/nt-telephony-common_patched.jar")" ]; then
        echo "Bound nt-telephony-common_patched.jar -> $GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar"
    else
        echo "!!! WARNING: nt-telephony-common_patched.jar is not in place; the guest will have no telephony"
    fi
fi

# Nothing OS's SystemUI with its quick settings panel drawn at the screen's own
# density on a panel of sw600dp and up (scripts/make-overlays.sh,
# patches/nothing_qs_density.py). Nothing lays the panel out as if every screen
# were 420 dp wide: on the Fold's inner panel that is 859 dpi, tiles twice the
# size and the lower half of the panel off the screen (Nothing runs 8 to 10).
# The cover and phones keep Nothing's value. One dex changed, the signing block
# as it was. ONEOS_GUEST_QS_DENSITY=0 keeps the image's own SystemUI.
QS_APK="$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk"
if [ -f "$STAGE/SystemUI_patched.apk" ] && [ -f "$QS_APK" ]; then
    if [ "${ONEOS_GUEST_QS_DENSITY:-1}" = 1 ]; then
        chmod 644 "$STAGE/SystemUI_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/SystemUI_patched.apk" 2>/dev/null || true
        $BB umount -l "$QS_APK" 2>/dev/null || true
        $BB mount --bind "$STAGE/SystemUI_patched.apk" "$QS_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/SystemUI_patched.apk" "$QS_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$QS_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/SystemUI_patched.apk")" ]; then
            echo "Bound SystemUI_patched.apk -> $QS_APK (quick settings at the screen's density from sw600dp)"
        else
            echo "!!! WARNING: SystemUI_patched.apk is not in place; quick settings keep Nothing's own density"
        fi
    else
        echo "Quick settings density patch left out (ONEOS_GUEST_QS_DENSITY=0)"
    fi
fi
# Infinity-X's lock screen draws nothing over the in-display sensor: its SystemUI builds the UDFPS overlay with a
# null animation controller, so the sensor unlocks with no ring to press (vdcoolok's pull request #152, owner
# 11-28: his fix for Infinity-X). SystemUI_glyph.apk is the image's SystemUI (sha256 6a99684e...) with classes2.dex
# replaced (switcher/patches/systemui-guest-glyph): NotificationShadeWindowView adds OneOSGlyphView, a ring placed
# from ro.oneos.fp_glyph (guest_props.sh, this phone's sensor) and shown while the keyguard is locked. Only for an
# Infinity-X image whose SystemUI is that build; ONEOS_GUEST_GLYPH=0 leaves the image's own.
if grep -q '^ro\.infinity\.' "$ROOTFS/system/build.prop" 2>/dev/null && [ -f "$STAGE/SystemUI_glyph.apk" ] && [ -f "$QS_APK" ] &&
   [ ! -f "$STAGE/SystemUI_patched.apk" ]; then
    if [ "${ONEOS_GUEST_GLYPH:-1}" != 1 ]; then
        echo "Infinity-X fingerprint ring left out (ONEOS_GUEST_GLYPH=0)"
    elif [ "$(sha256sum "$QS_APK" 2>/dev/null | cut -c1-64)" != 6a99684e831f9635738189d39667debe0f8b798012fa4eb622a7cb87ad9b1ddf ]; then
        echo "Infinity-X fingerprint ring left out (this image's SystemUI is not the build SystemUI_glyph.apk was made from)"
    else
        chmod 644 "$STAGE/SystemUI_glyph.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/SystemUI_glyph.apk" 2>/dev/null || true
        $BB umount -l "$QS_APK" 2>/dev/null || true
        $BB mount --bind "$STAGE/SystemUI_glyph.apk" "$QS_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/SystemUI_glyph.apk" "$QS_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$QS_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/SystemUI_glyph.apk")" ]; then
            echo "Bound SystemUI_glyph.apk -> $QS_APK (Infinity-X lock screen fingerprint ring)"
        else
            echo "!!! WARNING: SystemUI_glyph.apk is not in place; the Infinity-X lock screen shows no fingerprint ring"
        fi
    fi
fi

# Nothing OS's launcher with more category boxes per row in the app drawer on
# a wide panel (scripts/make-overlays.sh, patches/nothing_launcher_drawer.py):
# two per row on any screen, sized from the width, gave boxes of about
# 1000 x 1100 px on the Fold's inner panel (Nothing run 11). The cover and
# phones keep two. ONEOS_GUEST_LAUNCHER_DRAWER=0 keeps the image's own launcher.
NL_APK="$GUEST_SYSTEM_EXT/priv-app/NothingLauncher3/NothingLauncher3.apk"
if [ -f "$STAGE/NothingLauncher3_patched.apk" ] && [ -f "$NL_APK" ]; then
    if [ "${ONEOS_GUEST_LAUNCHER_DRAWER:-1}" = 1 ]; then
        chmod 644 "$STAGE/NothingLauncher3_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/NothingLauncher3_patched.apk" 2>/dev/null || true
        $BB umount -l "$NL_APK" 2>/dev/null || true
        $BB mount --bind "$STAGE/NothingLauncher3_patched.apk" "$NL_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/NothingLauncher3_patched.apk" "$NL_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$NL_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/NothingLauncher3_patched.apk")" ]; then
            echo "Bound NothingLauncher3_patched.apk -> $NL_APK (drawer category boxes per row from the width)"
        else
            echo "!!! WARNING: NothingLauncher3_patched.apk is not in place; the drawer keeps two boxes per row"
        fi
    else
        echo "Launcher drawer patch left out (ONEOS_GUEST_LAUNCHER_DRAWER=0)"
    fi
fi

# HyperOS's wallpaper app with an unknown effect type allowed (scripts/
# make-overlays.sh, patches/hyperos_miwallpaper_null.py): on a one-panel phone
# it died on every start (0.4.32, Galaxy S25: no wallpaper at all).
# ONEOS_GUEST_MIWALLPAPER_FIX=0 keeps the image's own.
MIWP_APK="$GUEST_PRODUCT/app/MiWallpaper/MiWallpaper.apk"
if [ -f "$STAGE/MiWallpaper_patched.apk" ] && [ -f "$MIWP_APK" ] && [ "${ONEOS_GUEST_MIWALLPAPER_FIX:-1}" = 1 ]; then
    chmod 644 "$STAGE/MiWallpaper_patched.apk"
    $BB umount -l "$MIWP_APK" 2>/dev/null || true
    $BB mount --bind "$STAGE/MiWallpaper_patched.apk" "$MIWP_APK" &&
        $BB mount -o remount,bind,ro "$STAGE/MiWallpaper_patched.apk" "$MIWP_APK" 2>/dev/null
    if [ "$(stat -c %d:%i "$MIWP_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/MiWallpaper_patched.apk")" ]; then
        echo "Bound MiWallpaper_patched.apk -> $MIWP_APK"
    else
        echo "!!! WARNING: MiWallpaper_patched.apk is not in place; the wallpaper app may not start on this phone"
    fi
fi

# Google's face enrolment progress with Samsung's face HAL (scripts/make-overlays.sh,
# patches/pixel_face_enroll_pct.py): the HAL sends no head poses, so Google's ring
# never filled and the screen never said how far it was (A36 Pixel 18, 12-06). Only
# over the very APK it was made from (SettingsGoogle_patched.apk.src_sha256).
# ONEOS_GUEST_FACE_ENROLL_PCT=0 keeps the image's own.
SGP_APK="$GUEST_SYSTEM_EXT/priv-app/SettingsGoogle/SettingsGoogle.apk"
if [ -f "$STAGE/SettingsGoogle_patched.apk" ] && [ -f "$SGP_APK" ] && [ ! -L "$SGP_APK" ] && [ "${ONEOS_GUEST_FACE_ENROLL_PCT:-1}" = 1 ]; then
    $BB umount -l "$SGP_APK" 2>/dev/null || true
    SGP_SUM=$(sha256sum "$SGP_APK" 2>/dev/null | cut -d' ' -f1)
    SGP_SRC=$(cat "$STAGE/SettingsGoogle_patched.apk.src_sha256" 2>/dev/null)
    if [ -z "$SGP_SUM" ] || [ "$SGP_SRC" != "$SGP_SUM" ]; then
        echo "Face enrolment progress: the staged SettingsGoogle_patched.apk was made from another SettingsGoogle.apk (${SGP_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/SettingsGoogle_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/SettingsGoogle_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/SettingsGoogle_patched.apk" "$SGP_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/SettingsGoogle_patched.apk" "$SGP_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$SGP_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/SettingsGoogle_patched.apk")" ]; then
            echo "Bound SettingsGoogle_patched.apk -> $SGP_APK (face enrolment progress)"
        else
            echo "!!! WARNING: SettingsGoogle_patched.apk is not in place; face enrolment shows no progress"
        fi
    fi
fi

# Motorola's face enrolment with Samsung's face HAL (scripts/make-overlays.sh, patches/moto_face_hal_camera.py): Moto's
# Settings opened the front camera for its own preview and cameraserver refused the face HAL as conflicting, so every
# enrolment stopped at once (owner's A36, Hello UI 17, 12-20). Bound before the guest zygote starts: a bind made later in
# another mount namespace never reached Settings (the live test's first try). Only over the very APK it was made from
# (SettingsMoto_patched.apk.src_sha256). ONEOS_GUEST_FACE_HAL_CAMERA=0 keeps the image's own.
SMP_APK="$GUEST_SYSTEM_EXT/priv-app/SettingsMoto/SettingsMoto.apk"
if [ -f "$STAGE/SettingsMoto_patched.apk" ] && [ -f "$SMP_APK" ] && [ ! -L "$SMP_APK" ] && [ "${ONEOS_GUEST_FACE_HAL_CAMERA:-1}" = 1 ]; then
    $BB umount -l "$SMP_APK" 2>/dev/null || true
    SMP_SUM=$(sha256sum "$SMP_APK" 2>/dev/null | cut -d' ' -f1)
    SMP_SRC=$(cat "$STAGE/SettingsMoto_patched.apk.src_sha256" 2>/dev/null)
    if [ -z "$SMP_SUM" ] || [ "$SMP_SRC" != "$SMP_SUM" ]; then
        echo "Moto face enrolment: the staged SettingsMoto_patched.apk was made from another SettingsMoto.apk (${SMP_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/SettingsMoto_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/SettingsMoto_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/SettingsMoto_patched.apk" "$SMP_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/SettingsMoto_patched.apk" "$SMP_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$SMP_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/SettingsMoto_patched.apk")" ]; then
            echo "Bound SettingsMoto_patched.apk -> $SMP_APK (face enrolment: the face HAL owns the camera)"
        else
            echo "!!! WARNING: SettingsMoto_patched.apk is not in place; Moto's face enrolment will fail"
        fi
    fi
fi

# Motorola's SystemUI with two fixes (scripts/make-overlays.sh, patches/moto_systemui.py; owner's A36, Hello UI 17,
# 12-20): the lock screen keeps listening for the fingerprint after a replaced operation's late CANCELED (before, the
# circle and bright spot were gone from the second wake on and a press opened the customise menu), and haptics play
# the Galaxy vibrator's baked effects instead of 10 ms steps it hardly felt. Before the guest zygote starts, only over
# the very APK it was made from (SystemUIMoto_patched.apk.src_sha256). ONEOS_GUEST_MOTO_SYSUI=0 keeps the image's own.
MSU_APK="$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk"
if [ -f "$STAGE/SystemUIMoto_patched.apk" ] && [ -f "$MSU_APK" ] && [ ! -L "$MSU_APK" ] && [ "${ONEOS_GUEST_MOTO_SYSUI:-1}" = 1 ]; then
    $BB umount -l "$MSU_APK" 2>/dev/null || true
    MSU_SUM=$(sha256sum "$MSU_APK" 2>/dev/null | cut -d' ' -f1)
    MSU_SRC=$(cat "$STAGE/SystemUIMoto_patched.apk.src_sha256" 2>/dev/null)
    if [ -z "$MSU_SUM" ] || [ "$MSU_SRC" != "$MSU_SUM" ]; then
        echo "Moto SystemUI: the staged SystemUIMoto_patched.apk was made from another SystemUI.apk (${MSU_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/SystemUIMoto_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/SystemUIMoto_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/SystemUIMoto_patched.apk" "$MSU_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/SystemUIMoto_patched.apk" "$MSU_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$MSU_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/SystemUIMoto_patched.apk")" ]; then
            echo "Bound SystemUIMoto_patched.apk -> $MSU_APK (lock screen fingerprint on every wake, Galaxy haptics)"
        else
            echo "!!! WARNING: SystemUIMoto_patched.apk is not in place; Moto's lock screen fingerprint and haptics stay broken"
        fi
    fi
fi

# Nothing's Settings on a One UI 8 phone (set nothing-a-a16; patches/nothing_settings_a16_connectivity.py): its
# Android 17 connectivity calls (ConnectivitySettingsManager.shouldShowAvoidBadWifiToggle and two more) are not in
# One UI 8's module and Settings crashed again and again (S22 Ultra b6b156cbb098bcfc, 0.5.62). Only over the very APK
# it was made from (NothingSettings_patched.apk.src_sha256).
NSP_APK="$GUEST_SYSTEM_EXT/priv-app/NothingSettings/NothingSettings.apk"
if [ -f "$STAGE/NothingSettings_patched.apk" ] && [ -f "$NSP_APK" ] && [ ! -L "$NSP_APK" ]; then
    $BB umount -l "$NSP_APK" 2>/dev/null || true
    NSP_SUM=$(sha256sum "$NSP_APK" 2>/dev/null | cut -d' ' -f1)
    NSP_SRC=$(cat "$STAGE/NothingSettings_patched.apk.src_sha256" 2>/dev/null)
    if [ -z "$NSP_SUM" ] || [ "$NSP_SRC" != "$NSP_SUM" ]; then
        echo "Nothing Settings: the staged NothingSettings_patched.apk was made from another NothingSettings.apk (${NSP_SRC:-no .src_sha256}); the image's own stays"
    else
        chmod 644 "$STAGE/NothingSettings_patched.apk"
        $BB chcon u:object_r:system_file:s0 "$STAGE/NothingSettings_patched.apk" 2>/dev/null || true
        $BB mount --bind "$STAGE/NothingSettings_patched.apk" "$NSP_APK" &&
            $BB mount -o remount,bind,ro "$STAGE/NothingSettings_patched.apk" "$NSP_APK" 2>/dev/null
        if [ "$(stat -c %d:%i "$NSP_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/NothingSettings_patched.apk")" ]; then
            echo "Bound NothingSettings_patched.apk -> $NSP_APK (One UI 8 connectivity calls guarded)"
        else
            echo "!!! WARNING: NothingSettings_patched.apk is not in place; Settings may crash on this phone"
        fi
    fi
fi

# HyperOS's preinstalled data apps (product/data-app: Weather, Downloads, Game
# Center, WPS, ...) load their native libraries from /data/app-lib/<app>/arm64,
# which Xiaomi's preinstaller fills on a Xiaomi phone's first boot. Its
# installers are stopped in the guest (they took system_server down, 0.4.32),
# so those folders stayed empty: "dlopen failed: library libxldownload.so /
# libmmkv.so not found", Weather's shell with no libweather_app.so (S25 Ultra,
# 0.4.33 report 04857daa). Each app's arm64 libraries are unpacked into the
# guest's own /data (the stage's) when its folder is missing or empty;
# ONEOS_GUEST_DATA_APP_LIBS=0 leaves them out.
if [ -d "$GUEST_PRODUCT/data-app" ] && [ "${ONEOS_GUEST_DATA_APP_LIBS:-1}" = 1 ] && [ -d "$STAGE/data" ] && [ ! -L "$STAGE/data" ]; then
    DAL="$STAGE/data/app-lib"
    if [ -L "$DAL" ]; then
        echo "HyperOS data apps: data/app-lib is a link, not made by OneOS; left alone"
    else
        mkdir -p "$DAL" && chown 1000:1000 "$DAL" && chmod 771 "$DAL"
        DAL_DONE=""; DAL_SAID=""
        for d in "$GUEST_PRODUCT"/data-app/*; do
            n=${d##*/}; a="$d/$n.apk"
            [ -f "$a" ] || continue
            t="$DAL/$n/arm64"
            [ -L "$DAL/$n" ] || [ -L "$t" ] && continue
            [ -n "$(ls -A "$t" 2>/dev/null)" ] && continue
            unzip -l "$a" 2>/dev/null | grep -q " lib/arm64-v8a/[^/]*\.so\$" || continue
            # 0.4.87: said before the first one. The step had no line until its end
            # (S23 HyperOS dd8e9734: the log of a first start stops right before it).
            [ -n "$DAL_SAID" ] || { DAL_SAID=1; echo "HyperOS data apps: unpacking native libraries (first start with these apps)"; }
            mkdir -p "$t" && $BB unzip -o -j -q "$a" 'lib/arm64-v8a/*.so' -d "$t" 2>/dev/null &&
                chown -R 1000:1000 "$DAL/$n" && chmod 755 "$DAL/$n" "$t" && chmod 644 "$t"/*.so &&
                DAL_DONE="$DAL_DONE $n"
        done
        $BB chcon -R u:object_r:apk_data_file:s0 "$DAL" 2>/dev/null || true
        echo "HyperOS data apps: native libraries unpacked for${DAL_DONE:- none (already there)}"
    fi
fi

# Signal bars: OplusSignalSmooth polls GET_SIGNAL_STRENGTH every 20 s with the
# screen on (scripts/make-overlays.sh, patches/guest_signal_poll.py). Run 34:
# Samsung's RIL sent the guest no signal strength indication after boot, so both
# SIMs kept the all-invalid value read right after RADIO_POWER on (no bars).
# ONEOS_GUEST_SIGNAL_POLL=0 keeps ColorOS's jar. Other images: INJ above.
coloros_oplus_telephony_5g_expected() (
    case "$1" in
        1b70a352bbcf2c014c43267be0ec251f7ea9fa64d6c37f25b76939bc8b0af976) echo 039341fa1299f6defeb586d0d255a7530a85c2c2ea7874eedeb50868a02776fb ;;
        *) return 1 ;;
    esac
)
coloros_oplus_telephony_5g_patch() ( # <pinned jar> <temporary JAR>
    case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
        1b70a352bbcf2c014c43267be0ec251f7ea9fa64d6c37f25b76939bc8b0af976)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\241\132\017\067' | $BB dd of="$2" bs=1 seek=14 conv=notrunc 2>/dev/null &&
            printf '\313\226\204\320\015\346\143\130\243\332\340\163\326\224\335\314\106\114\236\253\233\112\034\261' | $BB dd of="$2" bs=1 seek=77 conv=notrunc 2>/dev/null &&
            printf '\022\020\017\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=2474343 conv=notrunc 2>/dev/null &&
            printf '\022\000\017\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=2479001 conv=notrunc 2>/dev/null &&
            printf '\241\132\017\067' | $BB dd of="$2" bs=1 seek=3004608 conv=notrunc 2>/dev/null || return 1
            expected=039341fa1299f6defeb586d0d255a7530a85c2c2ea7874eedeb50868a02776fb
            ;;
        *) return 1 ;;
    esac
    [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
)
# 5G NR capability & carrier gate on 5G Samsung hosts (scripts/coloros-telephony-nr-patch.py):
# Samsung Exynos rild omits NR from GET_RADIO_CAPABILITY even when ril.5g_rf=1;
# ColorOS FiveGDemand/OplusPhoneUtils also ignore oplus_customize_5g_test_version
# and default some SIMs to 4G. ONEOS_GUEST_5G=0 keeps stock behavior.
HOST_5G=0
if [ "${ONEOS_GUEST_5G:-1}" = 1 ]; then
    if [ "$(getprop ril.5g_rf 2>/dev/null)" = 1 ] || [ "$(getprop ril.enabled_5g_rf 2>/dev/null)" = 1 ]; then
        HOST_5G=1
    fi
fi
GUEST_OTC="$GUEST_SYSTEM_EXT/framework/oplus-telephony-common.jar"
OTC_OUT="$STAGE/oneos_oplus_telephony_common_patched.jar"
if [ "${ONEOS_GUEST_SIGNAL_POLL:-1}" = 1 ] && [ -f "$STAGE/oplus-telephony-common_patched.jar" ] && [ -f "$GUEST_OTC" ]; then
    OTC_SRC="$STAGE/oplus-telephony-common_patched.jar"
    OTC_BIND="$OTC_SRC"
    if [ "$HOST_5G" = 1 ] && [ ! -L "$OTC_SRC" ]; then
        OTC_SRC_SHA=$($BB sha256sum "$OTC_SRC" 2>/dev/null | cut -d' ' -f1)
        OTC_EXP_SHA=$(coloros_oplus_telephony_5g_expected "$OTC_SRC_SHA" 2>/dev/null || true)
        if [ -n "$OTC_EXP_SHA" ]; then
            OTC_FRESH=0
            if [ ! -f "$OTC_OUT" ] || [ -L "$OTC_OUT" ] ||
               [ "$($BB sha256sum "$OTC_OUT" 2>/dev/null | cut -d' ' -f1)" != "$OTC_EXP_SHA" ]; then
                rm -f "$OTC_OUT"
                OTC_TMP=$($BB mktemp "$STAGE/.oneos-otc-5g.XXXXXX")
                OTC_OK=0
                if [ -n "$OTC_TMP" ] && coloros_oplus_telephony_5g_patch "$OTC_SRC" "$OTC_TMP"; then
                    OTC_OK=1
                fi
                if [ "$OTC_OK" = 1 ]; then
                    mv -f "$OTC_TMP" "$OTC_OUT" && OTC_FRESH=1
                else
                    [ -z "$OTC_TMP" ] || rm -f "$OTC_TMP"
                fi
            fi
            if [ -f "$OTC_OUT" ] && [ ! -L "$OTC_OUT" ] &&
               [ "$($BB sha256sum "$OTC_OUT" 2>/dev/null | cut -d' ' -f1)" = "$OTC_EXP_SHA" ]; then
                chmod 644 "$OTC_OUT"
                $BB chcon u:object_r:system_file:s0 "$OTC_OUT" 2>/dev/null || true
                if [ "$OTC_FRESH" = 1 ]; then
                    rm -f "$STAGE"/data/dalvik-cache/*/*oplus-telephony-common* \
                          "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*oplus-telephony-common* 2>/dev/null || true
                fi
                OTC_BIND="$OTC_OUT"
            fi
        fi
    else
        rm -f "$OTC_OUT"
    fi
    $BB umount -l "$GUEST_OTC" 2>/dev/null || true
    $BB mount --bind "$OTC_BIND" "$GUEST_OTC"
    if [ "$OTC_BIND" = "$OTC_OUT" ]; then
        echo "Bound oneos_oplus_telephony_common_patched.jar -> $GUEST_OTC (5G carrier gate + 4G default bypass)"
    else
        echo "Bound oplus-telephony-common_patched.jar -> $GUEST_OTC"
    fi
else
    rm -f "$OTC_OUT"
fi
# Play services and the Play Store from One UI's copy (oneos_switch.sh took it
# before One UI stopped), bound over the image's my_product slots, for every
# ColorOS set (switcher/assets/guest_google.sh). Never stops the start: without
# a checked copy the guest starts without it.
STAGE="$STAGE" BB="$BB" /system/bin/sh "$STAGE/guest_google.sh" prepare ||
    echo "!!! guest_google.sh prepare failed; the guest starts without One UI's Play services"
# Galaxy Z Fold8 with the Find N6 set (n6-f8): its SystemUI and guest fixes
# (switcher/assets/fold8_coloros.sh). Does nothing for any other profile or set.
# After the system_ext overlay above: a bind made under system_ext before it is
# hidden by it (0.4.14 on the Z Fold8: SystemUI kept the image's, no fold layout).
STAGE="$STAGE" BB="$BB" /system/bin/sh "$STAGE/fold8_coloros.sh" prepare || exit 3
# Pull request #1's SystemUI reads oneos.unfold_transition for Android's unfold
# reveal (0.4.38). The Z Fold8 Ultra waited 2.0-2.2 s for its inner screen on every
# unfold with it, 0.1-1.0 s without (test3 against test4): off there, on elsewhere
# (the Z Fold8, as pull request #1 tested it). setprop oneos.unfold_transition 1 and
# a SystemUI restart turn it on for a session.
if [ "${ONEOS_PROFILE:-}" = f8u ]; then setprop oneos.unfold_transition 0; else setprop oneos.unfold_transition 1; fi
echo "Unfold reveal: oneos.unfold_transition=$(getprop oneos.unfold_transition)"
STAGE="$STAGE" BB="$BB" /system/bin/sh "$STAGE/fold8_pixel.sh" prepare || exit 3
# ColorOS feature switches the guest needs, added to com.oplus.features_config.xml
# in its system_ext, a feature file it already loads (the my_* feature files are
# only read with CUST_LEVEL_LIST, which OPPO's init sets):
# - multibits_dimming_support: the Settings brightness slider steps through the
#   222..8191 levels one by one instead of 0..255 steps (run 28: jumpy slider).
# - the form factor, ONEOS_GUEST_FORM=fold (default) | tablet | phone. The Find
#   N6 is a ColorOS foldable: with type.fold the launcher follows Android's fold
#   state (Samsung's open state 3 is not in OPPO's folded list 0,1,100,102) and
#   uses its unfolded layout. tablet = run 29 (OPPO's pad grid turned into 6x10
#   cells, 1265 px off screen); phone = run 28 (Recents crashed with scaleX=NaN
#   on swipe home). Never tablet and fold together.
# - feature_unfold_width_small_high, with fold (ONEOS_GUEST_UNFOLD_PORTRAIT=0
#   leaves it out): the Find N6's open panel is landscape at rotation 0, ours is
#   portrait (2256x2504). Without the switch SystemUI's side gesture swaps width
#   and height on a large fold screen (SideGestureConfiguration; run 30 log:
#   SideGesture mScreenWidth = 2504, mScreenHeight = 2256), so the right back
#   zone sat at x 2442..2504, off the 2256 px panel (run 31 diag_90 input.txt,
#   InvalidRegion) and back from the right edge never fired. Only SystemUI's
#   side gesture reads it (not the launcher, framework or services).
# - windowmode.compact, with fold (ONEOS_GUEST_COMPACT_WINDOW=0 leaves it out):
#   the Find N6 has it (my_product/etc/permissions/oplus.feature.android.xml,
#   not read here; run 32 Settings: hasFeature = false). It is all that tells
#   com.oplus.wallpapers it runs on a foldable (f0.w: this framework-res has
#   no config_lidControlsDisplayFold). Without it every page of the app
#   (BaseDefaultDensityActivity.getResources -> o.a) is laid out at a phone
#   density, shortest side = 360dp = 6.27 px/dp, while text stays at 3.0:
#   the 386dp My theme header was 2419 px tall and filled the first screen,
#   the cards had 100 px padding instead of 48 (run 32 all.log: iconCardView
#   632,100-1089,557, the cards only reached at scrollY 2232). In WMS it also
#   turns on OPPO's full compact window mode (compat mode, starting windows,
#   animations); the .lite variant was already on.
# - radio.support_5g (ONEOS_GUEST_5G=0 leaves it out): without it ColorOS
#   telephony picks 4G mode 22 and masks NR out (run 29: LTE only on SIM 2's carrier
#   while One UI showed 5G).
# - radio.support_dual_nr, only with support_5g (ONEOS_GUEST_DUAL_5G=0 leaves
#   it out): the Find N6 is a dual-5G phone (its my_product feature file
#   declares it, its build.prop sets ro.oplus.radio.dual_nr_enabled=true).
#   Without it ColorOS offers and allows 5G only on the mobile-data SIM and
#   puts the other SIM on 4G mode 22. Run 32: SIM 2 switched off and on moved
#   data to SIM 1, so SIM 2's Preferred network type list had only 4G and 3G
#   (OplusExportPreferredNetworkSettings: primarySlotId 0, isSupportDual5g
#   false). With it telephony turns its dual_nr_enabled persist feature on at
#   boot and both SIMs list 5G and default to mode 33, like One UI here
#   (dumpsys isub: user=840583, NR included, on both SIMs).
# - connectivity.region_CN (ONEOS_GUEST_WIFI_CN=0 leaves it out): the Find N6's
#   own /my_region feature file sets it, but my_* files are never read here.
#   The image's WirelessSettings is the domestic build: after Connect it keeps
#   its modal Connecting dialog up until the wifi service sends the sticky
#   android.net.wifi.DISABLE_ALERT_NETWORKS (state COMPLETED), and Back or
#   Cancel on that dialog removes the network it just added. Only
#   OplusWifiConnectionAlert sends it, and OplusWifiInjector creates it only
#   with region_CN. Run 32: connected and validated at 13:14:02, no such
#   broadcast and no OplusWifiConnectionAlert line all session, Back at
#   13:14:12 -> remove by config -> removeNetwork -> disconnected, nothing
#   saved; the dialog left open is the Settings page that could not be left.
#   It also turns on OplusWifi's other CN paths (self-cure, smart assistant).
#   CN images only: my_region/build.prop says ro.oplus.pipeline.region=CN in
#   the Find N6 and Find X9 Ultra CN builds; a global build (the X9U IN) has
#   the export WirelessSettings and keeps its own region.
FEAT="$GUEST_SYSTEM_EXT/etc/permissions/com.oplus.features_config.xml"
$BB umount -l "$FEAT" 2>/dev/null
FORM="${ONEOS_GUEST_FORM:-fold}"
case "$FORM" in fold|tablet|phone) ;; *) echo "WARNING: ONEOS_GUEST_FORM=$FORM unknown, using fold"; FORM=fold ;; esac
if [ -f "$FEAT" ]; then
    ADDED="oplus.software.display.multibits_dimming_support"
    # Screen colour mode (Vivid / Natural / Cinematic) where Samsung's mDNIe can follow it (oneos_switch.sh's bridge).
    [ "${ONEOS_GUEST_COLOR_MODE:-1}" = 1 ] && [ -w /sys/class/mdnie/mdnie/mode ] && ADDED="$ADDED oplus.software.display.colormode_support"
    # Galaxy Z Fold8, Find N6 (pull request #1): Live Alerts, AOD, fold animations,
    # separate wallpapers per panel and haptic sounds, as the Find N6 declares them.
    # 0.4.38: the Z Fold8 Ultra too wherever pull request #1's SystemUI is staged (the
    # global build ships its own AOD app, so no donor is needed for the AOD switch).
    if { [ "${ONEOS_PROFILE:-}" = f8 ] || { [ "${ONEOS_PROFILE:-}" = f8u ] && [ -f "$STAGE/Fold8SystemUI.apk" ]; }; } &&
       grep -q '^  "image": "coloros17-findn6",$' "$STAGE/.oneos_stage"; then
        ADDED="$ADDED oplus.software.support_fluid_entry oplus.software.fluid_replace_ntf"
        ADDED="$ADDED oplus.software.display.aod_support oplus.software.adaptive_smooth_animation"
        ADDED="$ADDED oplus.software.flexible_exchange_animation"
        # Stock Find N6: my_stock/etc/extension/com.oplus.oplus-feature.xml.
        # The container does not load that component's feature catalogue.
        ADDED="$ADDED oplus.software.flexible_freeform.support oplus.software.pocketstudio.support"
        ADDED="$ADDED oplus.software.wallpaper.separate_wallpaper_for_multi_display"
        ADDED="$ADDED oplus.software.audio.haptic_channel_support"
    elif [ "$FORM" = fold ] && grep -q '^  "image": "coloros17-findn6",$' "$STAGE/.oneos_stage"; then
        # The same on every other fold with the Find N6 build (0.4.36: the Z Fold8
        # Ultra, Fold7, Fold6, Fold5), except AOD and haptics, which go with the
        # Fold8 set's donor AOD app and its own tuning.
        ADDED="$ADDED oplus.software.support_fluid_entry oplus.software.fluid_replace_ntf"
        ADDED="$ADDED oplus.software.adaptive_smooth_animation oplus.software.flexible_exchange_animation"
        ADDED="$ADDED oplus.software.flexible_freeform.support oplus.software.pocketstudio.support"
        ADDED="$ADDED oplus.software.wallpaper.separate_wallpaper_for_multi_display"
    fi
    # Every ColorOS image (0.4.36): the UI features its own stock catalogue
    # (my_stock/etc/extension/com.oplus.oplus-feature.xml) declares, which the
    # container does not load: Live Alerts, the smooth and exchange animations,
    # flexible freeform windows, Pocket Studio, separate wallpapers. The Find X9
    # Ultra builds list the first five. Its other entries (memory, swap, binder,
    # preload and boot tuning) expect OPPO's kernel and stay out.
    # ONEOS_GUEST_STOCK_FEATURES=0 leaves them out.
    if [ "${ONEOS_GUEST_STOCK_FEATURES:-1}" = 1 ]; then
        SF=""
        SF_SEEN=0
        for STOCKF in "$ROOTFS/my_stock/etc/extension/com.oplus.oplus-feature.xml" \
                      "$ROOTFS/my_product/etc/extension/com.oplus.oplus-feature.xml"; do
            [ -f "$STOCKF" ] && [ ! -L "$STOCKF" ] || continue
            SF_SEEN=1
            for x in oplus.software.support_fluid_entry oplus.software.fluid_replace_ntf oplus.software.adaptive_smooth_animation \
                     oplus.software.flexible_exchange_animation oplus.software.flexible_freeform.support oplus.software.pocketstudio.support \
                     oplus.software.wallpaper.separate_wallpaper_for_multi_display \
                     oplus.software.starting_window_app_snapshot_support oplus.software.enable_touch_preload \
                     oplus.software.parallel_preload oplus.software.vip_preload oplus.software.next_preload \
                     oplus.velocitytracker.strategy.support oplus.software.binder.thread_pool_expand; do
                grep -qF "name=\"$x\"" "$STOCKF" || continue
                case " $ADDED " in *" $x "*) ;; *) ADDED="$ADDED $x"; SF="$SF ${x#oplus.software.}" ;; esac
            done
        done
        [ "$SF_SEEN" = 1 ] && echo "ColorOS features from the image's stock/product catalogues:${SF:- none new}"
    fi
    # Circle to Search (0.4.38): the global builds switch OPPO's long press on the
    # gesture handle to Google's contextual search with my_product's
    # feature_contextualsearch_navbarhidden*.xml, which the container does not load
    # either (no Circle to Search, F8U test10). Only those files' features.
    CS=""
    for f in "$ROOTFS"/my_product/etc/extension/feature_contextualsearch_*.xml; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        for x in $(sed -n 's/.*<oplus-feature name="\(oplus\.software\.[a-z0-9_.]*\)".*/\1/p' "$f"); do
            case " $ADDED " in *" $x "*) ;; *) ADDED="$ADDED $x"; CS="$CS ${x#oplus.software.}" ;; esac
        done
    done
    [ -z "$CS" ] || echo "ColorOS contextual search features from my_product:$CS"
    # Always-On Display (build 116; owner and reports, 11-11: no AOD in ColorOS on the
    # S24+ and the S25 Ultra). OPPO's framework names its doze service only with
    # oplus.software.display.aod_support (AmbientDisplayConfiguration
    # .ambientDisplayComponent), which a Find or OnePlus phone declares in a my_*
    # catalogue the container does not load. Without it the dream manager has no doze
    # component (dumpsys dreams "getDozeComponent()=null" in every Find X9 Ultra IN and
    # OxygenOS 16 report, on every phone; the Find N6 build on the Z Fold8 Ultra, which
    # gets the switch above, has SystemUI's DozeService there): the guest never dozes
    # and its Settings offer no AOD. Declared where this phone's panel does AOD in One
    # UI (its floating feature, or the panel's low-power node; an LCD phone has
    # neither) and the image has OPPO's AOD app. The Find N6 build keeps its rules
    # above. ONEOS_GUEST_AOD=0 leaves it out.
    # 0.4.98: also the Find N6 build on the Folds without the Fold8 rules (Fold7, Fold6, Fold5: no AOD in
    # their Settings, report 3ef946ef); the Z Fold8 and Fold8 Ultra already have it in ADDED from above.
    AODF=oplus.software.display.aod_support
    if true; then
        case " $ADDED " in *" $AODF "*) ;; *)
            HAOD=""
            if grep -q '<SEC_FLOATING_FEATURE_FRAMEWORK_CONFIG_AOD_ITEM>[^<]' /system/etc/floating_feature.xml 2>/dev/null; then
                HAOD="One UI has AOD here"
            elif { [ "$TAB_S9_FE_HOST" != 1 ] || [ ! -f /system/etc/floating_feature.xml ]; } && [ -e /sys/class/lcd/panel/alpm ]; then
                HAOD="the panel has a low-power mode"
            fi
            AODAPP=""
            APL="$STAGE/data/system/packages.list"
            if [ -f "$APL" ] && [ ! -L "$APL" ] && grep -q '^com\.oplus\.aod ' "$APL"; then
                AODAPP="com.oplus.aod installed"
            else
                for d in "$ROOTFS"/my_*/app/Aod* "$ROOTFS"/my_*/priv-app/Aod* "$GUEST_SYSTEM_EXT"/app/Aod* "$GUEST_SYSTEM_EXT"/priv-app/Aod*; do
                    [ -d "$d" ] && [ ! -L "$d" ] || continue
                    AODAPP="${d#"$ROOTFS"}"; break
                done
                if [ -z "$AODAPP" ]; then
                    for f in "$ROOTFS"/my_*/etc/extension/*.xml; do
                        [ -f "$f" ] && [ ! -L "$f" ] && grep -q "name=\"$AODF\"" "$f" || continue
                        AODAPP="declared in ${f#"$ROOTFS"}"; break
                    done
                fi
            fi
            if [ "${ONEOS_GUEST_AOD:-1}" != 1 ]; then
                echo "ColorOS Always-On Display: left off (ONEOS_GUEST_AOD=${ONEOS_GUEST_AOD:-})"
            elif [ -z "$HAOD" ]; then
                echo "ColorOS Always-On Display: left off (One UI has no AOD on this phone)"
            elif [ -z "$AODAPP" ]; then
                echo "ColorOS Always-On Display: left off (no AOD app in this image)"
            else
                ADDED="$ADDED $AODF"
                echo "ColorOS Always-On Display: on ($HAOD; $AODAPP)"
                # Wallpaper AOD (ColorOS "panoramic AOD", 0.4.97; the Find N6 build has it in
                # fold8_coloros.sh). SystemUI offers it only with the app feature
                # com.oplus.systemui.panoramic_aod.enable and a panel that says so through
                # OPPO's display-panel HAL, which a Galaxy lacks; the set's
                # ColorPanoramicSystemUI.apk takes the panel half as given (One UI shows the
                # wallpaper on AOD on these panels), and oneos_panoramic_aod.sh adds the
                # feature once the guest runs (the UI activator starts it). The feature's
                # value is "boolean:true"; the content tool needs its colon escaped.
                # ONEOS_GUEST_PANORAMIC_AOD=0 leaves both out.
                PSUI="$STAGE/ColorPanoramicSystemUI.apk"
                PAPK="$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk"
                rm -f "$STAGE/data/oneos_panoramic_aod.sh"
                coloros_systemui_fod_move_expected() {
                    case "$1" in
                        1e687ff8046235ab08fed2d74c26827c42e5ea43386c506c42dd9a363da785f6)
                            echo 3815c3c03467499d1aeca909f4769c6c1728c29e362864459e83f2e6a0c6f91c ;;
                        1ac8d5cbce34666ca67fc5ec669fe4fdfe527718c4a25ac8345cab52f4082e8d)
                            echo 063d53b8c71fbb155478f97d437449d9ea9a1026fa784e94a0bed7d0054c9b33 ;;
                        b710adc4ac16c285ef9b36ffc5ee9e36ad8e8a19c2f8de8e827dada02af53db0)
                            echo e40db8e7b5deeb78ccd85837054455cfdb629dcc3df5863186ad0c321b43c8b7 ;;
                        *) return 1 ;;
                    esac
                }
                coloros_systemui_fod_move_patch() ( # <pinned ColorPanoramicSystemUI.apk> <temporary APK>
                    case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
                        1e687ff8046235ab08fed2d74c26827c42e5ea43386c506c42dd9a363da785f6)
                            cp "$1" "$2" &&
                            printf '\256\176\314\215' | $BB dd of="$2" bs=1 seek=2417352 conv=notrunc 2>/dev/null &&
                            printf '\170\270\170\242\115\201\315\055\136\053\221\200\174\230\020\162\055\110\323\367\052\236\264\315' | $BB dd of="$2" bs=1 seek=2417388 conv=notrunc 2>/dev/null &&
                            printf '\025\000\370\075\157\040\227\012\002\000\022\063' | $BB dd of="$2" bs=1 seek=9350308 conv=notrunc 2>/dev/null &&
                            printf '\121\125\273\224' | $BB dd of="$2" bs=1 seek=10317426 conv=notrunc 2>/dev/null &&
                            printf '\156\052\357\153\061\306\115\077\040\313\335\270\223\225\032\370\110\174\053\374\341\010\032\355' | $BB dd of="$2" bs=1 seek=10317468 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=14590516 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=14590940 conv=notrunc 2>/dev/null &&
                            printf '\140\333\050\077' | $BB dd of="$2" bs=1 seek=18528974 conv=notrunc 2>/dev/null &&
                            printf '\000\173\126\161\226\041\063\335\254\355\304\112\325\205\310\274\051\262\306\114\360\357\251\236' | $BB dd of="$2" bs=1 seek=18529012 conv=notrunc 2>/dev/null &&
                            printf '\124\210\061\145\134\205\113\145\022\040\156\040\220\306\010\000\156\020\227\306\010\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26891512 conv=notrunc 2>/dev/null &&
                            printf '\156\020\227\306\004\000\124\100\124\145\024\001\066\000\001\000\022\022\156\060\065\005\020\002\014\000\050\067\000\000' | $BB dd of="$2" bs=1 seek=26892316 conv=notrunc 2>/dev/null &&
                            printf '\023\004\026\000\017\004\070\000\375\377\017\001\000\000\000\000' | $BB dd of="$2" bs=1 seek=26892446 conv=notrunc 2>/dev/null &&
                            printf '\050\072\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26894242 conv=notrunc 2>/dev/null &&
                            printf '\050\026\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26895254 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=27035980 conv=notrunc 2>/dev/null &&
                            printf '\001\044' | $BB dd of="$2" bs=1 seek=27063148 conv=notrunc 2>/dev/null &&
                            printf '\145\025\367\204' | $BB dd of="$2" bs=1 seek=48350978 conv=notrunc 2>/dev/null &&
                            printf '\207\230\067\322\106\135\066\045\264\272\012\337\270\030\170\372\243\341\343\115\145\112\062\130' | $BB dd of="$2" bs=1 seek=48351020 conv=notrunc 2>/dev/null &&
                            printf '\022\360\017\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=50465316 conv=notrunc 2>/dev/null &&
                            printf '\256\176\314\215' | $BB dd of="$2" bs=1 seek=116204852 conv=notrunc 2>/dev/null &&
                            printf '\121\125\273\224' | $BB dd of="$2" bs=1 seek=116204909 conv=notrunc 2>/dev/null &&
                            printf '\140\333\050\077' | $BB dd of="$2" bs=1 seek=116204973 conv=notrunc 2>/dev/null &&
                            printf '\145\025\367\204' | $BB dd of="$2" bs=1 seek=116205217 conv=notrunc 2>/dev/null || return 1
                            expected=3815c3c03467499d1aeca909f4769c6c1728c29e362864459e83f2e6a0c6f91c
                            ;;
                        1ac8d5cbce34666ca67fc5ec669fe4fdfe527718c4a25ac8345cab52f4082e8d)
                            cp "$1" "$2" &&
                            printf '\314\147\375\335' | $BB dd of="$2" bs=1 seek=2417352 conv=notrunc 2>/dev/null &&
                            printf '\173\217\006\177\314\306\057\377\217\261\257\026\114\130\275\212\154\055\332\241\164\114\102\037' | $BB dd of="$2" bs=1 seek=2417388 conv=notrunc 2>/dev/null &&
                            printf '\025\000\370\075\157\040\227\012\002\000\022\063' | $BB dd of="$2" bs=1 seek=9350324 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=9350336 conv=notrunc 2>/dev/null &&
                            printf '\121\125\273\224' | $BB dd of="$2" bs=1 seek=10317466 conv=notrunc 2>/dev/null &&
                            printf '\156\052\357\153\061\306\115\077\040\313\335\270\223\225\032\370\110\174\053\374\341\010\032\355' | $BB dd of="$2" bs=1 seek=10317508 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=14590556 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=14590980 conv=notrunc 2>/dev/null &&
                            printf '\170\315\063\157' | $BB dd of="$2" bs=1 seek=18529014 conv=notrunc 2>/dev/null &&
                            printf '\103\141\330\176\352\357\163\341\012\206\061\276\304\223\123\200\141\327\250\331\236\353\024\111' | $BB dd of="$2" bs=1 seek=18529052 conv=notrunc 2>/dev/null &&
                            printf '\124\210\061\145\134\205\113\145\022\040\156\040\220\306\010\000\156\020\227\306\010\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26891552 conv=notrunc 2>/dev/null &&
                            printf '\156\020\227\306\004\000\124\100\124\145\024\001\066\000\001\000\022\022\156\060\065\005\020\002\014\000\050\067\000\000' | $BB dd of="$2" bs=1 seek=26892356 conv=notrunc 2>/dev/null &&
                            printf '\023\004\026\000\017\004\070\000\375\377\017\001\000\000\000\000' | $BB dd of="$2" bs=1 seek=26892486 conv=notrunc 2>/dev/null &&
                            printf '\050\072\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26894282 conv=notrunc 2>/dev/null &&
                            printf '\050\026\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26895294 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=27036032 conv=notrunc 2>/dev/null &&
                            printf '\001\044' | $BB dd of="$2" bs=1 seek=27063200 conv=notrunc 2>/dev/null &&
                            printf '\145\025\367\204' | $BB dd of="$2" bs=1 seek=48351030 conv=notrunc 2>/dev/null &&
                            printf '\207\230\067\322\106\135\066\045\264\272\012\337\270\030\170\372\243\341\343\115\145\112\062\130' | $BB dd of="$2" bs=1 seek=48351072 conv=notrunc 2>/dev/null &&
                            printf '\022\360\017\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=50465368 conv=notrunc 2>/dev/null &&
                            printf '\314\147\375\335' | $BB dd of="$2" bs=1 seek=116155700 conv=notrunc 2>/dev/null &&
                            printf '\121\125\273\224' | $BB dd of="$2" bs=1 seek=116155757 conv=notrunc 2>/dev/null &&
                            printf '\170\315\063\157' | $BB dd of="$2" bs=1 seek=116155821 conv=notrunc 2>/dev/null &&
                            printf '\145\025\367\204' | $BB dd of="$2" bs=1 seek=116156065 conv=notrunc 2>/dev/null || return 1
                            expected=063d53b8c71fbb155478f97d437449d9ea9a1026fa784e94a0bed7d0054c9b33
                            ;;
                        b710adc4ac16c285ef9b36ffc5ee9e36ad8e8a19c2f8de8e827dada02af53db0)
                            cp "$1" "$2" &&
                            printf '\314\147\375\335' | $BB dd of="$2" bs=1 seek=2417352 conv=notrunc 2>/dev/null &&
                            printf '\173\217\006\177\314\306\057\377\217\261\257\026\114\130\275\212\154\055\332\241\164\114\102\037' | $BB dd of="$2" bs=1 seek=2417388 conv=notrunc 2>/dev/null &&
                            printf '\025\000\370\075\157\040\227\012\002\000\022\063' | $BB dd of="$2" bs=1 seek=9350324 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=9350336 conv=notrunc 2>/dev/null &&
                            printf '\121\125\273\224' | $BB dd of="$2" bs=1 seek=10317466 conv=notrunc 2>/dev/null &&
                            printf '\156\052\357\153\061\306\115\077\040\313\335\270\223\225\032\370\110\174\053\374\341\010\032\355' | $BB dd of="$2" bs=1 seek=10317508 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=14590556 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=14590980 conv=notrunc 2>/dev/null &&
                            printf '\002\316\241\216' | $BB dd of="$2" bs=1 seek=18529014 conv=notrunc 2>/dev/null &&
                            printf '\353\044\325\201\360\152\225\337\027\044\123\302\207\247\174\277\077\337\056\110\024\142\002\377' | $BB dd of="$2" bs=1 seek=18529052 conv=notrunc 2>/dev/null &&
                            printf '\124\210\061\145\134\205\113\145\022\040\156\040\220\306\010\000\156\020\227\306\010\000\016\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26891596 conv=notrunc 2>/dev/null &&
                            printf '\156\020\227\306\004\000\124\100\124\145\024\001\066\000\001\000\022\022\156\060\065\005\020\002\014\000\050\067\000\000' | $BB dd of="$2" bs=1 seek=26892400 conv=notrunc 2>/dev/null &&
                            printf '\023\004\026\000\017\004\070\000\375\377\017\001\000\000\000\000' | $BB dd of="$2" bs=1 seek=26892530 conv=notrunc 2>/dev/null &&
                            printf '\050\072\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26894326 conv=notrunc 2>/dev/null &&
                            printf '\050\026\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=26895338 conv=notrunc 2>/dev/null &&
                            printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=27036076 conv=notrunc 2>/dev/null &&
                            printf '\001\044' | $BB dd of="$2" bs=1 seek=27063296 conv=notrunc 2>/dev/null &&
                            printf '\145\025\367\204' | $BB dd of="$2" bs=1 seek=48351150 conv=notrunc 2>/dev/null &&
                            printf '\207\230\067\322\106\135\066\045\264\272\012\337\270\030\170\372\243\341\343\115\145\112\062\130' | $BB dd of="$2" bs=1 seek=48351192 conv=notrunc 2>/dev/null &&
                            printf '\022\360\017\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=50465488 conv=notrunc 2>/dev/null &&
                            printf '\314\147\375\335' | $BB dd of="$2" bs=1 seek=116155700 conv=notrunc 2>/dev/null &&
                            printf '\121\125\273\224' | $BB dd of="$2" bs=1 seek=116155757 conv=notrunc 2>/dev/null &&
                            printf '\002\316\241\216' | $BB dd of="$2" bs=1 seek=116155821 conv=notrunc 2>/dev/null &&
                            printf '\145\025\367\204' | $BB dd of="$2" bs=1 seek=116156065 conv=notrunc 2>/dev/null || return 1
                            expected=e40db8e7b5deeb78ccd85837054455cfdb629dcc3df5863186ad0c321b43c8b7
                            ;;
                        *) return 1 ;;
                    esac
                    [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
                )
                if [ "${ONEOS_GUEST_PANORAMIC_AOD:-1}" != 1 ]; then
                    echo "ColorOS wallpaper AOD: left out (ONEOS_GUEST_PANORAMIC_AOD=${ONEOS_GUEST_PANORAMIC_AOD:-})"
                elif [ ! -f "$PSUI" ] || [ -L "$PSUI" ] || [ ! -f "$PAPK" ] || [ -L "$PAPK" ]; then
                    echo "ColorOS wallpaper AOD: not in this set"
                else
                    PSUI_BIND="$PSUI"
                    # 0.5.62 (owner: everything from PR #456 for ColorOS): Qualcomm optical-FOD phones too (A36).
                    if [ "${ONEOS_GUEST_FOD_MOVE:-1}" = 1 ]; then
                        PSUI_SRC_SHA=$($BB sha256sum "$PSUI" | cut -d' ' -f1)
                        PSUI_EXP_SHA=$(coloros_systemui_fod_move_expected "$PSUI_SRC_SHA" 2>/dev/null || true)
                        if [ -n "$PSUI_EXP_SHA" ]; then
                            PSUI_OUT="$STAGE/oneos_ColorPanoramicSystemUI_patched.apk"
                            PSUI_FRESH=0
                            if [ ! -f "$PSUI_OUT" ] || [ -L "$PSUI_OUT" ] ||
                               [ "$($BB sha256sum "$PSUI_OUT" 2>/dev/null | cut -d' ' -f1)" != "$PSUI_EXP_SHA" ]; then
                                rm -f "$PSUI_OUT"
                                PSUI_TMP=$($BB mktemp "$STAGE/.oneos-psui-fod.XXXXXX")
                                if [ -n "$PSUI_TMP" ] && coloros_systemui_fod_move_patch "$PSUI" "$PSUI_TMP"; then
                                    mv -f "$PSUI_TMP" "$PSUI_OUT" && PSUI_FRESH=1
                                else
                                    [ -z "$PSUI_TMP" ] || rm -f "$PSUI_TMP"
                                fi
                            fi
                            if [ -f "$PSUI_OUT" ] && [ ! -L "$PSUI_OUT" ]; then
                                PSUI_BIND="$PSUI_OUT"
                                if [ "$PSUI_FRESH" = 1 ]; then
                                    rm -f "$STAGE"/data/dalvik-cache/*/*SystemUI* \
                                          "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*SystemUI* 2>/dev/null || true
                                fi
                                echo "ColorOS SystemUI: off-screen FOD Wake Up Motion (65590/22) & BiometricPrompt icon patch bound"
                            fi
                        fi
                    fi
                    chmod 644 "$PSUI_BIND"
                    $BB chcon u:object_r:system_file:s0 "$PSUI_BIND" 2>/dev/null || true
                    $BB umount -l "$PAPK" 2>/dev/null || true
                    # Pull request #535 (issues #445, #467): every stacked bind an earlier prepare left too
                    # (S23+ 0.5.62 report: two layers on SystemUI.apk, unmounting one still left the
                    # patched APK). At most 8 more, and only while /proc/mounts still lists it.
                    _pun=0
                    while [ $_pun -lt 8 ] && "$BB" grep -qF " $PAPK " /proc/mounts 2>/dev/null; do
                        $BB umount -l "$PAPK" 2>/dev/null || break
                        _pun=$((_pun + 1))
                    done
                    $BB mount --bind "$PSUI_BIND" "$PAPK" &&
                        $BB mount -o remount,bind,ro "$PSUI_BIND" "$PAPK" 2>/dev/null
                    if [ "$(stat -c %d:%i "$PAPK" 2>/dev/null)" = "$(stat -c %d:%i "$PSUI_BIND")" ]; then
                        cat > "$STAGE/data/oneos_panoramic_aod.sh" <<'PANO'
uri=content://com.oplus.customize.coreapp.configmanager.configprovider.AppFeatureProvider/app_feature
f=com.oplus.systemui.panoramic_aod.enable
# Wait briefly for AppFeatureProvider to become queryable at boot.
j=0
while [ $j -lt 15 ]; do
    timeout 5 content query --uri "$uri" --where "featurename='$f'" >/dev/null 2>&1 && break
    j=$((j + 1)); sleep 1
done
if ! timeout 10 content query --uri "$uri" --where "featurename='$f'" 2>/dev/null | grep -q 'parameters=boolean:true'; then
    timeout 10 content delete --uri "$uri" --where "featurename='$f'" >/dev/null 2>&1
    timeout 10 content insert --uri "$uri" --bind "featurename:s:$f" --bind 'parameters:s:boolean\:true' || exit 1
    # SystemUI reads the feature at start. NEVER kill SystemUI while the screen is off:
    # booting SystemUI while screen is off triggers OnScreenFingerprintUiMech's
    # "SystemUI reboot while screen off !!!", latching onDreamingStart=true and racing
    # showUdfpsOverlay into authWhileOff=true so the FP icon stays hidden on every wake.
    if timeout 5 dumpsys power 2>/dev/null | grep -q 'mWakefulness=Awake'; then
        old_p=$(pidof com.android.systemui)
        if [ -n "$old_p" ]; then
            kill -TERM $old_p 2>/dev/null
            w=0; new_p=""
            while [ $w -lt 10 ]; do
                sleep 1; w=$((w + 1))
                new_p=$(pidof com.android.systemui)
                [ -n "$new_p" ] && [ "$new_p" != "$old_p" ] && break
            done
            if [ $w -ge 10 ] && { [ -z "$new_p" ] || [ "$new_p" = "$old_p" ]; }; then
                :
            else
                sleep 2
                s=0
                while [ $s -lt 8 ]; do
                    timeout 5 dumpsys window 2>/dev/null | grep -q 'mStatusBar' && break
                    s=$((s + 1)); sleep 1
                done
            fi
            echo "$(date +%T) screen on: SystemUI restarted for the wallpaper AOD feature ($old_p -> ${new_p:-pending})"
        else
            echo "$(date +%T) wallpaper AOD feature added; SystemUI not running yet"
        fi
    else
        echo "$(date +%T) wallpaper AOD feature added; screen off so SystemUI restart skipped (preserves FP icon)"
    fi
else
    echo "wallpaper AOD feature present"
fi
PANO
                        chmod 644 "$STAGE/data/oneos_panoramic_aod.sh"
                        $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/oneos_panoramic_aod.sh" 2>/dev/null || true
                        echo "ColorOS wallpaper AOD: on (Bound ColorPanoramicSystemUI.apk -> $PAPK)"
                    else
                        echo "!!! WARNING: ColorPanoramicSystemUI.apk is not in place; no wallpaper AOD"
                    fi
                fi
            fi ;;
        esac
    fi
    # Screen refresh rate menu in ColorOS Settings: ColorOS checks
    # oplus.software.display.dynamic_fps_switch (declared in my_product, which the
    # container does not load). Declare it only when One UI exposes >=2 distinct
    # refresh rates on this panel and the guest image itself declares the feature.
    # ONEOS_GUEST_REFRESH_MENU=0 leaves it out.
    find_oplus_feature_decl() {
        for _fd_f in "$ROOTFS"/my_*/etc/extension/*.xml "$ROOTFS"/my_*/etc/permissions/*.xml; do
            [ -f "$_fd_f" ] && [ ! -L "$_fd_f" ] && grep -Fq "name=\"$1\"" "$_fd_f" || continue
            printf '%s\n' "${_fd_f#"$ROOTFS"}"
            return 0
        done
        return 1
    }
    RRF=oplus.software.display.dynamic_fps_switch
    case " $ADDED " in *" $RRF "*) ;; *)
        if [ "${ONEOS_GUEST_REFRESH_MENU:-1}" != 1 ]; then
            echo "ColorOS refresh-rate menu: left off (ONEOS_GUEST_REFRESH_MENU=${ONEOS_GUEST_REFRESH_MENU:-})"
        elif grep -q "name=\"$RRF\"" "$FEAT" 2>/dev/null; then
            echo "ColorOS refresh-rate menu: already declared in $FEAT"
        else
            RR_CNT=$(awk -F'fps=' '{ for (i = 2; i <= NF; i++) { v = int($i + 0.5); if (v >= 30 && v <= 120) r[v] = 1 } } END { c = 0; for (k in r) c++; print c }' "$STAGE/display_host.txt" 2>/dev/null)
            RR_DECL=$(find_oplus_feature_decl "$RRF")
            if [ "${RR_CNT:-0}" -ge 2 ] && [ -n "$RR_DECL" ]; then
                ADDED="$ADDED $RRF"
                echo "ColorOS refresh-rate menu: on (${RR_CNT} panel refresh rates in One UI; declared in $RR_DECL)"
                _rr_extras=""
                [ "${ONEOS_GUEST_REFRESH_AUTO:-1}" = 1 ] &&
                    _rr_extras="$_rr_extras oplus.software.display.refreshrate_default_smart:auto-select"
                [ "${ONEOS_GUEST_SCREENREC_60HZ:-1}" = 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ] &&
                    _rr_extras="$_rr_extras oplus.software.display.multi_device_decrease_refresh_rate:multi-device-60hz"
                for _rr_entry in $_rr_extras; do
                    _rr_feat=${_rr_entry%%:*}
                    _rr_kind=${_rr_entry#*:}
                    case " $ADDED " in *" $_rr_feat "*) continue ;; esac
                    grep -Fq "name=\"$_rr_feat\"" "$FEAT" 2>/dev/null && continue
                    _rr_src=$(find_oplus_feature_decl "$_rr_feat")
                    [ -n "$_rr_src" ] || continue
                    ADDED="$ADDED $_rr_feat"
                    if [ "$_rr_kind" = auto-select ]; then
                        echo "ColorOS refresh-rate auto-select: on (declared in $_rr_src)"
                    else
                        echo "ColorOS multi-device refresh cap: on (non-QTI GPU VirtualDisplay; declared in $_rr_src)"
                    fi
                done
            else
                echo "ColorOS refresh-rate menu: left off (panel rates=${RR_CNT:-0}, image decl=${RR_DECL:-none})"
            fi
        fi ;;
    esac
    OPLUS_HW_RC=0
    if [ "${ONEOS_GUEST_HW_ROUNDCORNER:-1}" = 1 ] && [ "$FORM" != fold ] && [ "$FORM" != tablet ] &&
        [ -f "$STAGE/OneOSRcdCorners.apk" ] && grep -q 'DISPLAY_DECORATION' "$STAGE/display_sf_host.txt" 2>/dev/null; then
        case "$(getprop ro.product.device 2>/dev/null):$(getprop ro.product.model 2>/dev/null)" in
            r12s:*|*:SM-S721*)
                OPLUS_HW_RC=1
                for rcf in oplus.software.display.origin_roundcorner_support oplus.software.display.enable_hardware_roundcorner; do
                    case " $ADDED " in *" $rcf "*) ;; *)
                        grep -q "name=\"$rcf\"" "$FEAT" 2>/dev/null || ADDED="$ADDED $rcf" ;;
                    esac
                done
                echo "ColorOS hardware RCD corners: on (S24 FE 128x128 OneOSRcdCorners.apk + Exynos DISPLAY_DECORATION)" ;;
        esac
    fi
    if [ "${ONEOS_GUEST_OHAPTICS:-1}" = 1 ] && [ "$FORM" != tablet ] &&
        [ -f "$ROOTFS/my_product/etc/vibrator/effect_waveform.xml" ] &&
        grep -q '^#.*OneOSLinearHaptics' "$STAGE/guards.txt" 2>/dev/null &&
        { grep -qE 'COMPOSE_EFFECTS|AMPLITUDE_CONTROL' "$STAGE/vibrator_host.txt" 2>/dev/null ||
            { [ ! -s "$STAGE/vibrator_host.txt" ] && service list 2>/dev/null | grep -q 'android\.hardware\.vibrator\.IVibrator/'; }; }; then
        for ohf in \
            oplus.software.vibrator_lmvibrator \
            oplus.hardware.vibrator_xlinear_type \
            oplus.hardware.vibrator_style_switch \
            oplus.software.vibrator_luxunvibrator \
            oplus.software.vibration_keyboard_convert \
            oplus.software.vibrator_richctap; do
            case " $ADDED " in *" $ohf "*) ;; *)
                grep -q "name=\"$ohf\"" "$FEAT" 2>/dev/null || ADDED="$ADDED $ohf" ;;
            esac
        done
        for wf in \
            oplus.software.vibrator.long_press_home_wave_support \
            oplus.software.vibrator.kill_program_wave_support; do
            if grep -q "name=\"$wf\"" "$ROOTFS"/my_product/etc/extension/*.xml 2>/dev/null; then
                case " $ADDED " in *" $wf "*) ;; *)
                    grep -q "name=\"$wf\"" "$FEAT" 2>/dev/null || ADDED="$ADDED $wf" ;;
                esac
            fi
        done
        echo "ColorOS O-Haptics: on (OneOSLinearHaptics + RichTap AIDL bridge)"
    fi
    case "$FORM" in
        fold) ADDED="$ADDED oplus.hardware.type.fold"
            if [ "${ONEOS_GUEST_UNFOLD_PORTRAIT:-1}" = 1 ]; then
                ADDED="$ADDED oplus.software.feature_unfold_width_small_high"
            fi
            if [ "${ONEOS_GUEST_COMPACT_WINDOW:-1}" = 1 ]; then
                ADDED="$ADDED oplus.software.windowmode.compact"
            fi ;;
        tablet) ADDED="$ADDED oplus.hardware.type.tablet" ;;
    esac
    if [ "${ONEOS_GUEST_5G:-1}" = 1 ]; then
        ADDED="$ADDED oplus.software.radio.support_5g"
        if [ "${ONEOS_GUEST_DUAL_5G:-1}" = 1 ]; then
            ADDED="$ADDED oplus.software.radio.support_dual_nr"
        fi
    fi
    GUEST_REGION=$(sed -n 's/^ro\.oplus\.pipeline\.region=//p' "$ROOTFS/my_region/build.prop" 2>/dev/null | head -n 1)
    if [ "${ONEOS_GUEST_WIFI_CN:-1}" = 1 ] && [ "$GUEST_REGION" = CN ]; then
        ADDED="$ADDED oplus.software.connectivity.region_CN"
    else
        echo "Wi-Fi region_CN switch left out (image region ${GUEST_REGION:-unknown})"
    fi
    # OplusClipboardNotifyManager.shouldShowAccessNotification() suppresses the "pasted from clipboard"
    # toast for system apps (com.oplus.appplatform, com.oplus.metis, SystemUI) and defaults
    # clipboard_show_access_notifications to 0 ONLY when oplus.software.clipboard_notify_enabled is set.
    if [ "${ONEOS_GUEST_CLIPBOARD_NOTIFY:-1}" = 1 ]; then
        case " $ADDED " in
            *" oplus.software.clipboard_notify_enabled "*) ;;
            *) ADDED="$ADDED oplus.software.clipboard_notify_enabled" ;;
        esac
    fi
    # Purge stale India-region Metis clipboard URL-token rule cache downloaded when /my_region
    # previously exposed Pantanal/SmartAnalysis IN endpoints (maps tiktok.com to com.ss.android.ugc.trill,
    # triggering bogus "Install TikTok" Fluid Cloud popups even when Global TikTok is installed).
    METIS_DIR="$STAGE/data/user/0/com.oplus.metis/files"
    if [ -f "$METIS_DIR/ointent_token.json" ] && [ ! -L "$METIS_DIR/ointent_token.json" ] &&
       grep -q 'com\.ss\.android\.ugc\.trill' "$METIS_DIR/ointent_token.json" 2>/dev/null; then
        rm -f "$METIS_DIR/ointent_token.json" "$METIS_DIR/text_intent_config_snapshot.json" 2>/dev/null || true
        echo "ColorOS Metis: cleared stale regional ointent_token.json (trill TikTok Fluid Cloud popup)"
    fi
    # Find X9 Ultra (16 GB RAM) declares aggressive app-preload features (enable_touch_preload,
    # parallel_preload, vip_preload, next_preload). On <=8 GB RAM phones (MemTotal < 11000000 kB,
    # e.g. Galaxy S24 FE at 7.4 GB), PreloadManager spawns background apps on every touch, pinning
    # free RAM under 250 MB and thrashing 3 GB of zram via [kswapd0] at >80% CPU. Keep preload on
    # >=12 GB RAM hosts unless ONEOS_GUEST_PRELOAD=1 forces it on or =0 forces it off.
    HOST_MEM_KB=$(awk '/^MemTotal:/ { print $2; exit }' /proc/meminfo 2>/dev/null)
    DROP_PRELOAD=0
    case "${ONEOS_GUEST_PRELOAD:-auto}" in
        0|false|off) DROP_PRELOAD=1 ;;
        1|true|on) DROP_PRELOAD=0 ;;
        *)
            case "$HOST_MEM_KB" in
                ''|*[!0-9]*) ;;
                *) [ "$HOST_MEM_KB" -lt 11000000 ] && DROP_PRELOAD=1 ;;
            esac ;;
    esac
    if [ "$DROP_PRELOAD" = 1 ]; then
        KEPT_ADDED=""
        DROPPED_PL=""
        for af in $ADDED; do
            case "$af" in
                oplus.software.enable_touch_preload|oplus.software.parallel_preload|oplus.software.vip_preload|oplus.software.next_preload)
                    DROPPED_PL="$DROPPED_PL ${af#oplus.software.}" ;;
                *)
                    KEPT_ADDED="$KEPT_ADDED $af" ;;
            esac
        done
        ADDED="$KEPT_ADDED"
        [ -z "$DROPPED_PL" ] || echo "ColorOS preload features skipped for ${HOST_MEM_KB:-?} kB RAM (prevents kswapd0 zram thrashing):$DROPPED_PL"
    fi
    { grep -v '</oplus-config>' "$FEAT"
      for f in $ADDED; do echo "    <oplus-feature name=\"$f\"/>"; done
      echo '</oplus-config>'; } > "$STAGE/oplus_features_config.xml"
    $BB mount --bind "$STAGE/oplus_features_config.xml" "$FEAT" &&
        echo "Bound ColorOS feature switches (form $FORM): $ADDED"
    # The Theme Store (0.4.42, owner: "no theme store in ColorOS for fold8u build"). The
    # Find N6 global build ships it (com.oplus.themestore, my_stock/priv-app/KeKeThemeSpace),
    # but its product config my_product/etc/config/app_v2.xml disables it
    # (<disable pkg="com.oplus.themestore" priority="7"/>, no layer enables it), so
    # OplusAppConfigManager ignored the package at every boot and it was never installed.
    # A copy without that one line is bound over the file; the rest of OPPO's app
    # config (Pictorial, the browser, Game Center...) stays as the image has it.
    # ONEOS_GUEST_THEME_STORE=0 leaves the file alone.
    if [ "${ONEOS_GUEST_THEME_STORE:-1}" = 1 ]; then
        for f in "$ROOTFS"/my_*/etc/config/app_v2.xml; do
            [ -f "$f" ] && [ ! -L "$f" ] && grep -q '<disable pkg="com.oplus.themestore"' "$f" || continue
            part=${f#"$ROOTFS"/}; part=${part%%/*}
            out="$STAGE/oneos_${part}_app_v2.xml"
            grep -v '<disable pkg="com.oplus.themestore"' "$f" > "$out" && chmod 644 "$out" &&
                $BB mount --bind "$out" "$f" &&
                echo "ColorOS Theme Store: the disable line in /$part/etc/config/app_v2.xml left out"
        done
        # 0.4.47: the store's DeviceChecker reads ro.product.brand, which is the Galaxy's here,
        # and closed with "is a customised app, not compatible with this device" on every
        # phone (owner's Z Fold8 Ultra on the Find N6 build, testers on the Find X9 Ultra
        # builds). The set's KeKeThemeSpace_patched.apk is the image's APK with that check
        # answering yes, and (0.4.48) reporting brand OPPO and model CPH2765 to OPPO's theme server,
        # which sent no themes for samsung (only a search icon; scripts/apk-replace-dex.py on
        # classes4.dex and classes5.dex, OPPO's signing block kept). The
        # Find N6 global and Find X9 Ultra IN builds ship the same APK (SHA-256 below); on any
        # other build the image's own stays. The newer X9U IN OTA (security patch 2026-11-01)
        # ships EXP_17.11.20 (second hash): the patched EXP_17.11.17, a whole OPPO-signed app, is
        # bound over it as well (the newer one's edit sites were not ported).
        TS_APK="$ROOTFS/my_stock/priv-app/KeKeThemeSpace/KeKeThemeSpace.apk"
        TS_ORIGS="496ca751d42793811dfd4bf18bf6f6884e5dfe8909ecf451dff94cecca2cff6a 2dcf27a362ed11cbd5d3c63145da09feddf1f2e09216df7e292183856ef4d283"
        [ -f "$STAGE/KeKeThemeSpace_patched.apk" ] && $BB umount -l "$TS_APK" 2>/dev/null
        TS_HAVE=$(sha256sum "$TS_APK" 2>/dev/null | cut -d' ' -f1)
        if [ -f "$STAGE/KeKeThemeSpace_patched.apk" ] && [ -f "$TS_APK" ] && [ ! -L "$TS_APK" ] &&
           ! case " $TS_ORIGS " in *" $TS_HAVE "*) true ;; *) false ;; esac; then
            echo "ColorOS Theme Store: this image's KeKeThemeSpace.apk is another build; its own stays (brand check on)"
        elif [ -f "$STAGE/KeKeThemeSpace_patched.apk" ] && [ -f "$TS_APK" ] && [ ! -L "$TS_APK" ]; then
            chmod 644 "$STAGE/KeKeThemeSpace_patched.apk"
            $BB chcon u:object_r:system_file:s0 "$STAGE/KeKeThemeSpace_patched.apk" 2>/dev/null || true
            $BB mount --bind "$STAGE/KeKeThemeSpace_patched.apk" "$TS_APK" &&
                $BB mount -o remount,bind,ro "$STAGE/KeKeThemeSpace_patched.apk" "$TS_APK" 2>/dev/null
            if [ "$(stat -c %d:%i "$TS_APK" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/KeKeThemeSpace_patched.apk")" ]; then
                echo "ColorOS Theme Store: KeKeThemeSpace_patched.apk bound (no brand check, OPPO to its server)"
            else
                echo "!!! WARNING: KeKeThemeSpace_patched.apk is not in place; the Theme Store refuses this phone's brand"
            fi
        fi
    fi
    # UniRender off on non-Qualcomm phones (0.4.43): ColorOS draws the launcher through
    # SurfaceFlinger's UniRenderSurface with a buffer usage Samsung's Exynos gralloc refuses
    # ("[S.LSI_GRALLOC] request input size is invalid", "dequeue buffer failed -22", about
    # 120 a second), so the home screen showed no icons (S24 Exynos 2a1eab9c, A56 3efc1847).
    # A copy of the image's switch list with func_switch 0 is bound over it; a cloud copy in
    # the guest's data (a higher version would win) is removed. Qualcomm phones keep it.
    # ONEOS_GUEST_UNIRENDER=1 keeps it everywhere.
    if [ "${ONEOS_GUEST_UNIRENDER:-0}" != 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ]; then
        UR=""
        for f in "$ROOTFS"/my_*/etc/sys_global_uni_render_list.xml "$ROOTFS"/my_*/etc/*/sys_global_uni_render_list.xml; do
            [ -f "$f" ] && [ ! -L "$f" ] && grep -q '<func_switch value="1"' "$f" || continue
            part=${f#"$ROOTFS"/}; part=${part%%/*}
            out="$STAGE/oneos_${part}_uni_render_list.xml"
            sed 's/<func_switch value="1"/<func_switch value="0"/' "$f" > "$out" && chmod 644 "$out" &&
                $BB mount --bind "$out" "$f" && UR="$UR /${f#"$ROOTFS"/}"
        done
        rm -f "$STAGE/data/oplus/os/config/sys_global_uni_render_list.xml" 2>/dev/null
        echo "ColorOS UniRender: off on this $(getprop ro.soc.manufacturer) phone (${UR:+bound over$UR}${UR:-no switch list in the image})"
    fi
    # ColorOS About device Exynos processor entries: DeviceProcessorConfig reads
    # /my_stock/etc/extension/config_processor_com.android.settings.xml and matches
    # ro.product.oplus.cpuinfo (set by guest_props.sh). Without an entry for Samsung Exynos
    # SoCs, Settings logs "getCpuInfo: info from parser: null" and falls back to reading
    # only /sys/devices/system/cpu/ present cores incorrectly ("1 core"). Bind-mount a copy
    # adding Samsung Exynos SoC names and core counts. ONEOS_GUEST_OPLUS_CPU=0 leaves it as is.
    if [ "${ONEOS_GUEST_OPLUS_CPU:-1}" = 1 ]; then
        PCFG="$ROOTFS/my_stock/etc/extension/config_processor_com.android.settings.xml"
        if [ -f "$PCFG" ] && [ ! -L "$PCFG" ]; then
            $BB umount -l "$PCFG" 2>/dev/null || true
            {
                grep -v '</settings_device_processor_config>' "$PCFG"
                cat <<'EXCPU'
    <processor model_name="s5e9945e" name_cn="三星 Exynos 2400e 十核" name_en="Samsung Exynos 2400e Deca-core"/>
    <processor model_name="s5e9945" name_cn="三星 Exynos 2400 十核" name_en="Samsung Exynos 2400 Deca-core"/>
    <processor model_name="s5e9955" name_cn="三星 Exynos 2500 十核" name_en="Samsung Exynos 2500 Deca-core"/>
    <processor model_name="s5e9965" name_cn="三星 Exynos 2600 十核" name_en="Samsung Exynos 2600 Deca-core"/>
    <processor model_name="s5e8855" name_cn="三星 Exynos 1580 八核" name_en="Samsung Exynos 1580 Octa-core"/>
    <processor model_name="s5e8845" name_cn="三星 Exynos 1480 八核" name_en="Samsung Exynos 1480 Octa-core"/>
    <processor model_name="s5e8835" name_cn="三星 Exynos 1380 八核" name_en="Samsung Exynos 1380 Octa-core"/>
    <processor model_name="s5e8825" name_cn="三星 Exynos 1280 八核" name_en="Samsung Exynos 1280 Octa-core"/>
    <processor model_name="s5e9925" name_cn="三星 Exynos 2200 八核" name_en="Samsung Exynos 2200 Octa-core"/>
EXCPU
                grep -q 'model_name="SM8450"' "$PCFG" || echo '    <processor model_name="SM8450" name_cn="骁龙 8 Gen 1 移动平台" name_en="Qualcomm Snapdragon 8 Gen 1"/>'
                grep -q 'model_name="SM8475"' "$PCFG" || echo '    <processor model_name="SM8475" name_cn="骁龙 8+ Gen 1 移动平台" name_en="Qualcomm Snapdragon 8+ Gen 1"/>'
                grep -q 'model_name="SM8550"' "$PCFG" || echo '    <processor model_name="SM8550" name_cn="骁龙 8 Gen 2 移动平台" name_en="Qualcomm Snapdragon 8 Gen 2"/>'
                grep -q 'model_name="SM8650"' "$PCFG" || echo '    <processor model_name="SM8650" name_cn="骁龙 8 Gen 3 移动平台" name_en="Qualcomm Snapdragon 8 Gen 3"/>'
                grep -q 'model_name="SM8750"' "$PCFG" || echo '    <processor model_name="SM8750" name_cn="骁龙 8 至尊版移动平台" name_en="Qualcomm Snapdragon 8 Elite"/>'
                echo '</settings_device_processor_config>'
            } > "$STAGE/oneos_config_processor.xml" &&
                chmod 644 "$STAGE/oneos_config_processor.xml" &&
                { $BB chcon u:object_r:system_file:s0 "$STAGE/oneos_config_processor.xml" 2>/dev/null || true; } &&
                $BB mount --bind "$STAGE/oneos_config_processor.xml" "$PCFG" &&
                echo "ColorOS About device processor config: Exynos entries bound -> ${PCFG#"$ROOTFS"}"
        fi
    fi
    # ColorOS ScreenRecorder 30/60 FPS on non-Qualcomm GPUs (S24 FE Exynos Xclipse 940):
    # Dynamic FPS (0) feeds VirtualDisplay directly into MediaCodec.createInputSurface() and works,
    # whereas fixed 30/60 FPS uses FixedVideoRecorder (Lh6/l;), which gates GPU RenderGLTask (Li6/i;)
    # on Build.MODEL == "PKB110" (h.l()Z) and otherwise uses CPU FixedRenderTask (Lh6/g;: ImageReader
    # -> ByteBuffer.put -> ImageWriter maxImages=1). On Exynos GPU VirtualDisplay (debug.sf.enable_hwc_vds=0),
    # the RGBA_8888 HW_RENDER row stride exceeds ImageWriter's buffer capacity, throwing
    # BufferOverflowException ("fillUpInputImage Error: null") on frame 1, leaking the single
    # ImageWriter slot, and freezing recording at 00:00. Switch h.l()Z to true and fix OPPO's
    # 0x03e8 -> 0x8d65 (GL_TEXTURE_EXTERNAL_OES) typo in Li6/{a,b}. Offsets/CRCs generated by
    # scripts/coloros-screenrecorder-gl-patch.py. ONEOS_GUEST_SR_GL=0 leaves the APK untouched.
    coloros_screenrecorder_gl_patch() ( # <pinned OplusScreenRecorder.apk> <temporary APK>
        case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
            051c3fa2604939f708c33a25330e655dd3f87cdba094c4b7e216c53d5050f6b2)
                cp "$1" "$2" &&
                printf '\345\163\127\035' | $BB dd of="$2" bs=1 seek=6939218 conv=notrunc 2>/dev/null &&
                printf '\031\212\353\230\373\126\155\246\117\154\103\167\002\227\123\326\023\200\325\123\254\274\161\102' | $BB dd of="$2" bs=1 seek=6939260 conv=notrunc 2>/dev/null &&
                printf '\022\020\017\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=7619528 conv=notrunc 2>/dev/null &&
                printf '\024\005\145\215\000\000\161\040\174\001\105\000\022\124\022\106\161\060\203\001\044\006\000\000\000\000' | $BB dd of="$2" bs=1 seek=7735310 conv=notrunc 2>/dev/null &&
                printf '\022\020\043\001\311\003\161\020\172\001\003\000\022\003\161\060\206\001\020\003\104\000\001\003\022\023\024\002\145\215\000\000\161\040\174\001\002\000\023\001\000\050\161\060\220\001\022\005\260\061\161\060\220\001\022\004\260\061\161\060\220\001\022\006\260\061\161\060\220\001\022\006\000\000\017\000' | $BB dd of="$2" bs=1 seek=7735980 conv=notrunc 2>/dev/null &&
                printf '\345\163\127\035' | $BB dd of="$2" bs=1 seek=17322230 conv=notrunc 2>/dev/null || return 1
                expected=862815ea7d735e8d339e0fbe9a2170e80164a0e07714bbfd58a61071b1ad61e8
                ;;
            *) return 1 ;;
        esac
        [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
    )
    for SR_APK in "$ROOTFS/my_stock/priv-app/OplusScreenRecorder/OplusScreenRecorder.apk" \
                  "$ROOTFS/my_stock/app/OplusScreenRecorder/OplusScreenRecorder.apk" \
                  "$ROOTFS/my_product/priv-app/OplusScreenRecorder/OplusScreenRecorder.apk" \
                  "$ROOTFS/product/priv-app/OplusScreenRecorder/OplusScreenRecorder.apk" \
                  "$ROOTFS/system_ext/priv-app/OplusScreenRecorder/OplusScreenRecorder.apk"; do
        [ -f "$SR_APK" ] && [ ! -L "$SR_APK" ] || continue
        $BB umount -l "$SR_APK" 2>/dev/null || true
        if [ "${ONEOS_GUEST_SR_GL:-1}" = 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ]; then
            SR_OUT="$STAGE/oneos_OplusScreenRecorder_patched.apk"
            SR_TMP=$($BB mktemp "$STAGE/.oneos-sr-gl.XXXXXX")
            if [ -n "$SR_TMP" ] && coloros_screenrecorder_gl_patch "$SR_APK" "$SR_TMP"; then
                mv -f "$SR_TMP" "$SR_OUT" &&
                    chmod 644 "$SR_OUT" &&
                    { $BB chcon u:object_r:system_file:s0 "$SR_OUT" 2>/dev/null || true; } &&
                    $BB mount --bind "$SR_OUT" "$SR_APK" &&
                    { $BB mount -o remount,bind,ro "$SR_OUT" "$SR_APK" 2>/dev/null || true; }
                rm -f "$STAGE"/data/dalvik-cache/*/*OplusScreenRecorder* \
                      "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*OplusScreenRecorder* 2>/dev/null || true
                if [ "$(stat -c %d:%i "$SR_APK" 2>/dev/null)" = "$(stat -c %d:%i "$SR_OUT" 2>/dev/null)" ]; then
                    echo "ColorOS ScreenRecorder: RenderGLTask bound for 30/60 FPS on non-QTI GPU -> ${SR_APK#"$ROOTFS"}"
                else
                    echo "!!! WARNING: ColorOS ScreenRecorder: patched APK failed to bind over ${SR_APK#"$ROOTFS"}"
                fi
            else
                [ -z "$SR_TMP" ] || rm -f "$SR_TMP"
                echo "ColorOS ScreenRecorder: ${SR_APK#"$ROOTFS"} is an unrecognized build; keeping stock APK"
            fi
        fi
        break
    done
    # ColorOS Wallpapers online & Mountain ("Sublime Grandeur") Flux themes on Samsung hosts:
    # 1) GetThemeContract.c() & GetWallpaperContract.newRequestHeader() send HTTP `brand` from
    #    DeviceInfoUtilsKt.c() -> Build.BRAND ("SAMSUNG", kept globally for Samsung VoLTE), which
    #    OPPO's CDN (module-dist-*.allawnos.com) rejects (`cats=[]`). Route DeviceInfoUtilsKt.c()
    #    through DeviceInfoUtilsKt.y() (`ro.oplus.image.system_ext.brand` = "oppo"/"oneplus").
    # 2) AppFeatureUtil$isWeatherWallpaperFeature$2 & DeviceInfoUtilsKt.C() gate Mountain Flux
    #    themes locally on `ro.product.first_api_level >= 35` / `>= 36` (34 on S24 FE). Return
    #    Build.VERSION.SDK_INT inside Wallpapers's classes6.dex without touching global
    #    `ro.product.first_api_level`.
    # 3) "Red \"1\" clock style" (`OPlusRedOneActivity` / `oneplus_red_one_enable`): bundled in
    #    Wallpapers (`classes4.dex`, `classes5.dex`, `classes6.dex`), but gated on
    #    `DeviceInfoUtilsKt.T()` (`ro.oplus.image.system_ext.brand == "oneplus"`). Unlock
    #    MoreNewPersonalViewModel.t() (`classes5.dex`) and both SearchIndexProviders (`classes4.dex`
    #    & `classes5.dex`) so Settings -> Wallpapers & style -> More & search show it natively.
    #    Offsets/CRCs generated by scripts/coloros-wallpapers-flux-patch.py.
    #    ONEOS_GUEST_WALLPAPERS_FLUX=0 leaves stock Wallpapers.apk untouched.
    coloros_wallpapers_flux_expected() {
        case "$1" in
            be2c955007dea75d31db5ecac94e6b4d9895b172240b2aa3ff329a6f9aa534d9)
                echo 6a9203d909b94581e762a335fb2f507a46714fcee6c8ff8858d09730c12f5ee5 ;;
            *) return 1 ;;
        esac
    }
    coloros_wallpapers_flux_patch() ( # <pinned Wallpapers.apk> <temporary APK>
        src_sha=$($BB sha256sum "$1" | cut -d' ' -f1)
        case "$src_sha" in
            be2c955007dea75d31db5ecac94e6b4d9895b172240b2aa3ff329a6f9aa534d9)
                cp "$1" "$2" &&
                printf '\364\372\063\163' | $BB dd of="$2" bs=1 seek=25381858 conv=notrunc 2>/dev/null &&
                printf '\134\126\107\163\317\112\005\242\156\341\062\056\233\306\136\263\054\144\175\155\162\301\310\063' | $BB dd of="$2" bs=1 seek=25381900 conv=notrunc 2>/dev/null &&
                printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=29455890 conv=notrunc 2>/dev/null &&
                printf '\000\026\313\346' | $BB dd of="$2" bs=1 seek=31985446 conv=notrunc 2>/dev/null &&
                printf '\231\034\017\257\257\220\067\253\351\224\340\150\344\255\172\073\222\260\206\054\046\024\122\333' | $BB dd of="$2" bs=1 seek=31985488 conv=notrunc 2>/dev/null &&
                printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=33505254 conv=notrunc 2>/dev/null &&
                printf '\050\020\000\000' | $BB dd of="$2" bs=1 seek=33697208 conv=notrunc 2>/dev/null &&
                printf '\260\061\336\017' | $BB dd of="$2" bs=1 seek=38891658 conv=notrunc 2>/dev/null &&
                printf '\214\115\136\246\121\175\152\106\365\005\222\345\063\160\131\063\013\275\263\021\122\043\226\336' | $BB dd of="$2" bs=1 seek=38891700 conv=notrunc 2>/dev/null &&
                printf '\032\001\024\366\140\000\161\000\001\001\000\000\000\000\000\000\161\020\033\216\001\000\014\001\021\001' | $BB dd of="$2" bs=1 seek=42554076 conv=notrunc 2>/dev/null &&
                printf '\161\000\303\145\000\000\014\000\070\000\010\000\161\020\073\351\000\000\012\001\070\001\007\000\007\060\071\000\004\000\032\000\132\351\142\001\100\305\156\040\313\216\020\000\014\000\000\000\000\000\021\000' | $BB dd of="$2" bs=1 seek=42556964 conv=notrunc 2>/dev/null &&
                printf '\142\000\243\175\071\000\020\000\032\000\024\366\140\001\161\000\001\020\000\000\000\000\000\000\161\020\033\216\000\000\014\000\151\000\243\175\142\000\243\175\156\020\015\216\000\000\012\000\017\000' | $BB dd of="$2" bs=1 seek=42578692 conv=notrunc 2>/dev/null &&
                printf '\364\372\063\163' | $BB dd of="$2" bs=1 seek=102334134 conv=notrunc 2>/dev/null &&
                printf '\000\026\313\346' | $BB dd of="$2" bs=1 seek=102334198 conv=notrunc 2>/dev/null &&
                printf '\260\061\336\017' | $BB dd of="$2" bs=1 seek=102334262 conv=notrunc 2>/dev/null || return 1
                expected=6a9203d909b94581e762a335fb2f507a46714fcee6c8ff8858d09730c12f5ee5
                ;;
            *) return 1 ;;
        esac
        [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
    )
    for WP_APK in "$ROOTFS/my_stock/priv-app/Wallpapers/Wallpapers.apk" \
                  "$ROOTFS/my_product/priv-app/Wallpapers/Wallpapers.apk" \
                  "$ROOTFS/system_ext/priv-app/Wallpapers/Wallpapers.apk"; do
        [ -f "$WP_APK" ] && [ ! -L "$WP_APK" ] || continue
        $BB umount -l "$WP_APK" 2>/dev/null || true
        if [ "${ONEOS_GUEST_WALLPAPERS_FLUX:-1}" = 1 ]; then
            WP_OUT="$STAGE/oneos_Wallpapers_patched.apk"
            WP_SRC_SHA=$($BB sha256sum "$WP_APK" | cut -d' ' -f1)
            WP_EXP_SHA=$(coloros_wallpapers_flux_expected "$WP_SRC_SHA" 2>/dev/null || true)
            WP_FRESH=0
            if [ -z "$WP_EXP_SHA" ]; then
                echo "ColorOS Wallpapers: ${WP_APK#"$ROOTFS"} is an unrecognized build; keeping stock APK"
                break
            fi
            if [ ! -f "$WP_OUT" ] || [ -L "$WP_OUT" ] ||
               [ "$($BB sha256sum "$WP_OUT" 2>/dev/null | cut -d' ' -f1)" != "$WP_EXP_SHA" ]; then
                rm -f "$WP_OUT"
                WP_TMP=$($BB mktemp "$STAGE/.oneos-wp-flux.XXXXXX")
                if [ -n "$WP_TMP" ] && coloros_wallpapers_flux_patch "$WP_APK" "$WP_TMP"; then
                    mv -f "$WP_TMP" "$WP_OUT" && WP_FRESH=1
                else
                    [ -z "$WP_TMP" ] || rm -f "$WP_TMP"
                    echo "ColorOS Wallpapers: failed to patch ${WP_APK#"$ROOTFS"}; keeping stock APK"
                    break
                fi
            fi
            chmod 644 "$WP_OUT" &&
                { $BB chcon u:object_r:system_file:s0 "$WP_OUT" 2>/dev/null || true; } &&
                $BB mount --bind "$WP_OUT" "$WP_APK" &&
                { $BB mount -o remount,bind,ro "$WP_OUT" "$WP_APK" 2>/dev/null || true; }
            if [ "$WP_FRESH" = 1 ]; then
                rm -f "$STAGE"/data/dalvik-cache/*/*Wallpapers* \
                      "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*Wallpapers* \
                      "$STAGE"/data/app/*/com.oplus.wallpapers*/oat/*/* 2>/dev/null || true
            fi
            if [ "$(stat -c %d:%i "$WP_APK" 2>/dev/null)" = "$(stat -c %d:%i "$WP_OUT" 2>/dev/null)" ]; then
                echo "ColorOS Wallpapers: online & Mountain Flux themes unlocked (+ Red \"1\" clock) -> ${WP_APK#"$ROOTFS"}"
            else
                echo "!!! WARNING: ColorOS Wallpapers: patched APK failed to bind over ${WP_APK#"$ROOTFS"}"
            fi
        fi
        break
    done
    # ColorOS KeyguardPersonalityClocks Red "1" clock style:
    # OnePlusRedOneSwitchObserver already watches `Settings.System.oneplus_red_one_enable` directly,
    # and DigitalClockColorCoordinator renders the red "1" glass/mask layer natively, but 4 sites
    # in classes.dex / classes2.dex gate them on `Ls5/a;.a:Z` (`system_ext.brand == "oneplus"`).
    # Patch ONLY those 4 sites (keeping OPPO Find X9U clock layouts/fonts/weather intact).
    # Offsets/CRCs generated by scripts/coloros-keyguard-redone-patch.py.
    # ONEOS_GUEST_RED_ONE=0 leaves stock KeyguardPersonalityClocks.apk untouched.
    coloros_keyguard_redone_expected() {
        case "$1" in
            6c2866c3c665ebc227ce6a58fc2dc0ffbe5e5bb6b7b99a3bed3467d61f7804ed)
                echo f1c6f39e446889f611090afc86a95a05316c72efef88604313c15fd1d8fa1a69 ;;
            *) return 1 ;;
        esac
    }
    coloros_keyguard_redone_patch() ( # <pinned KeyguardPersonalityClocks.apk> <temporary APK>
        src_sha=$($BB sha256sum "$1" | cut -d' ' -f1)
        case "$src_sha" in
            6c2866c3c665ebc227ce6a58fc2dc0ffbe5e5bb6b7b99a3bed3467d61f7804ed)
                cp "$1" "$2" &&
                printf '\017\362\364\266' | $BB dd of="$2" bs=1 seek=2317 conv=notrunc 2>/dev/null &&
                printf '\246\135\024\177\144\107\315\270\120\222\054\371\036\202\017\227\212\076\275\356\245\041\003\325' | $BB dd of="$2" bs=1 seek=2360 conv=notrunc 2>/dev/null &&
                printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=339882 conv=notrunc 2>/dev/null &&
                printf '\003\176\065\340' | $BB dd of="$2" bs=1 seek=1062750 conv=notrunc 2>/dev/null &&
                printf '\250\112\167\130\341\003\202\116\027\170\175\374\213\162\201\242\315\364\305\114\307\125\114\164' | $BB dd of="$2" bs=1 seek=1062792 conv=notrunc 2>/dev/null &&
                printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=5327852 conv=notrunc 2>/dev/null &&
                printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=5476850 conv=notrunc 2>/dev/null &&
                printf '\000\000\000\000' | $BB dd of="$2" bs=1 seek=5477256 conv=notrunc 2>/dev/null &&
                printf '\017\362\364\266' | $BB dd of="$2" bs=1 seek=16875701 conv=notrunc 2>/dev/null &&
                printf '\003\176\065\340' | $BB dd of="$2" bs=1 seek=16875766 conv=notrunc 2>/dev/null || return 1
                expected=f1c6f39e446889f611090afc86a95a05316c72efef88604313c15fd1d8fa1a69
                ;;
            *) return 1 ;;
        esac
        [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
    )
    for KPC_APK in "$GUEST_SYSTEM_EXT/app/KeyguardPersonalityClocks/KeyguardPersonalityClocks.apk" \
                   "$ROOTFS/my_stock/app/KeyguardPersonalityClocks/KeyguardPersonalityClocks.apk"; do
        [ -f "$KPC_APK" ] && [ ! -L "$KPC_APK" ] || continue
        $BB umount -l "$KPC_APK" 2>/dev/null || true
        if [ "${ONEOS_GUEST_RED_ONE:-1}" = 1 ]; then
            KPC_OUT="$STAGE/oneos_KeyguardPersonalityClocks_patched.apk"
            KPC_SRC_SHA=$($BB sha256sum "$KPC_APK" | cut -d' ' -f1)
            KPC_EXP_SHA=$(coloros_keyguard_redone_expected "$KPC_SRC_SHA" 2>/dev/null || true)
            KPC_FRESH=0
            if [ -z "$KPC_EXP_SHA" ]; then
                echo "ColorOS KeyguardPersonalityClocks: ${KPC_APK#"$ROOTFS"} is an unrecognized build; keeping stock APK"
                break
            fi
            if [ ! -f "$KPC_OUT" ] || [ -L "$KPC_OUT" ] ||
               [ "$($BB sha256sum "$KPC_OUT" 2>/dev/null | cut -d' ' -f1)" != "$KPC_EXP_SHA" ]; then
                rm -f "$KPC_OUT"
                KPC_TMP=$($BB mktemp "$STAGE/.oneos-kpc-redone.XXXXXX")
                if [ -n "$KPC_TMP" ] && coloros_keyguard_redone_patch "$KPC_APK" "$KPC_TMP"; then
                    mv -f "$KPC_TMP" "$KPC_OUT" && KPC_FRESH=1
                else
                    [ -z "$KPC_TMP" ] || rm -f "$KPC_TMP"
                    echo "ColorOS KeyguardPersonalityClocks: failed to patch ${KPC_APK#"$ROOTFS"}; keeping stock APK"
                    break
                fi
            fi
            chmod 644 "$KPC_OUT" &&
                { $BB chcon u:object_r:system_file:s0 "$KPC_OUT" 2>/dev/null || true; } &&
                $BB mount --bind "$KPC_OUT" "$KPC_APK" &&
                { $BB mount -o remount,bind,ro "$KPC_OUT" "$KPC_APK" 2>/dev/null || true; }
            if [ "$KPC_FRESH" = 1 ]; then
                rm -f "$STAGE"/data/dalvik-cache/*/*KeyguardPersonalityClocks* \
                      "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*KeyguardPersonalityClocks* \
                      "$STAGE"/data/app/*/*KeyguardPersonalityClocks*/oat/*/* 2>/dev/null || true
            fi
            if [ "$(stat -c %d:%i "$KPC_APK" 2>/dev/null)" = "$(stat -c %d:%i "$KPC_OUT" 2>/dev/null)" ]; then
                echo "ColorOS KeyguardPersonalityClocks: Red \"1\" clock style unlocked -> ${KPC_APK#"$ROOTFS"}"
            else
                echo "!!! WARNING: ColorOS KeyguardPersonalityClocks: patched APK failed to bind over ${KPC_APK#"$ROOTFS"}"
            fi
        fi
        break
    done
    coloros_settings_face_expected() {
        case "$1" in
            ff9baef85faf02702e59685ebf91c106362b553a84c12f6522c8701c8fd42fb8)
                echo 0a6c0344617b2445cd98e75ac3045ca3d906147f46b04ac0d1bc4385e43abd00 ;;
            *) return 1 ;;
        esac
    }
    coloros_settings_face_patch() ( # <pinned Settings.apk> <temporary APK>
        case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
            ff9baef85faf02702e59685ebf91c106362b553a84c12f6522c8701c8fd42fb8)
                cp "$1" "$2" &&
                printf '\113\310\072\376' | $BB dd of="$2" bs=1 seek=18471786 conv=notrunc 2>/dev/null &&
                printf '\247\260\356\112\100\333\174\327\170\204\146\223\173\137\305\014\321\060\260\373\106\253\020\375' | $BB dd of="$2" bs=1 seek=18471832 conv=notrunc 2>/dev/null &&
                printf '\023\001\200\002\023\002\340\001\162\060\277\010\020\002' | $BB dd of="$2" bs=1 seek=21510264 conv=notrunc 2>/dev/null &&
                printf '\124\141\346\060\070\001\035\000\024\002\253\252\252\077\156\040\230\011\041\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=21519900 conv=notrunc 2>/dev/null &&
                printf '\113\310\072\376' | $BB dd of="$2" bs=1 seek=280193429 conv=notrunc 2>/dev/null || return 1
                expected=0a6c0344617b2445cd98e75ac3045ca3d906147f46b04ac0d1bc4385e43abd00
                ;;
            *) return 1 ;;
        esac
        [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
    )
    ST_APK="$GUEST_SYSTEM_EXT/priv-app/Settings/Settings.apk"
    if [ -f "$ST_APK" ] && [ ! -L "$ST_APK" ]; then
        $BB umount -l "$ST_APK" 2>/dev/null || true
        # 0.5.62: the squished Face ID enrolment preview is a Samsung camera HAL aspect, Qualcomm hosts too.
        if [ "${ONEOS_GUEST_FACE_PREVIEW_FIX:-1}" = 1 ]; then
            ST_SRC_SHA=$($BB sha256sum "$ST_APK" 2>/dev/null | cut -d' ' -f1)
            ST_EXP_SHA=$(coloros_settings_face_expected "$ST_SRC_SHA" 2>/dev/null || true)
            if [ -n "$ST_EXP_SHA" ]; then
                ST_OUT="$STAGE/oneos_Settings_patched.apk"
                ST_FRESH=0
                if [ ! -f "$ST_OUT" ] || [ -L "$ST_OUT" ] ||
                   [ "$($BB sha256sum "$ST_OUT" 2>/dev/null | cut -d' ' -f1)" != "$ST_EXP_SHA" ]; then
                    rm -f "$ST_OUT"
                    ST_TMP=$($BB mktemp "$STAGE/.oneos-settings-face.XXXXXX")
                    if [ -n "$ST_TMP" ] && coloros_settings_face_patch "$ST_APK" "$ST_TMP"; then
                        mv -f "$ST_TMP" "$ST_OUT" && ST_FRESH=1
                    else
                        [ -z "$ST_TMP" ] || rm -f "$ST_TMP"
                    fi
                fi
                if [ -f "$ST_OUT" ] && [ ! -L "$ST_OUT" ]; then
                    chmod 644 "$ST_OUT"
                    $BB chcon u:object_r:system_file:s0 "$ST_OUT" 2>/dev/null || true
                    if [ "$ST_FRESH" = 1 ]; then
                        rm -f "$STAGE"/data/dalvik-cache/*/*Settings* \
                              "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*Settings* \
                              "$STAGE"/data/app/*/com.android.settings*/oat/*/* \
                              "$STAGE"/data/app/*/com.oplus.settings*/oat/*/* 2>/dev/null || true
                    fi
                    $BB mount --bind "$ST_OUT" "$ST_APK" &&
                        $BB mount -o remount,bind,ro "$ST_OUT" "$ST_APK" 2>/dev/null
                    if [ "$(stat -c %d:%i "$ST_APK" 2>/dev/null)" = "$(stat -c %d:%i "$ST_OUT")" ]; then
                        echo "ColorOS Settings: Face ID 640x480 + 4/3 scaleY preview patch bound"
                    fi
                fi
            fi
        fi
    fi
fi
# The guest's /oem, built in $STAGE/oem and bound over the image's. /oem is
# empty in the images (ColorOS and Pixel) and scanned by the guest's
# PackageManagerService as a system partition (PackagePartitions: oem has an
# app and an overlay folder, no priv-app), so what is in it counts as
# preinstalled:
# - overlay/OneOSWallpapersFoldGrid.apk, fold form only. "Home screen, Lock
#   screen & style" (com.oplus.wallpapers): with type.fold the app takes its
#   Find N6 inner-screen page, a 4x4 grid where every card is 2x2 = half the
#   panel (run 30, "too zoomed in"; not density or compat scaling: the app
#   draws 2256x2504 at 408 dpi). This static RRO (make-overlays.sh) makes the
#   grid 8x2. ONEOS_GUEST_WALLPAPER_GRID=0 keeps ColorOS's own layout.
# - overlay/OneOSPixelStatusBar.apk, a guest with Pixel's SystemUIGoogle or
#   Infinity-X's AOSP SystemUI (never ColorOS's SystemUI). Run 42: the battery sat 47-60 px further from
#   the right edge than the clock from the left, on both panels; the corner
#   padding Pixel's own vendor overlay gives is 0dp on Samsung's vendor, the
#   privacy dot padding 20dp. This static RRO (make-overlays.sh,
#   switcher/overlays/pixel_statusbar) makes both 8dp.
#   ONEOS_GUEST_STATUSBAR_PADDING=0 leaves it out.
# - overlay/OneOSPhoneInjection.apk, with the signal poll only (INJ=1 above:
#   oneos-telephony.jar in place on a read-only system_ext). Run 43: no bars on
#   either SIM. This static RRO (make-overlays.sh,
#   switcher/overlays/phone_injection) gives TeleService the injection config
#   that names the jar. ONEOS_GUEST_SIGNAL_POLL=0 leaves it out.
# - app/OneOSGuest/OneOSGuest.apk, every guest: OneOS inside the guest
#   (app-android/guest), "Back to One UI" from its screen or its Quick Settings
#   tile. A plain system app, not privileged, no permission: it writes a
#   request file in its own data folder, which oneos_switch.sh's watcher
#   takes. ONEOS_GUEST_APP=0 leaves it out.
# - app/OneOSCameraProcessingStub/OneOSCameraProcessingStub.apk, HyperOS sets
#   only (make-overlays.sh builds it for an image without Xiaomi Camera), when
#   the guest has no MiuiCamera: the Xiaomi Camera's "photos still processing"
#   list, always empty. HyperOS's Gallery queries it on opening a photo and
#   aborted without it (A36 HyperOS Global 11-19: every photo opened from the
#   camera). ONEOS_GUEST_CAMERA_PROCESSING_STUB=0 leaves it out.
$BB umount -l "$ROOTFS/oem" 2>/dev/null
rm -rf "$STAGE/oem"
OEM_FILES=""
if [ "$FORM" = fold ] && [ "${ONEOS_GUEST_WALLPAPER_GRID:-1}" = 1 ] && [ -f "$STAGE/OneOSWallpapersFoldGrid.apk" ]; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSWallpapersFoldGrid.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSWallpapersFoldGrid.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSWallpapersFoldGrid.apk"
fi
if [ "${OPLUS_HW_RC:-0}" = 1 ] && [ -f "$STAGE/OneOSRcdCorners.apk" ]; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSRcdCorners.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSRcdCorners.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSRcdCorners.apk" &&
        echo "Staged /oem/overlay/OneOSRcdCorners.apk (S24 FE hardware RCD corners)"
fi
# Infinity-X's AOSP SystemUI takes it too (0.4.33); never ColorOS's (it has
# oplus-telephony-common.jar, and make-overlays.sh builds the RRO for its sets
# only from SystemUIGoogle or an AOSP SystemUI).
if [ "$ONEUI95_FOLD8" != 1 ] && [ "$ONEUI95_TAB" != 1 ] && [ -f "$STAGE/OneOSPixelStatusBar.apk" ] && { [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUIGoogle/SystemUIGoogle.apk" ] ||
     { [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk" ] && [ ! -f "$GUEST_SYSTEM_EXT/framework/oplus-telephony-common.jar" ]; }; }; then
    if [ "${ONEOS_GUEST_STATUSBAR_PADDING:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/OneOSPixelStatusBar.apk" "$STAGE/oem/overlay/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSPixelStatusBar.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSPixelStatusBar.apk"
    else
        echo "Pixel status bar overlay left out (ONEOS_GUEST_STATUSBAR_PADDING=0)"
    fi
fi
# AOD for a Pixel guest (switcher/overlays/pixel_doze): Pixel's doze service and
# "AOD available", which a Pixel has in its vendor overlay and a guest on One
# UI's vendor had not (getDozeComponent()=null). Static, so the dream manager
# has them at boot. ONEOS_GUEST_DOZE=0 leaves it out. LineageOS (0.5.06 r2) too:
# its AOSP SystemUI has the same DozeService and its framework names none (the
# UI Activator's runtime overlays came after the dream manager had read them, and
# were gone by the next session: F8U, 11-14, no AOD).
# 0.5.79 test 12 (MishaVasylenko 152646/152647: "Pixel overlays loaded on ColorOS", "OneOSPowerProfile.apk ... a lot of
# errors"): ColorOS keeps its SystemUI at system_ext/priv-app/SystemUI too, so the two Pixel overlays below went onto
# ColorOS as well (A34 R3819, A16 4G R3822: PowerProfile over OPPO's own power profile, ModemPowerProfile warnings).
# An OEM system (ColorOS, HyperOS, OriginOS) has its own: neither overlay there.
PIXEL_OVL_OEM=""
for j in oplus-services.jar miui-services.jar vivo-services.jar; do
    { [ -e "$ROOTFS/system/framework/$j" ] || [ -L "$ROOTFS/system/framework/$j" ] ||
      [ -e "$GUEST_SYSTEM_EXT/framework/$j" ]; } && PIXEL_OVL_OEM=$j
done
[ -z "$PIXEL_OVL_OEM" ] || echo "Pixel AOD and power estimates overlays left out ($PIXEL_OVL_OEM: an OEM system with its own)"
if [ -z "$PIXEL_OVL_OEM" ] && [ -f "$STAGE/OneOSPixelDoze.apk" ] && { [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUIGoogle/SystemUIGoogle.apk" ] ||
                                         [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk" ]; }; then
    if [ "${ONEOS_GUEST_DOZE:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/OneOSPixelDoze.apk" "$STAGE/oem/overlay/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSPixelDoze.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSPixelDoze.apk"
    else
        echo "Pixel AOD overlay left out (ONEOS_GUEST_DOZE=0)"
    fi
fi
# 0.5.69 (owner 12-11, A36 Pixel 18: Settings > Battery showed no apps and "available once fully charged" after a
# full charge): a Pixel names its power figures in its vendor framework overlay, and a Galaxy's (One UI's included)
# are Android's 0.1 mA placeholders, so the guest's batterystats put next to nothing on apps and Pixel Settings
# (shouldShowBatteryAttributionList: screen.full under 10 mA) hid the list. Estimates (switcher/overlays/power_profile),
# static in the guest's /oem/overlay: Android reads them when the system starts (a fabricated overlay's XML failed to
# open). Same guests as the doze overlay. ONEOS_GUEST_POWER_PROFILE=0 leaves it out.
if [ -z "$PIXEL_OVL_OEM" ] && [ -f "$STAGE/OneOSPowerProfile.apk" ] && [ ! -L "$STAGE/OneOSPowerProfile.apk" ] && [ "${ONEOS_GUEST_POWER_PROFILE:-1}" = 1 ] &&
    { [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUIGoogle/SystemUIGoogle.apk" ] || [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk" ]; }; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSPowerProfile.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSPowerProfile.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSPowerProfile.apk" &&
        echo "Battery usage: power estimates overlay (OneOSPowerProfile.apk)"
fi
# AOD brightness for a HyperOS guest (switcher/overlays/hyperos_doze): HyperOS's AOD sets its brightness from two
# Xiaomi sensors a Galaxy does not have, so the AOD kept whatever brightness the screen had when it went off
# (S26 Ultra, 2026-12-03). The overlay lets the framework's automatic brightness, on the phone's light sensor, run
# in the doze states. Static, read at boot like the Pixel one. ONEOS_GUEST_DOZE_AUTO=0 leaves it out.
rm -f "$STAGE/oem/overlay/OneOSHyperDoze.apk"
# Until a published set lists the file, a stage made by hand holds it as hyperdoze_rro.bin: the launch refuses an
# .apk in the stage that the set's list does not name.
HDZ="$STAGE/OneOSHyperDoze.apk"
[ -f "$HDZ" ] || HDZ="$STAGE/hyperdoze_rro.bin"
if [ -f "$HDZ" ] && [ ! -L "$HDZ" ] && [ -f "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ]; then
    if [ "${ONEOS_GUEST_DOZE_AUTO:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$HDZ" "$STAGE/oem/overlay/OneOSHyperDoze.apk" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSHyperDoze.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSHyperDoze.apk" &&
            echo "HyperOS AOD: automatic brightness while dozing (OneOSHyperDoze.apk)"
    else
        echo "HyperOS AOD brightness overlay left out (ONEOS_GUEST_DOZE_AUTO=0)"
    fi
fi
# The framework's default refresh rate at 120 Hz (0.5.56, switcher/overlays/default_refresh) for AOSP-based images:
# Evolution X carries 60 from the phone it was built for, so with the panel's modes left to DisplayManager
# (oneos_switch.sh oneos_dm_refresh) normal rendering stayed at 60 Hz (owner, A36: scrolling "sluggish"). Not for
# ColorOS, HyperOS or One UI (their own refresh logic). ONEOS_GUEST_DM_REFRESH=0 leaves it out.
rm -f "$STAGE/oem/overlay/OneOSDefaultRefresh.apk"
if [ -f "$STAGE/OneOSDefaultRefresh.apk" ] && [ ! -L "$STAGE/OneOSDefaultRefresh.apk" ] && [ "${ONEOS_GUEST_DM_REFRESH:-1}" = 1 ] &&
   [ ! -e "$ROOTFS/system/framework/oplus-services.jar" ] && [ ! -e "$ROOTFS/system/framework/miui-services.jar" ] &&
   ! grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSDefaultRefresh.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSDefaultRefresh.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSDefaultRefresh.apk" &&
        echo "Refresh rate: framework default 120 Hz (OneOSDefaultRefresh.apk)"
fi
# Wired headphones from the kernel's jack input device (0.5.77, switcher/overlays/jack_input): where the phone has a
# 'Jack' input device and no h2w switch, config_useDevInputEventForAudioJack true from boot. The A15 (rust10l R3402)
# kept sound on the speaker on 0.5.76: oneos_switch.sh's fabricated overlay came back only before SystemUI, after
# WiredAccessoryManager had read the value. Harmless where the image already says true. ONEOS_GUEST_JACK_INPUT=0
# leaves it out.
rm -f "$STAGE/oem/overlay/OneOSJackInput.apk"
if [ -f "$STAGE/OneOSJackInput.apk" ] && [ ! -L "$STAGE/OneOSJackInput.apk" ] && [ "${ONEOS_GUEST_JACK_INPUT:-1}" = 1 ] &&
   [ ! -e /sys/class/switch/h2w ] && grep -q '^N: Name=.*Jack' /proc/bus/input/devices 2>/dev/null &&
   ! grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSJackInput.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSJackInput.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSJackInput.apk" &&
        echo "Wired headphones: the jack input device used from boot (OneOSJackInput.apk)"
fi
# No HIDL biometric sensors from OriginOS's own list (0.5.77, switcher/overlays/no_hidl_biometrics): OriginOS lists a
# HIDL fingerprint and face sensor (config_biometric_sensors "0:2:15", "1:8:4095"); on a phone with only an AIDL
# fingerprint HAL (A36, owner 12-14: "super laggy", "hot") FingerprintService's HIDL adapter asked for the absent HIDL
# daemon ~100 times a second (FingerprintHandler 93 % CPU, system_server 225 %). With the list empty it uses the AIDL
# HAL only. Phones with Samsung's HIDL fingerprint HAL (the S23s, Fold5/Flip5) keep the list. ONEOS_GUEST_NO_HIDL_BIO=0
# leaves it out.
rm -f "$STAGE/oem/overlay/OneOSNoHidlBiometrics.apk"
if [ -f "$STAGE/OneOSNoHidlBiometrics.apk" ] && [ ! -L "$STAGE/OneOSNoHidlBiometrics.apk" ] &&
   [ "${ONEOS_GUEST_NO_HIDL_BIO:-1}" = 1 ] && [ -e "$ROOTFS/system/framework/vivo-services.jar" ] &&
   ! lshal --neat -i 2>/dev/null | grep -q 'android.hardware.biometrics.fingerprint@2'; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSNoHidlBiometrics.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSNoHidlBiometrics.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSNoHidlBiometrics.apk" &&
        echo "Biometrics: OriginOS's HIDL sensor list emptied, the phone's AIDL fingerprint HAL only (OneOSNoHidlBiometrics.apk)"
fi
rm -f "$STAGE/oem/overlay/OneOSHidlBiometrics.apk"
if [ -f "$STAGE/OneOSHidlBiometrics.apk" ] && [ ! -L "$STAGE/OneOSHidlBiometrics.apk" ] &&
   [ "${ONEOS_GUEST_BIOMETRICS:-1}" = 1 ] &&
   lshal --neat -i 2>/dev/null | grep -q 'android.hardware.biometrics.fingerprint@2'; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSHidlBiometrics.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSHidlBiometrics.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSHidlBiometrics.apk" &&
        echo "Biometrics: HIDL fingerprint sensor declared for generic GSI (OneOSHidlBiometrics.apk)"
fi
for _ov in OneOSApertureAux.apk OneOSS21Framework.apk OneOSS21SystemUI.apk; do
    rm -f "$STAGE/oem/overlay/$_ov"
    if [ "${ONEOS_PROFILE:-}" = o1q ] && [ -f "$STAGE/$_ov" ] && [ ! -L "$STAGE/$_ov" ] &&
       [ ! -f "$ROOTFS/system/product/overlay/$_ov" ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/$_ov" "$STAGE/oem/overlay/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/$_ov" &&
            OEM_FILES="$OEM_FILES overlay/$_ov" &&
            echo "Overlay: staged $_ov under /oem/overlay"
    fi
done
# PixelOS's screen corners at this phone's radius (0.5.36, switcher/overlays/pixel_corners): its
# SystemUI's corner images are AOSP's 8 dp, so apps rounding to the display's radius (One UI's,
# 118 px on the A36) left grey corners the panel did not hide (owner, A36: "that grey area is coming
# on my screen"; live with 118 px corners: "its correct now, even the app open roundedness is
# correct now no more double rounds"). The overlay references the PixelOS framework's own resource
# IDs, so only on the framework-res.apk it was linked against. guest_props.sh keeps the screen
# decorations on (A/M phones) when it is in. ONEOS_GUEST_PIXEL_CORNERS=0 leaves it out.
# 0.5.56: Evolution X 12.4 (garnet) the same, built from the same sources against its framework-res.apk
# (OneOSEvoxCorners.apk, staged under the same name, so guest_props.sh keeps its screen decorations on):
# without them its A36 corners showed the panel's colour fringes (owner: "weird rainbow colors on the corners").
PIXEL_CORNERS_FWR=e109f04ce984cf39f398669551ef9af3e9dadf953e65bb03a21ebefc931b1aab
EVOX_CORNERS_FWR=1874664e79948591cad3747ca85a279579ee9321f88243382439c09c03b29cfb
# Android 18 previews (pixel18 panther DP21, Google's GSI DP21): the same overlay against their framework-res.apk;
# without it the A36's Pixel 18 corners showed the panel's colour fringes again (owner 12-06: "rainbow effect").
PIXEL18_CORNERS_FWR=75439622d707ad35aca5ae3bb75cef2a65e99f4872c9af493775b258ef577872
GSI18_CORNERS_FWR=7070bd8131128931e6b0eb72b7db95901e8beceeb477b7f20f8aafdd66a2aeeb
# Hello UI 17 (motorola signature 27, A172CW.36-35-1): Moto's SystemUI uses AOSP's corner images too; without them the
# A36 showed the panel's colour fringes in the corners again (owner 12-20, "same rainbow effect").
MOTO_CORNERS_FWR=39176dc242baf60222ae44b16dbc547b84be4b579449a1b687b9f52a07e2cbe3
CORNERS_FWR_NOW=""
[ -f "$ROOTFS/system/framework/framework-res.apk" ] &&
    CORNERS_FWR_NOW=$($BB sha256sum "$ROOTFS/system/framework/framework-res.apk" 2>/dev/null | cut -d' ' -f1)
case "$CORNERS_FWR_NOW" in
    "$PIXEL_CORNERS_FWR") CORNERS_APK=OneOSPixelCorners.apk ;;
    "$EVOX_CORNERS_FWR") CORNERS_APK=OneOSEvoxCorners.apk ;;
    "$PIXEL18_CORNERS_FWR") CORNERS_APK=OneOSPixel18Corners.apk ;;
    "$GSI18_CORNERS_FWR") CORNERS_APK=OneOSGsi18Corners.apk ;;
    "$MOTO_CORNERS_FWR") CORNERS_APK=OneOSMotoCorners.apk ;;
    *) CORNERS_APK="" ;;
esac
# Evolution X ships Pixel's SystemUIGoogle (same package, com.android.systemui), not SystemUI/SystemUI.apk.
if [ -n "$CORNERS_APK" ] && [ -f "$STAGE/$CORNERS_APK" ] && [ ! -L "$STAGE/$CORNERS_APK" ] &&
   { [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUI/SystemUI.apk" ] || [ -f "$GUEST_SYSTEM_EXT/priv-app/SystemUIGoogle/SystemUIGoogle.apk" ]; }; then
    if [ "${ONEOS_GUEST_PIXEL_CORNERS:-1}" != 1 ]; then
        echo "PixelOS corner overlay left out (ONEOS_GUEST_PIXEL_CORNERS=0)"
    else
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/$CORNERS_APK" "$STAGE/oem/overlay/OneOSPixelCorners.apk" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSPixelCorners.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSPixelCorners.apk" &&
            echo "Screen corners at this phone's radius ($CORNERS_APK)"
    fi
fi
# Night Light and Display > Colors for Pixel 18 and Hello UI 17 (switcher/overlays/pixel18_display, 12-06; 12-20 Moto's
# Settings crashed in Display > Colors on "no colour mode", ColorTemperaturePreferenceController.getSelectedRGB): Google's preview takes
# both from the panther vendor overlay a Galaxy has not (config_nightDisplayAvailable false, no colour modes: A36).
# Static: the colour service reads them at boot. Only on Pixel 18 (the GSIs bring their own treble NightMode overlay,
# guest_props.sh). ONEOS_GUEST_P18_DISPLAY=0 leaves it out.
if [ -f "$STAGE/OneOSPixel18Display.apk" ] && [ ! -L "$STAGE/OneOSPixel18Display.apk" ] &&
   grep -qE '^  "image": "(pixel18|helloui17)-' "$STAGE/.oneos_stage" 2>/dev/null; then
    if [ "${ONEOS_GUEST_P18_DISPLAY:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/OneOSPixel18Display.apk" "$STAGE/oem/overlay/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSPixel18Display.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSPixel18Display.apk" &&
            echo "Night Light and Colors: Pixel 18 display overlay (OneOSPixel18Display.apk)"
    else
        echo "Pixel 18 display overlay left out (ONEOS_GUEST_P18_DISPLAY=0)"
    fi
fi
# Quick settings on a tablet-width panel: the split (two column) shade in
# portrait too, which Nothing OS's SystemUI only has a landscape value for
# (scripts/make-overlays.sh). Under sw600dp, so the cover keeps the phone
# shade. ONEOS_GUEST_TABLET_QS=0 leaves the image's own values.
if [ -f "$STAGE/OneOSTabletQs.apk" ]; then
    if [ "${ONEOS_GUEST_TABLET_QS:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/OneOSTabletQs.apk" "$STAGE/oem/overlay/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSTabletQs.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSTabletQs.apk"
    else
        echo "Tablet quick settings overlay left out (ONEOS_GUEST_TABLET_QS=0)"
    fi
fi
# Nothing OS's About phone with this phone's picture, cameras and the cards
# Nothing shows only on its own phones (switcher/overlays/nothing_about*): the
# Z Fold8 Ultra's, and (0.4.35) the Z Fold8's, the S26 Ultra's, the Z Flip8's
# and the S26's (also the S26+'s) from the owner's product shots, each with
# its lenses; all but the Folds' with the processor's whole name. 0.4.36,
# until their own pictures: the Z Fold7 and Fold6 the Fold8 Ultra's page (three
# rear lenses, cover and inner), the S25 and S24 Ultra the S26 Ultra's, the S25
# and S25+ the S26's.
# ONEOS_GUEST_NT_ABOUT=0 leaves Nothing's page as it is.
case "${ONEOS_PROFILE:-f8u}" in
    f8u|f7|f6) NT_ABOUT=OneOSNtAbout.apk ;;
    f8) NT_ABOUT=OneOSNtAboutFold8.apk ;;
    s-ultra-8850|s-ultra-8750|s-ultra-8650) NT_ABOUT=OneOSNtAboutS26U.apk ;;
    flip*) NT_ABOUT=OneOSNtAboutFlip.apk ;;
    *) NT_ABOUT=OneOSNtAboutPhone.apk ;;
esac
if [ -f "$STAGE/$NT_ABOUT" ] && [ -f "$GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar" ] && [ "${ONEOS_GUEST_NT_ABOUT:-1}" = 1 ]; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/$NT_ABOUT" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/$NT_ABOUT" &&
        OEM_FILES="$OEM_FILES overlay/$NT_ABOUT"
fi
# One UI's brightness range for the slider (switcher/overlays/
# samsung_brightness_range): Samsung's composer takes the float as the panel's
# backlight, and Nothing OS's own range (0.0354 to 1.0) put its lowest step near
# 70 nits and its highest at the panel's 2600-nit peak (Nothing run 23).
# Nothing images for now. ONEOS_GUEST_BRIGHTNESS_RANGE=0 keeps the image's.
# 0.5.15: a panel at One UI brightnessMaximum below 4.2 (the Galaxy A36's 3.4) takes OneOSBrightnessRange34.apk,
# the same points scaled to its panel (the Fold's put the slider's top at two thirds of its normal maximum).
BR_APK=OneOSBrightnessRange.apk
BR_BM=$(grep 'DisplayDeviceInfo{' "$STAGE/display_modes_host.log" 2>/dev/null | sed -n 's/.*brightnessMaximum \([0-9.]*\).*/\1/p' | head -n 1)
if [ "$TAB_S9_FE_HOST" = 1 ] && awk -v m="$BR_BM" 'BEGIN { exit !(m + 0 > 0 && m + 0 < 1.5) }'; then
    # LCD panels (e.g. Galaxy Tab S9 FE: brightnessMaximum 1.176, max 300) map 0..1 across
    # their full range already; the OLED range overlays would cap them to 19-30% brightness.
    BR_APK=""
elif [ "$BL_LIGHTS" = 1 ]; then
    # A lights-HAL panel (0.5.57, A15 9eecc45a): the image's own range, whose 1.0 is node 255, One UI's slider top.
    # Range34's 0.294 top capped the A15 near node 76 of 255.
    BR_APK=""
elif [ -f "$STAGE/OneOSBrightnessRange34.apk" ] && awk -v m="$BR_BM" 'BEGIN { exit !(m + 0 >= 1.5 && m + 0 < 4.2) }'; then
    BR_APK=OneOSBrightnessRange34.apk
fi
# 0.5.57: Evolution X's About > Model card shows this phone's own picture (SamDecryptor's, oneos_devpics.tar, the row
# of oneos_devices.tsv guest_props takes the market name from) instead of the Xiaomi one it downloads for its build's
# codename. Put in the guest's /data/local/tmp for the UI activator, which lays it over Settings (fabricated overlay).
rm -f "$STAGE/data/local/tmp/oneos_devpic.png" "$STAGE/data/local/tmp/oneos_devpic.webp"
if [ "${ONEOS_GUEST_MODEL_CARD:-1}" = 1 ] && grep -q '^ro.evolution.version=' "$GUEST_PRODUCT/etc/build.prop" 2>/dev/null &&
   [ -f "$STAGE/oneos_devpics.tar" ] && [ -f "$STAGE/oneos_devices.tsv" ] && [ -d "$STAGE/data/local/tmp" ]; then
    DPM=$(getprop ro.product.model | tr 'A-Z' 'a-z' | sed 's/^sm-//; s/-//g')
    DPF=$("$BB" awk -F'\t' -v m="$DPM" '$1 != "" && index(m, $1) == 1 && length($1) > l { l = length($1); r = $3 } END { print r }' "$STAGE/oneos_devices.tsv")
    case "$DPF" in
        dev_[a-z0-9]*.png|dev_[a-z0-9]*.webp)
            DPO="$STAGE/data/local/tmp/oneos_devpic.${DPF##*.}"
            if "$BB" tar -xOf "$STAGE/oneos_devpics.tar" "$DPF" > "$DPO" 2>/dev/null && [ -s "$DPO" ]; then
                chmod 644 "$DPO"
                echo "Model card: picture $DPF for $DPM"
            else
                rm -f "$DPO"
                echo "!!! Model card: $DPF not read from oneos_devpics.tar"
            fi ;;
        *) echo "Model card: no picture for $DPM" ;;
    esac
fi
# 0.5.35, PixelOS too (owner, A36, 11-21: "Lowest brightness is still not very low"): it sets no float range, so the
# framework took the old integer minimum 10/255 = 0.0354, about 33 nits on the A36 where One UI goes to 2.
BR_PIXELOS=0
grep -q '^ro.custom.version=PixelOS_' "$GUEST_PRODUCT/etc/build.prop" 2>/dev/null && BR_PIXELOS=1
# 0.5.56: Evolution X the same (owner, A36: "lowest brightness isnt actually lowest ... just like PixelOS didnt").
grep -q '^ro.evolution.version=' "$GUEST_PRODUCT/etc/build.prop" 2>/dev/null && BR_PIXELOS=1
if [ -n "$BR_APK" ] && [ -f "$STAGE/$BR_APK" ] && { [ -f "$GUEST_SYSTEM_EXT/framework/nt-telephony-common.jar" ] || [ $BR_PIXELOS = 1 ]; } &&
   [ "${ONEOS_GUEST_BRIGHTNESS_RANGE:-1}" = 1 ]; then
    rm -f "$STAGE/oem/overlay/OneOSBrightnessRange.apk" "$STAGE/oem/overlay/OneOSBrightnessRange34.apk"
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/$BR_APK" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/$BR_APK" &&
        OEM_FILES="$OEM_FILES overlay/$BR_APK" &&
        echo "Brightness range: $BR_APK (One UI's brightnessMaximum ${BR_BM:-unknown})"
fi
# Essential Space from a double press of the power key, for a Nothing image
# (switcher/overlays/nothing_essential_key): Nothing opens it with its own
# Essential key, which no Galaxy has. Any phone; the double-tap camera gesture
# goes with it. Off since 0.5.17 (owner: "vol down i guess, as power button can be for cams"): a
# double press of Volume Down is the Essential key (OneOSEssentialKey, oneos_switch.sh) and the
# power key keeps the camera; ONEOS_GUEST_NT_ESSENTIAL_KEY=1 brings the power double press back.
if [ -f "$STAGE/OneOSNtEssentialKey.apk" ] && [ -d "$GUEST_PRODUCT/overlayfs_origin/system/noth/priv-app/EssentialSpace" ] &&
   [ "${ONEOS_GUEST_NT_ESSENTIAL_KEY:-0}" = 1 ]; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSNtEssentialKey.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSNtEssentialKey.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSNtEssentialKey.apk"
fi
# Per-panel display cutout, the Z Fold (F8U) only: the ids and the hole in it
# are this phone's, and on another phone the named displays would match nothing
# and every panel would fall back to the default path. The inner panel has no
# cutout here, so without this the guest put the cover's punch hole on it
# (scripts/make-overlays.sh). ONEOS_GUEST_FOLD_CUTOUT=0 leaves it out.
if [ -f "$STAGE/OneOSFoldCutout.apk" ] && [ "$FORM" = fold ] && [ "${ONEOS_PROFILE:-f8u}" = f8u ]; then
    if [ "${ONEOS_GUEST_FOLD_CUTOUT:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/overlay" &&
            cp "$STAGE/OneOSFoldCutout.apk" "$STAGE/oem/overlay/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSFoldCutout.apk" &&
            OEM_FILES="$OEM_FILES overlay/OneOSFoldCutout.apk"
    else
        echo "Fold cutout overlay left out (ONEOS_GUEST_FOLD_CUTOUT=0)"
    fi
elif [ -f "$STAGE/OneOSFoldCutout.apk" ]; then
    echo "Fold cutout overlay left out (profile ${ONEOS_PROFILE:-f8u}, form $FORM: its panel ids are the Z Fold Ultra's)"
fi
# Pixel wallpaper metadata is normalized in guest_start.sh on every start.
# Pixel on the Fold8 / Fold8 Ultra: the unfold transition's boot flags, read by
# SystemUI and the launcher at start (pixel-f8: Fold8PixelUnfold.apk, which also
# has the Fold8's 48dp bar and AOD; pixel-f8u: OneOSPixelUnfold.apk, the gates only).
UNFOLD_RRO=""
if [ "${ONEOS_PROFILE:-}" = f8 ] && grep -q '^  "image": "infinityx41-findx9u",$' "$STAGE/.oneos_stage"; then
    UNFOLD_RRO=Fold8InfinityUnfold.apk
fi
if [ "${ONEOS_PROFILE:-}" = f8 ] && grep -q '^  "image": "lineage24-infiniti",$' "$STAGE/.oneos_stage"; then
    UNFOLD_RRO=Fold8LineageUnfold.apk
fi
if [ "${ONEOS_PROFILE:-}" = f8 ] && grep -q '^  "set": "pixel-f8",$' "$STAGE/.oneos_stage"; then
    UNFOLD_RRO=Fold8PixelUnfold.apk
elif [ "${ONEOS_PROFILE:-}" = f8u ] && grep -q '^  "set": "pixel-f8u",$' "$STAGE/.oneos_stage"; then
    UNFOLD_RRO=OneOSPixelUnfold.apk
fi
if [ "${ONEOS_PROFILE:-}" = f8 ] && grep -qE '^  "image": "(lineage24-infiniti|infinityx41-findx9u)",$' "$STAGE/.oneos_stage" && [ -f "$STAGE/OneOSSettingsSplit.apk" ]; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSSettingsSplit.apk" "$STAGE/oem/overlay/" &&
        chmod 644 "$STAGE/oem/overlay/OneOSSettingsSplit.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSSettingsSplit.apk"
fi
if [ -n "$UNFOLD_RRO" ] && [ -f "$STAGE/$UNFOLD_RRO" ]; then
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/$UNFOLD_RRO" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/$UNFOLD_RRO" &&
        OEM_FILES="$OEM_FILES overlay/$UNFOLD_RRO"
fi
if [ $INJ = 1 ]; then
    # In /oem, not in the read-only system_ext layer: run 10 (Nothing OS 5.0)
    # ordered the static overlays system_ext < product < vendor < oem, so from
    # system_ext ours lost to Nothing's TelephonyResCommon_Sys.apk (product),
    # whose Qualcomm factory then crash-looped com.android.phone (no
    # org.codeaurora.ims on its class path): no SIM at all. /oem came last.
    mkdir -p "$STAGE/oem/overlay" &&
        cp "$STAGE/OneOSPhoneInjection.apk" "$STAGE/oem/overlay/" &&
        chmod 755 "$STAGE/oem" "$STAGE/oem/overlay" && chmod 644 "$STAGE/oem/overlay/OneOSPhoneInjection.apk" &&
        OEM_FILES="$OEM_FILES overlay/OneOSPhoneInjection.apk" &&
        echo "Signal poll: TelephonyComponentFactory injection (oneos-telephony.jar), GET_SIGNAL_STRENGTH every 20 s with the screen on"
fi
if [ -f "$STAGE/OneOSCameraProcessingStub.apk" ] && [ ! -d "$GUEST_PRODUCT/priv-app/MiuiCamera" ] &&
        [ ! -d "$ROOTFS/system/priv-app/MiuiCamera" ] && [ ! -d "$GUEST_SYSTEM_EXT/priv-app/MiuiCamera" ]; then
    if [ "${ONEOS_GUEST_CAMERA_PROCESSING_STUB:-1}" = 1 ]; then
        mkdir -p "$STAGE/oem/app/OneOSCameraProcessingStub" &&
            cp "$STAGE/OneOSCameraProcessingStub.apk" "$STAGE/oem/app/OneOSCameraProcessingStub/" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/app" "$STAGE/oem/app/OneOSCameraProcessingStub" &&
            chmod 644 "$STAGE/oem/app/OneOSCameraProcessingStub/OneOSCameraProcessingStub.apk" &&
            OEM_FILES="$OEM_FILES app/OneOSCameraProcessingStub/OneOSCameraProcessingStub.apk"
    else
        echo "Camera processing stub left out (ONEOS_GUEST_CAMERA_PROCESSING_STUB=0)"
    fi
fi
if [ "${ONEOS_GUEST_APP:-1}" = 1 ]; then
    mkdir -p "$STAGE/data/oneos_bootui"
    cp "$STAGE/boot_status.sh" "$STAGE/data/oneos_bootui/boot_status.sh"
    chmod 644 "$STAGE/data/oneos_bootui/boot_status.sh"
    GUEST_APP_APK="$STAGE/OneOSGuest.apk"
    # The 9.5 set's manager omits the OxygenOS-only Knox provider stub:
    # Samsung's android package already owns that provider authority.
    if ! grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' "$ROOTFS/system/build.prop" 2>/dev/null &&
       [ -f "$STAGE/guest_manager.apk" ]; then
        GUEST_APP_APK="$STAGE/guest_manager.apk"
    fi
    # One integrated OneOS app in every guest, including when guest root is off.
    rm -f "$STAGE/oem/app/OneOSGuestRoot/GuestRoot.apk"
    if [ -f "$GUEST_APP_APK" ]; then
        mkdir -p "$STAGE/oem/app/OneOSGuest" &&
            cp "$GUEST_APP_APK" "$STAGE/oem/app/OneOSGuest/OneOSGuest.apk" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/app" "$STAGE/oem/app/OneOSGuest" &&
            chmod 644 "$STAGE/oem/app/OneOSGuest/OneOSGuest.apk" &&
            OEM_FILES="$OEM_FILES app/OneOSGuest/OneOSGuest.apk"
    else
        echo "No guest OneOS APK: Volume Up + Volume Down still return"
    fi
fi
# The phone's biometric features where the image declares none of its own (the Android 18 preview's generic GSI;
# device builds such as Evolution X ship them): SystemServer starts FingerprintService and FaceService only when
# the package manager has android.hardware.fingerprint / android.hardware.biometrics.face, and One UI keeps those
# files in its own /system/etc/permissions, which the guest does not see (A36 12-05: "Fingerprint configuration
# exists, but FingerprintService is null", no fingerprint or face). /oem/etc/permissions is read for features.
# ONEOS_GUEST_BIO_FEATURES=0 leaves them out.
if [ "${ONEOS_GUEST_BIO_FEATURES:-1}" = 1 ]; then
    for feat in android.hardware.fingerprint android.hardware.biometrics.face; do
        src="/system/etc/permissions/$feat.xml"
        if [ ! -f "$src" ]; then
            [ "${BIO_OEM:-0}" = 1 ] || continue
            src="$STAGE/oem_feature.xml"
            printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' '<permissions>' "    <feature name=\"$feat\" />" '</permissions>' > "$src" || continue
        fi
        grep -l -s -F "\"$feat\"" "$ROOTFS"/system/etc/permissions/*.xml "$ROOTFS"/system/system_ext/etc/permissions/*.xml \
            "$ROOTFS"/system/product/etc/permissions/*.xml "$ROOTFS"/system_ext/etc/permissions/*.xml \
            "$ROOTFS"/product/etc/permissions/*.xml >/dev/null 2>&1 && continue
        mkdir -p "$STAGE/oem/etc/permissions" && cp "$src" "$STAGE/oem/etc/permissions/$feat.xml" &&
            chmod 755 "$STAGE/oem" "$STAGE/oem/etc" "$STAGE/oem/etc/permissions" &&
            chmod 644 "$STAGE/oem/etc/permissions/$feat.xml" && OEM_FILES="$OEM_FILES etc/permissions/$feat.xml"
    done
    rm -f "$STAGE/oem_feature.xml"
fi
if [ -n "$OEM_FILES" ]; then
    # A stage copy, not a bind of host data: safe to label like a system file.
    $BB chcon -h -R u:object_r:system_file:s0 "$STAGE/oem" 2>/dev/null || true
    $BB mount --bind "$STAGE/oem" "$ROOTFS/oem" &&
        echo "Bound guest /oem -> $ROOTFS/oem:$OEM_FILES"
fi
# vivo: the same files bound onto the system_ext mount points made with its
# overlay (VIVO_SE, above); one folder per package, as the scan wants.
for d in $VIVO_SE; do
    n=${d##*/}
    src="$STAGE/oem/$d"
    case "$d" in overlay/*)
        src="$STAGE/oem/vivo/$n"
        if [ -f "$STAGE/oem/overlay/$n.apk" ]; then
            mkdir -p "$src" && cp "$STAGE/oem/overlay/$n.apk" "$src/" &&
                chmod 755 "$STAGE/oem/vivo" "$src" && chmod 644 "$src/$n.apk" &&
                $BB chcon -R u:object_r:system_file:s0 "$STAGE/oem/vivo" 2>/dev/null
        fi ;;
    esac
    if [ -f "$src/$n.apk" ] && [ -d "$GUEST_SYSTEM_EXT/$d" ] && $BB mount --bind "$src" "$GUEST_SYSTEM_EXT/$d"; then
        $BB mount --make-rslave "$GUEST_SYSTEM_EXT/$d" 2>/dev/null || true
        echo "$n.apk in /system_ext/$d (this system does not scan /oem)"
    else
        echo "$n.apk not placed in /system_ext/$d (not in this session's /oem, or no mount point)"
    fi
done
# ColorOS apps whose SELinux domain the host policy does not have (run 31: 35
# zygote aborts in 6 minutes, crash/system/dropbox). The guest's system_ext and
# product seapp_contexts give OPPO apps their own domains
# (oplus_assistantscreen_app, oplus_phonemanager_app, oplus_backuprestore_app,
# oplus_game_service, oplus_instant_local_service, ...), but the loaded policy is
# Samsung's: selinux_android_setcontext fails with EINVAL, permissive or not
# (the kernel rejects a context with an unknown type), and the forked zygote
# child aborts. The launcher's card channel (pcs_server) pulls a provider of
# com.coloros.assistantscreen, so it was restarted every ~10 s (the AMS start
# timeout) for the whole session, each time with a tombstone and a dropbox
# entry; com.coloros.sceneservice was killed with it each time ("depends on
# provider ... in dying proc", run 30). Comment out every rule whose domain= or
# type= the host policy lacks: such a rule can never apply here. Those apps
# then get AOSP's generic rules (untrusted_app, priv_app, platform_app,
# system_app), the same ones the host's installd uses for their data (One UI's
# seapp_contexts has no OPPO rules either). Whole lines only, so the files stay
# parseable; plat_seapp_contexts (system_server's rule, same AOSP build as the
# host) is left alone. The host's types come from its CIL files, so this
# follows whatever policy the phone has. ONEOS_GUEST_SEAPP=0 keeps ColorOS's files.
SEAPP_FILES="$GUEST_SYSTEM_EXT/etc/selinux/system_ext_seapp_contexts $GUEST_PRODUCT/etc/selinux/product_seapp_contexts"
# One UI 9.5 on One UI 8 (oneui8test8 S22 cb7ed806): Android 17's plat_seapp_contexts puts apps that target
# SDK 36 in new domains, platform_app_36 and priv_app_36 (minTargetSdkVersion=37 keeps platform_app and
# priv_app). One UI 8's Android 16 policy has neither: every SDK 36 system app (live wallpaper, Samsung's
# services, Google's verifier and partner setup, 93 aborts in 8 minutes) died in zygote's
# selinux_android_setcontext ("Invalid argument") and setup could not go on. So with A17_ON_A16 the plat
# file is rewritten too, and in every file a missing <type>_<number> becomes <type> when the policy has
# that (commenting the rule out would drop those apps to the untrusted_app rules below it).
if [ "$A17_ON_A16" = 1 ] || [ "${GSDK_IMG:-0}" -gt "${HSDK_NOW:-99}" ] 2>/dev/null; then
    SEAPP_FILES="$ROOTFS/system/etc/selinux/plat_seapp_contexts $SEAPP_FILES"
fi
for f in $SEAPP_FILES; do $BB umount -l "$f" 2>/dev/null; done
if [ "${ONEOS_GUEST_SEAPP:-1}" = 1 ]; then
    HOST_TYPES="$STAGE/host_sepolicy_types.txt"
    for c in /system/etc/selinux/*.cil /system_ext/etc/selinux/*.cil /product/etc/selinux/*.cil \
        /vendor/etc/selinux/*.cil /odm/etc/selinux/*.cil; do
        case "$c" in *debug*) continue ;; esac
        [ -f "$c" ] && cat "$c"
    done | awk '$1 == "(type" || $1 == "(typealias" { t = $2; sub(/\).*$/, "", t); print t }' | sort -u > "$HOST_TYPES"
    SEAPP_OK=1
    for t in untrusted_app priv_app platform_app system_app app_data_file privapp_data_file system_app_data_file; do
        grep -qx "$t" "$HOST_TYPES" || SEAPP_OK=0
    done
    if [ "$SEAPP_OK" != 1 ]; then
        echo "WARNING: host SELinux types unreadable ($(wc -l < "$HOST_TYPES") found); guest seapp_contexts unchanged"
    else
        for f in $SEAPP_FILES; do
            [ -f "$f" ] || continue
            out="$STAGE/oneos_$(basename "$f")"
            awk -v types="$HOST_TYPES" '
                BEGIN { while ((getline t < types) > 0) known[t] = 1 }
                /^[ \t]*#/ || NF == 0 { print; next }
                {
                    bad = ""; mapped = ""; line = ""
                    for (i = 1; i <= NF; i++) {
                        if ($i ~ /^(domain|type)=/) {
                            k = $i; sub(/=.*$/, "", k); v = $i; sub(/^[a-z]*=/, "", v)
                            if (!(v in known)) {
                                b = v; sub(/_[0-9]+$/, "", b)
                                if (b != v && (b in known)) { $i = k "=" b; mapped = mapped " " v "->" b }
                                else bad = bad " " v
                            }
                        }
                    }
                    if (bad != "") print "# OneOS: host policy lacks" bad ": " $0
                    else if (mapped != "") { print "# OneOS: mapped" mapped; print }
                    else print
                }' "$f" > "$out" || { echo "WARNING: could not rewrite $f; left as is"; continue; }
            chmod 644 "$out"
            $BB chcon u:object_r:seapp_contexts_file:s0 "$out" 2>/dev/null ||
                $BB chcon u:object_r:system_file:s0 "$out" 2>/dev/null || true
            $BB mount --bind "$out" "$f" &&
                echo "Bound $(basename "$f"): $(grep -c '^# OneOS: host policy lacks' "$out") rule(s) with types the host policy lacks commented out, $(grep -c '^# OneOS: mapped' "$out") mapped to their base type"
            echo "    types missing: $(grep '^# OneOS: host policy lacks' "$out" | cut -d: -f2 | sed 's/^ host policy lacks //' | tr ' ' '\n' | sort -u | tr '\n' ' ')"
        done
    fi
fi
# framework_patched.jar: a Pixel guest's framework.jar with One UI's camera
# transaction codes (patches/pixel_camera_abi.py). Listed in guards.txt and
# checked above, so a stage that has the jar binds the one the set was built
# with or does not start.
if [ -f "$STAGE/$CAM_FW" ]; then
    $BB umount -l "$ROOTFS/system/framework/framework.jar" 2>/dev/null || true
    $BB mount --bind "$STAGE/$CAM_FW" "$ROOTFS/system/framework/framework.jar"
    echo "Bound $CAM_FW -> $ROOTFS/system/framework/framework.jar"
    # Experimental One UI 9.5 on One UI 8: the jar stays for its other patches (guest vold name gvld, Privacy
    # Display and engmode off, guards.txt); its camera codes are One UI 9.0's, and nothing opens the camera
    # with them in this session: the camera app is hidden below and guest_props.sh turns the guest's
    # camera service off (config.disable_cameraservice).
    [ "$A17_ON_A16" = 1 ] && [ "$A16_CAMERA" = 0 ] && echo "Experimental One UI 9.5 on One UI 8: framework_patched.jar bound for its vold, Privacy Display and engmode patches; its One UI 9.0 camera codes stay unused (camera off)"
fi
# telephony-common_patched.jar: the SMS service centre as an international
# number (patches/guest_smsc_international.py; Samsung's radio answers it in
# the modem's AT form). Only built for sets that already bind a patched
# framework.jar, so the boot image is not given up for it alone. Listed in
# guards.txt and checked above.
# The same jar gets the RILUtils NR capability patch (scripts/coloros-telephony-nr-patch.py
# --telephony-common-pins): ColorOS and the AOSP-based sets (Pixel, Evolution X, Infinity-X,
# LineageOS, PixelOS, Nothing OS, HyperOS, OxygenOS pad) whose shipped jar hash is pinned
# below. Samsung rild answers GET_RADIO_CAPABILITY without NR for every guest. Anything
# not pinned stays as the set shipped it. ONEOS_GUEST_5G=0 or a host without ril.5g_rf keeps it off.
coloros_telephony_nr_expected() (
    case "$1" in
        001e30da48c615bbff4f9053ee56d3cf1c46bbfef450c65c7f4ae60a76aaa557) echo 90be8523e7c4a135d760c4a41e5a76828f8f20b9905bf9ece0d051f6369226cc ;;
        02c58d0373e70193e3fcddc412b2f22bbdaa3512317ac0333fcdc497353e6fdf) echo eb4aae5f25473d557b22482c4d24c34d30be7e2af008ec680e44e37d01ecf2e8 ;;
        02f551487ab656a540140b27ae87d68044f97db4279c115358ae04d9c9f97062) echo 97685b0d5daa29b984a47846874d705e44fe99bd09de29dbd723cd1fbd564d1b ;;
        0967030df0a29ee0f1c1c92e5a89c0c4a1cc2952c6d9ba721007adad8999ea97) echo cca82b4ce1e4a0c5514befc64d7ab6f76c21164ff3042d0d4cd20de766397881 ;;
        0b319b0350e3d787976b298b7d642c2838ac84c241622fe72f77c421e8e76b22) echo 4a1301a465cbd09bae3f1a0c2eb136edb80480fdf8a515c7c09768f3c5499f79 ;;
        19e921d368fafc456472795fbffc8f306734344549bf70fa83bc31c8f011a901) echo 6a40b3ae6a328bff81a767ad320f5dc03bb556d8779949ed7c3754ef664c845c ;;
        1ec65792c8d21a5f8e6124df6bfcf85e6c107120ca306cb229a54ad7b1e7c730) echo b879e7f49ed7c1489ac3246c9bbad687aa01c7a5500f331de5f49585bb65e12c ;;
        34bec0671259777da74a17bad23a4499c623887082e2c08118451020feffa877) echo 09bba7e45e1b83c70a15da1fd82ab88f4978a9fde3518ae281582fddc0059e97 ;;
        48f1c98d6bdd26249419047cc58aaa6683d270c65c30de83dd4e01dbbeed5bd1) echo 4bae1b1adab4f748b3efbd6cf8ccdad44a0c17886d871b2ba2d5a8525cd4fe5b ;;
        5c6ab0096ec94cdbb20c40aec9b3fef91dd7c26e81537db7f8e540294656285c) echo e136070c63e1c9a85ca27cea4778cd412947d133e5bef97d71c5570c438db664 ;;
        728899fa4aad11e3bae3b268ed0ef123ec2d70d6b123b39ee0659c7d7cb5de18) echo 4acc6bddf4259a87e853a1e7dd74fe0e732039cca43790089c7719b4a2f023ea ;;
        7b3d3be02077319a6adfe402d6c08e1ce8418ec4cb41a96b21d46021cf1d870e) echo 64cac914979e7ee4506d1a122c4c7e3be1dc24d7ffbcd006879bb248c2b9efbb ;;
        a743c5cb3463ca107338032fff71e75b784e17325338c045b4de84c2b80467d9) echo 6b246570dbbb124c14c98d039c61495c57586b92140c8146e0f7e24f36a5372a ;;
        a7d347f9df7669929bec0ea6ac5cfccf5b0518f268f3456f8985599347234c65) echo 11ca5e339335b82d57e4823a645c104ce392a94f7e3e66ef12c3e99cccf3b907 ;;
        ba8a2d9e0bb930e84eb9e2a3d4fb8e97788f70e6e4fa317f7512d39a1de6fed0) echo c89718daa73a44c76600f5cf4a2712db65390cc338b3f2a8517b29a5beb205ab ;;
        c5b50fd7fefe21988c8f920aa68dcd81e7b826cd0abe5b7509c999d6d8f0cdf2) echo 34c975a3128e4b3792dcf630b6bbf46e560e26e43c12c497030ad66ca6a90f98 ;;
        d866a4fa828d99d9964390d41a27147cc506069e3ccea0125792656f318e5d05) echo 65c129a98604f43b96e5708a587da1c528bc96017909bc1aaf26029c83c79509 ;;
        f91a0e15d5d21c7476258b058264b24cf5dc1788b555a43c64629f50bcfd0038) echo 6b3165639612fec06f2ffe5c88d0067a73d24da3ddda1487c227bb29cb33ff21 ;;
        *) return 1 ;;
    esac
)
coloros_telephony_nr_patch() ( # <pinned jar> <temporary JAR>
    case "$($BB sha256sum "$1" | cut -d' ' -f1)" in
        001e30da48c615bbff4f9053ee56d3cf1c46bbfef450c65c7f4ae60a76aaa557)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\053\112\144\116' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\057\362\101\260\251\024\106\236\362\246\073\156\045\247\377\124\131\140\066\003\214\073\255\354' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3087130 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3087318 conv=notrunc 2>/dev/null &&
            printf '\053\112\144\116' | $BB dd of="$2" bs=1 seek=5581956 conv=notrunc 2>/dev/null || return 1
            expected=90be8523e7c4a135d760c4a41e5a76828f8f20b9905bf9ece0d051f6369226cc
            ;;
        02c58d0373e70193e3fcddc412b2f22bbdaa3512317ac0333fcdc497353e6fdf)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\127\000\033\372' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\134\127\252\004\261\255\334\035\216\122\271\302\311\041\161\137\247\104\251\215\312\323\116\111' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3085766 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3085954 conv=notrunc 2>/dev/null &&
            printf '\127\000\033\372' | $BB dd of="$2" bs=1 seek=5580456 conv=notrunc 2>/dev/null || return 1
            expected=eb4aae5f25473d557b22482c4d24c34d30be7e2af008ec680e44e37d01ecf2e8
            ;;
        02f551487ab656a540140b27ae87d68044f97db4279c115358ae04d9c9f97062)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\362\042\220\330' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\131\060\017\205\201\363\353\025\353\327\013\031\124\271\137\235\314\132\124\276\041\024\044\312' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3082742 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3082930 conv=notrunc 2>/dev/null &&
            printf '\362\042\220\330' | $BB dd of="$2" bs=1 seek=5575544 conv=notrunc 2>/dev/null || return 1
            expected=97685b0d5daa29b984a47846874d705e44fe99bd09de29dbd723cd1fbd564d1b
            ;;
        0967030df0a29ee0f1c1c92e5a89c0c4a1cc2952c6d9ba721007adad8999ea97)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\306\222\222\063' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\307\214\002\060\122\343\151\306\162\242\304\012\275\244\230\110\330\205\337\306\212\360\175\274' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3131126 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3131314 conv=notrunc 2>/dev/null &&
            printf '\306\222\222\063' | $BB dd of="$2" bs=1 seek=5649456 conv=notrunc 2>/dev/null || return 1
            expected=cca82b4ce1e4a0c5514befc64d7ab6f76c21164ff3042d0d4cd20de766397881
            ;;
        0b319b0350e3d787976b298b7d642c2838ac84c241622fe72f77c421e8e76b22)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\001\273\251\307' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\007\076\072\073\307\104\052\002\323\141\032\012\365\101\325\101\175\261\277\242\261\021\035\114' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3437418 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3437606 conv=notrunc 2>/dev/null &&
            printf '\001\273\251\307' | $BB dd of="$2" bs=1 seek=5781705 conv=notrunc 2>/dev/null || return 1
            expected=4a1301a465cbd09bae3f1a0c2eb136edb80480fdf8a515c7c09768f3c5499f79
            ;;
        19e921d368fafc456472795fbffc8f306734344549bf70fa83bc31c8f011a901)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\035\341\227\360' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\315\051\171\067\130\122\263\055\002\223\123\353\075\034\015\026\331\305\335\366\111\135\325\340' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3354814 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3355002 conv=notrunc 2>/dev/null &&
            printf '\035\341\227\360' | $BB dd of="$2" bs=1 seek=5966866 conv=notrunc 2>/dev/null || return 1
            expected=6a40b3ae6a328bff81a767ad320f5dc03bb556d8779949ed7c3754ef664c845c
            ;;
        1ec65792c8d21a5f8e6124df6bfcf85e6c107120ca306cb229a54ad7b1e7c730)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\221\000\246\334' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\315\204\012\060\261\246\205\246\135\237\330\043\157\017\220\121\237\261\017\302\266\262\022\273' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3089570 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3089758 conv=notrunc 2>/dev/null &&
            printf '\221\000\246\334' | $BB dd of="$2" bs=1 seek=5588476 conv=notrunc 2>/dev/null || return 1
            expected=b879e7f49ed7c1489ac3246c9bbad687aa01c7a5500f331de5f49585bb65e12c
            ;;
        34bec0671259777da74a17bad23a4499c623887082e2c08118451020feffa877)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\345\071\111\137' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\062\225\314\117\245\171\107\353\210\036\132\117\076\351\106\161\211\076\127\364\143\255\217\233' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3143314 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3143502 conv=notrunc 2>/dev/null &&
            printf '\345\071\111\137' | $BB dd of="$2" bs=1 seek=5676850 conv=notrunc 2>/dev/null || return 1
            expected=09bba7e45e1b83c70a15da1fd82ab88f4978a9fde3518ae281582fddc0059e97
            ;;
        48f1c98d6bdd26249419047cc58aaa6683d270c65c30de83dd4e01dbbeed5bd1)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\341\051\000\173' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\325\376\101\352\357\214\156\201\074\260\245\325\240\177\007\221\170\223\351\205\147\314\056\102' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3360214 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3360402 conv=notrunc 2>/dev/null &&
            printf '\341\051\000\173' | $BB dd of="$2" bs=1 seek=5973814 conv=notrunc 2>/dev/null || return 1
            expected=4bae1b1adab4f748b3efbd6cf8ccdad44a0c17886d871b2ba2d5a8525cd4fe5b
            ;;
        5c6ab0096ec94cdbb20c40aec9b3fef91dd7c26e81537db7f8e540294656285c)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\276\317\232\344' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\311\225\165\052\011\050\345\377\237\375\315\070\362\325\151\045\063\263\327\340\273\242\245\013' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3353478 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3353666 conv=notrunc 2>/dev/null &&
            printf '\276\317\232\344' | $BB dd of="$2" bs=1 seek=6045876 conv=notrunc 2>/dev/null || return 1
            expected=e136070c63e1c9a85ca27cea4778cd412947d133e5bef97d71c5570c438db664
            ;;
        728899fa4aad11e3bae3b268ed0ef123ec2d70d6b123b39ee0659c7d7cb5de18)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\036\051\365\302' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\011\222\040\314\170\107\166\261\137\266\317\137\101\005\336\174\235\326\235\037\252\277\276\013' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3359594 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3359782 conv=notrunc 2>/dev/null &&
            printf '\036\051\365\302' | $BB dd of="$2" bs=1 seek=6054472 conv=notrunc 2>/dev/null || return 1
            expected=4acc6bddf4259a87e853a1e7dd74fe0e732039cca43790089c7719b4a2f023ea
            ;;
        7b3d3be02077319a6adfe402d6c08e1ce8418ec4cb41a96b21d46021cf1d870e)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\221\000\246\334' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\315\204\012\060\261\246\205\246\135\237\330\043\157\017\220\121\237\261\017\302\266\262\022\273' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3089570 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3089758 conv=notrunc 2>/dev/null &&
            printf '\221\000\246\334' | $BB dd of="$2" bs=1 seek=5588476 conv=notrunc 2>/dev/null || return 1
            expected=64cac914979e7ee4506d1a122c4c7e3be1dc24d7ffbcd006879bb248c2b9efbb
            ;;
        a743c5cb3463ca107338032fff71e75b784e17325338c045b4de84c2b80467d9)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\062\337\130\276' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\346\014\054\367\026\251\043\256\327\003\056\143\231\252\104\326\357\277\236\320\367\242\043\357' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3131202 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3131390 conv=notrunc 2>/dev/null &&
            printf '\062\337\130\276' | $BB dd of="$2" bs=1 seek=5649588 conv=notrunc 2>/dev/null || return 1
            expected=6b246570dbbb124c14c98d039c61495c57586b92140c8146e0f7e24f36a5372a
            ;;
        a7d347f9df7669929bec0ea6ac5cfccf5b0518f268f3456f8985599347234c65)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\001\273\251\307' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\007\076\072\073\307\104\052\002\323\141\032\012\365\101\325\101\175\261\277\242\261\021\035\114' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3437418 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3437606 conv=notrunc 2>/dev/null &&
            printf '\001\273\251\307' | $BB dd of="$2" bs=1 seek=5781705 conv=notrunc 2>/dev/null || return 1
            expected=11ca5e339335b82d57e4823a645c104ce392a94f7e3e66ef12c3e99cccf3b907
            ;;
        ba8a2d9e0bb930e84eb9e2a3d4fb8e97788f70e6e4fa317f7512d39a1de6fed0)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\200\373\167\276' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\233\202\164\355\045\326\351\326\367\240\073\106\015\011\161\213\322\012\070\060\340\241\127\365' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3084202 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3084390 conv=notrunc 2>/dev/null &&
            printf '\200\373\167\276' | $BB dd of="$2" bs=1 seek=5577208 conv=notrunc 2>/dev/null || return 1
            expected=c89718daa73a44c76600f5cf4a2712db65390cc338b3f2a8517b29a5beb205ab
            ;;
        c5b50fd7fefe21988c8f920aa68dcd81e7b826cd0abe5b7509c999d6d8f0cdf2)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\171\251\330\034' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\334\300\054\144\245\244\116\137\320\142\346\070\105\037\123\121\025\231\205\156\272\107\056\134' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3438778 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3438966 conv=notrunc 2>/dev/null &&
            printf '\171\251\330\034' | $BB dd of="$2" bs=1 seek=5783201 conv=notrunc 2>/dev/null || return 1
            expected=34c975a3128e4b3792dcf630b6bbf46e560e26e43c12c497030ad66ca6a90f98
            ;;
        d866a4fa828d99d9964390d41a27147cc506069e3ccea0125792656f318e5d05)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\221\000\246\334' | $BB dd of="$2" bs=1 seek=111 conv=notrunc 2>/dev/null &&
            printf '\315\204\012\060\261\246\205\246\135\237\330\043\157\017\220\121\237\261\017\302\266\262\022\273' | $BB dd of="$2" bs=1 seek=174 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3089570 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3089758 conv=notrunc 2>/dev/null &&
            printf '\221\000\246\334' | $BB dd of="$2" bs=1 seek=5588476 conv=notrunc 2>/dev/null || return 1
            expected=65c129a98604f43b96e5708a587da1c528bc96017909bc1aaf26029c83c79509
            ;;
        f91a0e15d5d21c7476258b058264b24cf5dc1788b555a43c64629f50bcfd0038)
            { [ "$1" = "$2" ] || cp "$1" "$2"; } &&
            printf '\300\346\115\171' | $BB dd of="$2" bs=1 seek=1290 conv=notrunc 2>/dev/null &&
            printf '\240\160\067\340\022\112\017\262\073\123\025\203\246\226\340\366\213\121\013\165\311\327\167\026' | $BB dd of="$2" bs=1 seek=1353 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3086673 conv=notrunc 2>/dev/null &&
            printf '\070\004\005\000\025\000\010\000\266\004\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000\000' | $BB dd of="$2" bs=1 seek=3086861 conv=notrunc 2>/dev/null &&
            printf '\300\346\115\171' | $BB dd of="$2" bs=1 seek=5564312 conv=notrunc 2>/dev/null || return 1
            expected=6b3165639612fec06f2ffe5c88d0067a73d24da3ddda1487c227bb29cb33ff21
            ;;
        *) return 1 ;;
    esac
    [ "$($BB sha256sum "$2" | cut -d' ' -f1)" = "$expected" ]
)
[ -n "${HOST_5G:-}" ] || {
    HOST_5G=0
    if [ "${ONEOS_GUEST_5G:-1}" = 1 ]; then
        if [ "$(getprop ril.5g_rf 2>/dev/null)" = 1 ] || [ "$(getprop ril.enabled_5g_rf 2>/dev/null)" = 1 ]; then
            HOST_5G=1
        fi
    fi
}
TC_OUT="$STAGE/oneos_telephony_common_patched.jar"
if [ -f "$STAGE/telephony-common_patched.jar" ] && [ -f "$ROOTFS/system/framework/telephony-common.jar" ]; then
    TC_SRC="$STAGE/telephony-common_patched.jar"
    TC_BIND="$TC_SRC"
    if [ "$HOST_5G" = 1 ] && [ ! -L "$TC_SRC" ]; then
        TC_SRC_SHA=$($BB sha256sum "$TC_SRC" 2>/dev/null | cut -d' ' -f1)
        TC_EXP_SHA=$(coloros_telephony_nr_expected "$TC_SRC_SHA" 2>/dev/null || true)
        [ -n "$TC_EXP_SHA" ] || echo "Telephony NR patch: telephony-common_patched.jar $(echo "$TC_SRC_SHA" | cut -c1-12) is not pinned, left as shipped (no NR in allowed network types)"
        if [ -n "$TC_EXP_SHA" ]; then
            TC_FRESH=0
            if [ ! -f "$TC_OUT" ] || [ -L "$TC_OUT" ] ||
               [ "$($BB sha256sum "$TC_OUT" 2>/dev/null | cut -d' ' -f1)" != "$TC_EXP_SHA" ]; then
                rm -f "$TC_OUT"
                TC_TMP=$($BB mktemp "$STAGE/.oneos-tc-nr.XXXXXX")
                TC_OK=0
                if [ -n "$TC_TMP" ] && coloros_telephony_nr_patch "$TC_SRC" "$TC_TMP"; then
                    TC_OK=1
                fi
                if [ "$TC_OK" = 1 ]; then
                    mv -f "$TC_TMP" "$TC_OUT" && TC_FRESH=1
                else
                    [ -z "$TC_TMP" ] || rm -f "$TC_TMP"
                fi
            fi
            if [ -f "$TC_OUT" ] && [ ! -L "$TC_OUT" ] &&
               [ "$($BB sha256sum "$TC_OUT" 2>/dev/null | cut -d' ' -f1)" = "$TC_EXP_SHA" ]; then
                chmod 644 "$TC_OUT"
                $BB chcon u:object_r:system_file:s0 "$TC_OUT" 2>/dev/null || true
                if [ "$TC_FRESH" = 1 ]; then
                    rm -f "$STAGE"/data/dalvik-cache/*/*telephony-common* \
                          "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/*telephony-common* \
                          "$STAGE"/data/misc/apexdata/com.android.art/dalvik-cache/*/boot.* \
                          "$STAGE"/data/misc/apexdata/com.android.art/cache-info.xml \
                          "$STAGE"/data/misc/apexdata/com.android.art/oneos_jars 2>/dev/null || true
                fi
                TC_BIND="$TC_OUT"
            fi
        fi
    else
        rm -f "$TC_OUT"
    fi
    $BB umount -l "$ROOTFS/system/framework/telephony-common.jar" 2>/dev/null || true
    $BB mount --bind "$TC_BIND" "$ROOTFS/system/framework/telephony-common.jar"
    if [ "$TC_BIND" = "$TC_OUT" ]; then
        echo "Bound oneos_telephony_common_patched.jar -> $ROOTFS/system/framework/telephony-common.jar (RILUtils NR capability)"
        echo "Telephony NR patch: on (RILUtils.convertHalRadioCapability ORs NR 0x80000 into the radio capability)"
    else
        [ "$HOST_5G" = 1 ] || echo "Telephony NR patch: off (ONEOS_GUEST_5G=0 or the host has no ril.5g_rf / ril.enabled_5g_rf)"
        echo "Bound telephony-common_patched.jar -> $ROOTFS/system/framework/telephony-common.jar"
    fi
else
    rm -f "$TC_OUT"
fi
# libcamera_client_patched.so, libcameracompatbilityinfo_patched.so: the guest's
# native camera client (legacy camera API, NDK camera2) with One UI's codes
# (patches/pixel_camera_native.py); guards.txt lists them, checked above.
# libsensorservice_patched.so (vivo OriginOS): One UI's light and hinge events as
# scalars (make-overlays.sh; system_server aborted on the first one).
for pair in $CAM_CL:libcamera_client.so ${CAM_CI:+$CAM_CI:libcameracompatbilityinfo.so} \
            libsensorservice_patched.so:libsensorservice.so \
            libstagefright_patched.so:libstagefright.so; do
    # Experimental One UI 9.5 on One UI 8: these carry One UI 9.0's camera codes, never sent to One UI 8's cameraserver
    # while the camera is off. 0.5.42: with the camera on (A16_CAMERA, framework_patched_oneui8.jar) they are bound:
    # the native client's getCameraVendorTagDescriptor (11) and getCameraVendorTagCache (12) are One UI 8's numbers
    # as well, and without them Samsung's CameraServiceWorker took system_server down at boot phase 600 ("Failure
    # to set up global vendor tags", S22 Ultra a00336a3, 0.5.40: the image's library sent 9.5's 12 and 13).
    if [ "$A17_ON_A16" = 1 ] && [ "$A16_CAMERA" = 0 ]; then
        case "${pair%%:*}" in libcamera*)
            [ -f "$STAGE/${pair%%:*}" ] && echo "Experimental One UI 9.5 on One UI 8: ${pair%%:*} not bound (One UI 9.0's camera codes; the camera is off)"
            continue ;;
        esac
    fi
    if [ -f "$STAGE/${pair%%:*}" ]; then
        $BB umount -l "$ROOTFS/system/lib64/${pair#*:}" 2>/dev/null || true
        $BB mount --bind "$STAGE/${pair%%:*}" "$ROOTFS/system/lib64/${pair#*:}"
        echo "Bound ${pair%%:*} -> $ROOTFS/system/lib64/${pair#*:}"
    fi
done
# 0.5.45 (Tab S9 FE+ 0dbe56e0, ColorOS 17): the S Pen was a mouse pointer. Samsung's digitizer (sec_e-pen)
# has no INPUT_PROP_DIRECT and One UI ships no .idc for it (One UI's own InputReader knows it); AOSP's
# InputReader then makes it an indirect pointer (Touch Input Mapper mode POINTER, sources MOUSE | STYLUS).
# An input device configuration in the guest's /data/system/devices/idc (searched after /system, /odm and
# /vendor) makes it a direct pen on the built-in panel. One UI images keep Samsung's handling.
PIDC=$STAGE/data/system/devices/idc/sec_e-pen.idc
rm -f "$PIDC"
if [ "$ONEUI95_IMAGE" != 1 ] && grep -q '^N: Name="sec_e-pen"$' /proc/bus/input/devices 2>/dev/null; then
    mkdir -p "${PIDC%/*}" && chown 1000:1000 "$STAGE/data/system/devices" "${PIDC%/*}" &&
        printf '# OneOS: the S Pen as a direct stylus on the built-in panel\ndevice.internal = 1\ntouch.deviceType = touchScreen\ntouch.orientationAware = 1\n' > "$PIDC" &&
        chown 1000:1000 "$PIDC" && chmod 644 "$PIDC" &&
        $BB chcon -R u:object_r:system_data_file:s0 "$STAGE/data/system/devices" 2>/dev/null
    [ -f "$PIDC" ] && echo "S Pen: sec_e-pen.idc in the guest's /data/system/devices/idc (a direct pen, not a mouse pointer)"
fi
# Fingerprint and face unlock from One UI's own enrolments (0.5.18, owner: "if we cant give alternate fix for
# fp/face we have to take from OneUI"; from vdcoolok's pull request #152 branch). Only the lists (names and ids)
# are copied; the templates stay in the phone's secure hardware. The guest's services.jar never removes a
# template (guest_no_biometric_cleanup.py, guest_no_biometric_remove.py). Off by default since the A36 test (0.5.17):
# its in-display sensor needs SystemUI's UDFPS events in the Samsung way ("onUdfpsUiEvent received during client:
# null", 3 touches acquired, none matched). ONEOS_GUEST_BIOMETRICS=1: on.
# Only a set whose services.jar refuses removals copies the lists: a guest that lists One UI's fingerprints
# without it would delete one from the phone when "Delete" is tapped. Every other set keeps its empty lists.
# 0.5.56: the guest's own fingerprints (patches/guest_fp_own.py: a throwaway secure user, One UI's never touched), on
# by default for a set whose services.jar carries it (guards.txt names the patch). ONEOS_GUEST_FP_OWN=0 turns it off:
# the guest then borrows One UI's enrolments, as before. The flag lives in the guest's data, read by OneOSGuestFp.
# 0.5.56 (owner, 12-01: "guest only ofcourse!!!!"): on every sensor, optical, ultrasonic and side-key alike, so the
# fingerprint works in the guest the same way on every phone (proven on the A36's optical sensor; ultrasonic and
# side-key untested). ONEOS_GUEST_FP_OWN=0 turns it off: the guest then borrows One UI's enrolments.
# One UI 9.5 sets (oneui95, oneui95-f8): make-overlays.sh applies guest_fp_own.py to their services.jar too, but
# their guards.txt was written before it named the patch, so the guest kept borrowing One UI's enrolments, which
# its own screen lock (guest_local_lock) cannot use (owner 12-03: "fingerprint ... in guestOS on 9.5 like evoX").
# For those, the services.jar bound above is checked for the helper class instead.
FPO_FLAG="$STAGE/data/system/oneos_guest_fp_own"
FPO_DEF=1
FPO_JAR=0
grep -q 'patches/guest_fp_own.py' "$STAGE/guards.txt" 2>/dev/null && FPO_JAR=1
if [ $FPO_JAR = 0 ] && [ "$ONEUI95_IMAGE" = 1 ] && [ -f "$guarded_services" ] &&
   $BB unzip -p "$guarded_services" classes.dex classes2.dex classes3.dex classes4.dex classes5.dex 2>/dev/null |
       grep -q -a 'Lcom/android/server/locksettings/OneOSGuestFp;'; then
    FPO_JAR=1
fi
# 0.5.71 (R2988, Galaxy S23 FE): only on a phone whose fingerprint HAL is AIDL. A HIDL-only sensor (Samsung's
# ISehBiometricsFingerprint@3.0, reached through Android's HIDL-to-AIDL adapter) ignores the throwaway user: the
# guest's session listed One UI's template, its start-up cleanup deleted it (One UI lost its fingerprint) and
# system_server aborted in RemovalClient.onRemoved. Such a phone borrows One UI's prints with both removal guards
# on, whatever ONEOS_GUEST_FP_OWN says. No answer from servicemanager counts as HIDL (the safe side).
# 0.5.72: a set whose services.jar carries patches/guest_fp_own_hidl.py gives the HIDL path its own group (90, in
# /data/vendor/biometrics/fp/User_90, as One UI keeps Secure Folder's in group 150): the guest enrols its own there.
# data/system/oneos_guest_fp_hidl tells OneOSGuestFp so; both removal guards stay on (nothing removable from the sensor).
FPO_HIDL=0
if [ $FPO_JAR = 1 ] &&
   ! /system/bin/service check android.hardware.biometrics.fingerprint.IFingerprint/default 2>/dev/null | grep -q ': found$'; then
    if grep -q 'patches/guest_fp_own_hidl.py' "$STAGE/guards.txt" 2>/dev/null; then
        FPO_HIDL=1
        echo "Guest biometrics: HIDL fingerprint HAL: the guest's own prints in group 90, removal guards on (guest_fp_own_hidl)"
    else
        FPO_JAR=0
        echo "Guest biometrics: no AIDL fingerprint HAL (HIDL sensor): the guest borrows One UI's prints, never its own"
    fi
fi
FPO_HIDL_FLAG="$STAGE/data/system/oneos_guest_fp_hidl"
if [ $FPO_HIDL = 1 ]; then
    if [ ! -f "$FPO_HIDL_FLAG" ] && [ ! -L "$FPO_HIDL_FLAG" ]; then
        mkdir -p "$STAGE/data/system" && : > "$FPO_HIDL_FLAG" && chown 1000:1000 "$FPO_HIDL_FLAG" 2>/dev/null &&
            chmod 644 "$FPO_HIDL_FLAG" && $BB chcon u:object_r:system_data_file:s0 "$FPO_HIDL_FLAG" 2>/dev/null
        # Whatever the guest listed before named templates in One UI's group 0 (borrowed, or enrolled there by the
        # R2988 build): the guest starts its own list empty in group 90.
        fph_old=$(ls "$STAGE"/data/system/users/0/settings_fingerprint*.xml 2>/dev/null | wc -l)
        rm -f "$STAGE"/data/system/users/0/settings_fingerprint*.xml
        [ "$fph_old" -gt 0 ] && echo "Guest biometrics: the guest's earlier fingerprint list removed ($fph_old file(s)); add fingerprints in the guest"
    fi
    # The HAL's folder for group 90, made like One UI's User_0 (or its parent if User_0 is absent); never through a link.
    for FPH in /data/vendor/biometrics/fp /data/vendor/biometrics/info; do
        [ -d "$FPH" ] && [ ! -L "$FPH" ] && [ ! -L "$FPH/User_90" ] && [ ! -d "$FPH/User_90" ] || continue
        FPH_REF="$FPH"; [ -d "$FPH/User_0" ] && [ ! -L "$FPH/User_0" ] && FPH_REF="$FPH/User_0"
        mkdir "$FPH/User_90" && chown "$(stat -c %u:%g "$FPH_REF")" "$FPH/User_90" &&
            chmod "$(stat -c %a "$FPH_REF")" "$FPH/User_90" &&
            $BB chcon "$(ls -Zd "$FPH_REF" | awk '{print $1}')" "$FPH/User_90" 2>/dev/null
        echo "Guest biometrics: $FPH/User_90 made for the guest's group ($(ls -ldZ "$FPH/User_90" 2>/dev/null | awk '{print $1, $3, $4, $5}'))"
    done
elif [ ! -L "$FPO_HIDL_FLAG" ]; then
    rm -f "$FPO_HIDL_FLAG"
fi
if [ $FPO_JAR = 1 ] && [ "${ONEOS_GUEST_FP_OWN:-$FPO_DEF}" = 1 ]; then
    if [ ! -f "$FPO_FLAG" ] && [ ! -L "$FPO_FLAG" ]; then
        mkdir -p "$STAGE/data/system" && : > "$FPO_FLAG" && chown 1000:1000 "$FPO_FLAG" 2>/dev/null &&
            chmod 644 "$FPO_FLAG" && $BB chcon u:object_r:system_data_file:s0 "$FPO_FLAG" 2>/dev/null
        # First start with the guest's own fingerprints: the list it holds is One UI's, copied at earlier starts
        # (names and ids of templates under One UI's user, not the throwaway one), so it goes; the guest enrols anew.
        if [ -f "$FPO_FLAG" ]; then
            fpo_old=$(ls "$STAGE"/data/system/users/0/settings_fingerprint*.xml 2>/dev/null | wc -l)
            rm -f "$STAGE"/data/system/users/0/settings_fingerprint*.xml
            [ "$fpo_old" -gt 0 ] && echo "Guest biometrics: One UI's borrowed fingerprint list removed ($fpo_old file(s)); add fingerprints in the guest"
        fi
    fi
    # Samsung's biometric HALs run in One UI's mount namespace and store the throwaway user's data in
    # /data/vendor_de/90/{facedata,fpdata}, which no one creates for a user One UI does not have: face-service failed
    # setStorePath with ENOENT and FaceStartUserClient spun the BiometricScheduler ~1600 times a second (ColorOS, the
    # S25 Ultra/S26 Ultra/S24 FE heat: ~17k FaceStartUserClient lines in 90 s; PR #456, Energobro). Made like
    # One UI's own /data/vendor_de/0.
    # PR #456 follow-up: never through a symlink.
    if [ -d /data/vendor_de/0 ] && [ ! -L /data/vendor_de/90 ] && [ ! -L /data/vendor_de/90/facedata ] && [ ! -L /data/vendor_de/90/fpdata ] &&
       { [ ! -d /data/vendor_de/90/facedata ] || [ ! -d /data/vendor_de/90/fpdata ]; }; then
        mkdir -p /data/vendor_de/90/facedata /data/vendor_de/90/fpdata 2>/dev/null &&
            chown 0:0 /data/vendor_de/90 && chmod 771 /data/vendor_de/90 &&
            chown 1000:1000 /data/vendor_de/90/facedata /data/vendor_de/90/fpdata &&
            chmod 700 /data/vendor_de/90/facedata /data/vendor_de/90/fpdata
        $BB chcon u:object_r:vendor_data_file:s0 /data/vendor_de/90 2>/dev/null
        $BB chcon u:object_r:face_vendor_data_file:s0 /data/vendor_de/90/facedata 2>/dev/null
        $BB chcon u:object_r:fingerprint_vendor_data_file:s0 /data/vendor_de/90/fpdata 2>/dev/null
        echo "Guest biometrics: /data/vendor_de/90 made for the throwaway user ($(ls -d /data/vendor_de/90/* 2>/dev/null | tr '\n' ' '))"
    fi
    # One set of throwaway-user biometrics per guest image. Samsung's HALs keep user 90's faces and prints in the same
    # folders for every guest, and each template is tied to the secure state of the image that enrolled it. A36 12-07:
    # ColorOS face unlock never compared a frame: the face HAL loads every template first, and the TA refused the one
    # Pixel 18 had enrolled on 12-06 (sendTemplate faceId(1) -2023, initAuthenticate failed); moving it out and
    # restarting the HAL, then enrolling again, made ColorOS's own face unlock work. So the last image's folders go to
    # /data/local/oneos_bio/<image>/ and this image's come back (whole folders: one /data, owner, mode and label kept).
    # The HALs keep their lists in memory, so they restart when anything moved. The sensor calibration
    # (/data/vendor/biometrics/meta) is the phone's and stays. ONEOS_GUEST_BIO_PER_IMAGE=0 keeps one shared set.
    BIO_IMG=$(sed -n 's/^  "image": "\([A-Za-z0-9._-]*\)",$/\1/p' "$STAGE/.oneos_stage" 2>/dev/null | head -n 1)
    BIO_KEEP=/data/local/oneos_bio
    if [ "${ONEOS_GUEST_BIO_PER_IMAGE:-1}" = 1 ] && [ -n "$BIO_IMG" ]; then
        mkdir -p "$BIO_KEEP" && chmod 700 "$BIO_KEEP"
        BIO_CUR=$(cat "$BIO_KEEP/current" 2>/dev/null)
        BIO_MOVED=0
        if [ -z "$BIO_CUR" ]; then
            # First session with per-image sets: what is there now is taken as this image's.
            echo "$BIO_IMG" > "$BIO_KEEP/current"
            echo "Guest biometrics: user 90's faces and prints now kept per image (these count as $BIO_IMG's)"
        elif [ "$BIO_CUR" != "$BIO_IMG" ]; then
            BIO_OK=1
            for slot in vendor_de/90/facedata vendor_de/90/fpdata vendor/biometrics/fp/User_90 vendor/biometrics/info/User_90; do
                live=/data/$slot; name=$(echo "$slot" | tr '/' '_')
                [ -L "$live" ] && { BIO_OK=0; echo "!!! Guest biometrics: $live is a link; per-image sets left alone"; break; }
                if [ -d "$live" ]; then
                    lab=$(ls -Zd "$live" 2>/dev/null | awk '{print $1}'); own=$(stat -c %u:%g "$live"); mode=$(stat -c %a "$live")
                    mkdir -p "$BIO_KEEP/$BIO_CUR" && rm -rf "$BIO_KEEP/$BIO_CUR/$name" &&
                        mv "$live" "$BIO_KEEP/$BIO_CUR/$name" || { BIO_OK=0; echo "!!! Guest biometrics: could not put away $live"; break; }
                    if [ -d "$BIO_KEEP/$BIO_IMG/$name" ]; then
                        mv "$BIO_KEEP/$BIO_IMG/$name" "$live"
                    else
                        mkdir "$live" && chown "$own" "$live" && chmod "$mode" "$live" && $BB chcon "$lab" "$live" 2>/dev/null
                    fi
                    [ -d "$live" ] || { BIO_OK=0; echo "!!! Guest biometrics: $live missing after the swap"; break; }
                    BIO_MOVED=1
                fi
            done
            if [ $BIO_OK = 1 ]; then
                echo "$BIO_IMG" > "$BIO_KEEP/current"
                echo "Guest biometrics: $BIO_CUR's faces and prints put away, $BIO_IMG's own in place"
            fi
        fi
        # 0.5.77 (owner's A36, ColorOS, 12-14): the guest's face list (its settings_face.xml) had lost the 12-07 face while
        # the face HAL's folder kept 1tmpl.dat; the new enrolment became face 2, and every unlock stopped at face 1
        # ("sendTemplate faceId(1) failed result=-2023", initAuthenticate failed, no frame compared). A template the
        # guest's list does not name is set aside under $BIO_KEEP/orphans (kept, not deleted) and the HAL restarts.
        FXML="$STAGE/data/system/users/0/settings_face.xml"
        FDIR=/data/vendor_de/90/facedata
        if [ -f "$FXML" ] && [ ! -L "$FXML" ] && [ -d "$FDIR" ] && [ ! -L "$FDIR" ] && grep -q '<faces' "$FXML" 2>/dev/null; then
            fids=" $(sed -n 's/.*faceId="\([0-9]*\)".*/\1/p' "$FXML" | tr '\n' ' ')"
            for t in "$FDIR"/*tmpl.dat; do
                [ -f "$t" ] && [ ! -L "$t" ] || continue
                n=$(basename "$t" tmpl.dat)
                case "$n" in ''|*[!0-9]*) continue ;; esac
                case "$fids" in *" $n "*) continue ;; esac
                mkdir -p "$BIO_KEEP/orphans" && mv "$t" "$BIO_KEEP/orphans/${BIO_IMG}-$(date +%m%d%H%M)-$n.tmpl.dat" &&
                    BIO_MOVED=1 && echo "Guest biometrics: face $n set aside (not in $BIO_IMG's face list; it would block every face unlock)"
            done
        fi
        if [ $BIO_MOVED = 1 ]; then
            for svc in $(getprop | grep -E '^\[init\.svc_debug_pid\.[^]]*(face|finger|biometric)[^]]*\]: \[[0-9]+\]$' |
                         sed 's/^\[init\.svc_debug_pid\.\([^]]*\)\]: \[\([0-9]*\)\]$/\1:\2/'); do
                kill "${svc##*:}" 2>/dev/null && echo "Guest biometrics: ${svc%%:*} restarted (reads $BIO_IMG's lists)"
            done
        fi
    fi
    echo "Guest biometrics: the guest enrols its own fingerprints (throwaway secure user; ONEOS_GUEST_FP_OWN=0: One UI's)"
elif [ ! -L "$FPO_FLAG" ]; then
    rm -f "$FPO_FLAG"
fi
# The guest's own faces in the phone's face HAL, under the same throwaway secure user (patches/hyperos_face_own.py;
# HyperOS 4 Global, whose face unlock is the framework's face service). Only with the fingerprint flag: the
# enrolment's token is that user's. ONEOS_GUEST_FACE_OWN=0 turns it off (no face unlock in the guest then).
FCO_FLAG="$STAGE/data/system/oneos_guest_face_own"
if [ -f "$FPO_FLAG" ] && [ ! -L "$FPO_FLAG" ] && grep -q 'patches/hyperos_face_own.py' "$STAGE/guards.txt" 2>/dev/null &&
   [ "${ONEOS_GUEST_FACE_OWN:-1}" = 1 ]; then
    if [ ! -f "$FCO_FLAG" ] && [ ! -L "$FCO_FLAG" ]; then
        : > "$FCO_FLAG" && chown 1000:1000 "$FCO_FLAG" 2>/dev/null &&
            chmod 644 "$FCO_FLAG" && $BB chcon u:object_r:system_data_file:s0 "$FCO_FLAG" 2>/dev/null
    fi
    # Samsung's face HAL keeps a user's faces in /data/vendor_de/<user>/facedata and gives no session without that
    # folder ("setStorePath: mStorePath(/data/vendor_de/90/facedata) ... No such file or directory", S26 Ultra
    # 2026-12-03; the guest's system_server then died on the null session). vold makes it for Android users only,
    # and the throwaway user is none: made here once, with user 0's owners, modes and labels. Nothing of user 0's
    # is read or changed. (The fingerprint HAL makes its own User_90 folder.)
    FCO_DIR=/data/vendor_de/90
    if [ -d /data/vendor_de/0/facedata ] && [ ! -L /data/vendor_de/0 ] && [ ! -L /data/vendor_de/0/facedata ] &&
       [ ! -L "$FCO_DIR" ] && [ ! -L "$FCO_DIR/facedata" ] && [ ! -d "$FCO_DIR/facedata" ]; then
        mkdir -p "$FCO_DIR/facedata" &&
            chown "$(stat -c '%u:%g' /data/vendor_de/0)" "$FCO_DIR" && chmod "$(stat -c '%a' /data/vendor_de/0)" "$FCO_DIR" &&
            $BB chcon "$(stat -c '%C' /data/vendor_de/0)" "$FCO_DIR" &&
            chown "$(stat -c '%u:%g' /data/vendor_de/0/facedata)" "$FCO_DIR/facedata" &&
            chmod "$(stat -c '%a' /data/vendor_de/0/facedata)" "$FCO_DIR/facedata" &&
            $BB chcon "$(stat -c '%C' /data/vendor_de/0/facedata)" "$FCO_DIR/facedata" &&
            echo "Guest biometrics: $FCO_DIR/facedata made for the phone's face HAL (the guest's faces, apart from user 0's)" ||
            echo "Guest biometrics: could not make $FCO_DIR/facedata; the face HAL will give the guest no session"
    fi
    echo "Guest biometrics: the guest enrols its own faces (throwaway secure user; ONEOS_GUEST_FACE_OWN=0: off)"
elif [ ! -L "$FCO_FLAG" ]; then
    rm -f "$FCO_FLAG"
fi
# One UI 9.5: Samsung Camera's Voice control off once per guest. Its voice commands keep a microphone stream open while
# the camera runs, and where the phone's audio HAL allows one stream on its main input (A36 12-03: AHAL "port id 11 has
# already reached maximum allowed opened stream count: 1"), video recording then failed (AudioRecord -38, "Fail to prepare
# media recorder"). Only an existing preferences file is changed, in place (the camera app keeps owning it); turned back
# on in the camera, it stays on. ONEOS_GUEST_CAMERA_VOICE=1 leaves it alone.
CAMP="$STAGE/data/user/0/com.sec.android.app.camera/shared_prefs/com.sec.android.app.camera_preferences.xml"
CAMV="$STAGE/data/.oneos-camera-voice-off"
if [ "$ONEUI95_IMAGE" = 1 ] && [ "${ONEOS_GUEST_CAMERA_VOICE:-0}" != 1 ] && [ ! -e "$CAMV" ] &&
   [ -f "$CAMP" ] && [ ! -L "$CAMP" ] && grep -q '</map>' "$CAMP"; then
    camt="$STAGE/.oneos-camp.tmp"
    if grep -q 'name="voice_control"' "$CAMP"; then
        sed 's#<string name="voice_control">[^<]*</string>#<string name="voice_control">0</string>#' "$CAMP" > "$camt"
    else
        sed 's#</map>#    <string name="voice_control">0</string>\n</map>#' "$CAMP" > "$camt"
    fi
    if grep -q '<string name="voice_control">0</string>' "$camt" && grep -q '</map>' "$camt"; then
        cat "$camt" > "$CAMP" && : > "$CAMV" && echo "One UI 9.5: Samsung Camera's Voice control off (video recording needs the microphone; once per guest)"
    else
        echo "!!! One UI 9.5: Samsung Camera's Voice control left as it is (preferences not in the expected form)"
    fi
    rm -f "$camt"
fi
# 0.5.56: Samsung Smart Switch has no use in a guest (owner: "always coming installed in guest OS ... Have to always
# uninstall it"): its APK folder outlived an uninstall in the guest's /data/app and the package manager installed it
# again at the next start. Removed before the guest boots; One UI's own copy is not touched.
# ONEOS_GUEST_KEEP_SMART_SWITCH=1 keeps it.
if [ "${ONEOS_GUEST_KEEP_SMART_SWITCH:-0}" != 1 ]; then
    ssw=0
    for d in "$STAGE"/data/app/*/com.sec.android.easyMover-* "$STAGE"/data/app/com.sec.android.easyMover-*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        rm -rf "$d" && ssw=$((ssw + 1))
        rmdir "${d%/*}" 2>/dev/null
    done
    [ $ssw -gt 0 ] && echo "Smart Switch: removed from the guest ($ssw APK folder(s); ONEOS_GUEST_KEEP_SMART_SWITCH=1 keeps it)"
fi
if [ "${ONEOS_GUEST_BIOMETRICS:-1}" = 1 ] && grep -q '^# biometric-remove guard' "$STAGE/guards.txt" 2>/dev/null; then
    # ColorOS can only use the biometrics the phone's TEE already holds. Enrolling
    # inside the guest needs a HardwareAuthToken, and the guest has no gatekeeper
    # to mint one (its PIN is verified locally), so ColorOS's "Add" does nothing.
    # Carry One UI's enrollment metadata across instead: the templates never leave
    # the TEE, and no credential, gatekeeper handle or SP blob is read.
    #
    # The file name is the image's choice, so both are written. AOSP's
    # FingerprintProvider reads settings_fingerprint_<sensorId>.xml (One UI writes
    # _0, and MIUI migrates a legacy file to that name); ColorOS reads the legacy
    # settings_fingerprint.xml. Same content, two names, mirror semantics: a print
    # removed in One UI is removed here.
    BIO_DST=$STAGE/data/system/users/0
    mkdir -p "$BIO_DST" || true
    # 0.5.56: a guest that enrols its own fingerprints (ONEOS_GUEST_FP_OWN, patches/guest_fp_own.py: templates under
    # the throwaway secure user 90) keeps its own list. Replacing it with One UI's at every start erased the guest's
    # enrolment from its Settings (owner, A36 Evolution X: "there is no fingerprint saved" after an update + switch).
    bio=0
    if [ -f "$STAGE/data/system/oneos_guest_fp_own" ] && [ ! -L "$STAGE/data/system/oneos_guest_fp_own" ]; then
        echo "Guest biometrics: the guest's own fingerprints kept (ONEOS_GUEST_FP_OWN; One UI's list not carried)"
    else
        rm -f "$BIO_DST"/settings_fingerprint*.xml
        bio=0
        for f in /data/system/users/0/settings_fingerprint*.xml; do
            [ -f "$f" ] || continue
            out=${f##*/}
            cp -f "$f" "$BIO_DST/$out" &&
                chown 1000:1000 "$BIO_DST/$out" 2>/dev/null &&
                chmod 644 "$BIO_DST/$out" 2>/dev/null &&
                $BB chcon -h u:object_r:system_data_file:s0 "$BIO_DST/$out" 2>/dev/null
            bio=$((bio + 1))
        done
        # The legacy name: sensor 0's file when One UI writes the numbered name, else
        # the phone's own legacy file when it does not.
        if [ -f /data/system/users/0/settings_fingerprint_0.xml ]; then
            cp -f /data/system/users/0/settings_fingerprint_0.xml "$BIO_DST/settings_fingerprint.xml" &&
                chown 1000:1000 "$BIO_DST/settings_fingerprint.xml" 2>/dev/null &&
                chmod 644 "$BIO_DST/settings_fingerprint.xml" 2>/dev/null &&
                $BB chcon -h u:object_r:system_data_file:s0 "$BIO_DST/settings_fingerprint.xml" 2>/dev/null &&
                bio=$((bio + 1))
        elif [ -f /data/system/users/0/settings_fingerprint.xml ] && [ ! -f "$BIO_DST/settings_fingerprint_0.xml" ]; then
            cp -f /data/system/users/0/settings_fingerprint.xml "$BIO_DST/settings_fingerprint_0.xml" &&
                chown 1000:1000 "$BIO_DST/settings_fingerprint_0.xml" 2>/dev/null &&
                chmod 644 "$BIO_DST/settings_fingerprint_0.xml" 2>/dev/null &&
                $BB chcon -h u:object_r:system_data_file:s0 "$BIO_DST/settings_fingerprint_0.xml" 2>/dev/null &&
                bio=$((bio + 1))
        fi
    fi
    # 0.5.35: a system with its own camera face unlock (PixelOS's ParanoidSense, co.aospa.sense: its faces are in its
    # own app data, not the phone's secure hardware) keeps its own face list; One UI's would be the wrong faces, and the
    # removal below deleted the guest's list at every start (owner, A36 PixelOS: face unlock set up, gone after a return
    # to One UI, the face data itself still in app_faceunlock_data).
    FACE_OWN=0
    # 0.5.56: Evolution X ships the same ParanoidSense (co.aospa.sense) as priv-app/FaceUnlock; its face list was
    # deleted at every start the same way (owner, A36: "Face works. But it will remain saved after a reboot?").
    for d in "$ROOTFS"/system/system_ext/priv-app/ParanoidSense "$ROOTFS"/system_ext/priv-app/ParanoidSense "$ROOTFS"/system/product/priv-app/ParanoidSense \
             "$ROOTFS"/system/system_ext/priv-app/FaceUnlock "$ROOTFS"/system_ext/priv-app/FaceUnlock "$ROOTFS"/system/product/priv-app/FaceUnlock; do
        [ -d "$d" ] && FACE_OWN=1
    done
    [ $FACE_OWN = 1 ] && echo "Guest biometrics: the system's own face unlock (ParanoidSense) keeps its face list"
    # A guest that enrols its own faces in the face HAL (ONEOS_GUEST_FACE_OWN, patches/hyperos_face_own.py) keeps its
    # own list too: One UI's are another user's templates there.
    # 0.5.57: a guest whose services.jar opens Samsung's face HAL under its throwaway user (patches/guest_face_own.py,
    # with its own fingerprints on: ColorOS) enrols its own face there and keeps that list; One UI's faces are user
    # 0's and would never match in it (owner, 12-01: "guest only ofcourse!!!!").
    if [ $FACE_OWN = 0 ] && [ -f "$STAGE/data/system/oneos_guest_face_own" ] && [ ! -L "$STAGE/data/system/oneos_guest_face_own" ]; then
        FACE_OWN=1
        echo "Guest biometrics: the guest's own faces kept (ONEOS_GUEST_FACE_OWN; One UI's list not carried)"
    elif [ $FACE_OWN = 0 ] && [ -f "$FPO_FLAG" ] && grep -q 'patches/guest_face_own.py' "$STAGE/guards.txt" 2>/dev/null; then
        FACE_OWN=1
        echo "Guest biometrics: the guest enrols its own face (throwaway secure user) and keeps its face list"
    fi
    _fd_has=0
    for _fd in /data/vendor_de/90/facedata/*; do
        [ -f "$_fd" ] && [ ! -L "$_fd" ] && { _fd_has=1; break; }
    done
    if [ $FACE_OWN = 1 ] && grep -q 'patches/guest_face_own.py' "$STAGE/guards.txt" 2>/dev/null &&
       [ -d /data/vendor_de/90/facedata ] && [ $_fd_has = 0 ] &&
       { [ -f "$BIO_DST/settings_face.xml" ] || [ -f "$BIO_DST/face_enrolled_position_0.xml" ]; }; then
        rm -f "$BIO_DST/settings_face.xml" "$BIO_DST/face_enrolled_position_0.xml"
        echo "Guest biometrics: stale user-0 face list removed (no user-90 face data yet); re-enrol face in guest"
    fi
    for f in settings_face.xml face_enrolled_position_0.xml; do
        [ $FACE_OWN = 1 ] && continue
        if [ -f "/data/system/users/0/$f" ]; then
            cp -f "/data/system/users/0/$f" "$BIO_DST/$f" &&
                chown 1000:1000 "$BIO_DST/$f" 2>/dev/null &&
                chmod 644 "$BIO_DST/$f" 2>/dev/null &&
                $BB chcon -h u:object_r:system_data_file:s0 "$BIO_DST/$f" 2>/dev/null
            bio=$((bio + 1))
        else
            # A print or face removed in One UI must not stay listed here.
            rm -f "$BIO_DST/$f"
        fi
    done
    [ "$bio" -gt 0 ] && echo "Guest biometrics: carried One UI's $bio enrollment file(s) into the guest"
    # 0.5.18: the in-display sensor's place (OneOSUdfps; Samsung's HAL gives the guest none). Samsung's sysfs gives it
    # in mm: margin from the panel's bottom edge, offset from the middle, area width and height, ...; the centre is
    # half the area height above that margin, as One UI's SemUdfpsHelper has it (the margin alone put the A36's
    # circle 69 px under the panel's bright spot); One UI's display line gives the panel's native size and physical dpi. x y radius in native pixels.
    UPOS=$(head -n 1 /sys/class/fingerprint/fingerprint/position 2>/dev/null)
    ULINE=$(grep 'type INTERNAL' "$STAGE/display_host.txt" 2>/dev/null | grep 'FLAG_ALLOWED_TO_BE_DEFAULT_DISPLAY' | head -n 1)
    UWH=$(printf '%s\n' "$ULINE" | sed -n 's/.*physicalDisplayWidth=\([0-9]*\) physicalDisplayHeight=\([0-9]*\).*/\1 \2/p')
    UDPI=$(printf '%s\n' "$ULINE" | sed -n 's/.*density [0-9]*, \([0-9.]*\) x [0-9.]* dpi.*/\1/p')
    # 0.5.32: the panel's own density, the dpi of its widest mode in One UI's SurfaceFlinger (display_modes_host.log),
    # as the HyperOS glyph has it (guest_props.sh). The display line's dpi is the running mode's: a QHD panel at its
    # default FHD+ (S24+, S25+: 386 for 515) put every guest's sensor circle a quarter of its height too low.
    UPPI=$(awk 'match($0, /resolution=[0-9]+x[0-9]+/) { split(substr($0, RSTART + 11, RLENGTH - 11), a, "x"); if (a[1] + 0 <= w) next;
            w = a[1] + 0; if (match($0, /dpi=[0-9.]+/)) d = substr($0, RSTART + 4, RLENGTH - 4) + 0 } END { if (w && d >= 100) print d }' "$STAGE/display_modes_host.log" 2>/dev/null)
    [ -n "$UPPI" ] && UDPI=$UPPI
    UGEO=''; [ -n "$UWH" ] && [ -n "$UDPI" ] && UGEO="$UWH $UDPI"
    # The guest's /data/system (BIO_DST is its users/0: one level up was users/, where OneOSUdfps never looked).
    UFILE=$STAGE/data/system/oneos_udfps
    rm -f "$UFILE" "$STAGE/data/system/users/oneos_udfps"
    if [ -n "$UPOS" ] && [ -n "$UGEO" ]; then
        UXYR=$(echo "$UPOS $UGEO" | awk '{ n = split($1, p, ","); w = $2; h = $3; dpi = $4;
            if (n < 6 || w < 100 || h < 100 || dpi < 100) exit; ppm = dpi / 25.4;
            x = int(w / 2 + p[2] * ppm + 0.5); y = int(h - (p[1] + p[4] / 2) * ppm + 0.5); r = int(p[5] / 2 * ppm + 0.5);
            if (p[1] > 0 && y > 0 && y < h && x > 0 && x < w && r > 10) print x, y, r }')
        if [ -n "$UXYR" ]; then
            echo "$UXYR" > "$UFILE" && chown 1000:1000 "$UFILE" && chmod 644 "$UFILE" &&
                $BB chcon u:object_r:system_data_file:s0 "$UFILE" 2>/dev/null
            echo "Guest biometrics: in-display sensor at $UXYR (x y radius px; from '$UPOS' and $UGEO)"
        fi
    fi
    # An optical sensor with the panel's local HBM (One UI's floating features, as its fingerprint service reads
    # them): OneOSSehTouch (patches/guest_seh_touch.py) lights the spot and tells Samsung's HAL of each touch, as One
    # UI does; without both every capture failed (A36). The marker is what it looks for.
    LFILE=$STAGE/data/system/oneos_fp_lhbm
    rm -f "$LFILE" "$STAGE/data/system/oneos_fp_green"
    FF=/system/etc/floating_feature.xml
    if grep -q '<SEC_FLOATING_FEATURE_LCD_CONFIG_LOCAL_HBM>1</SEC_FLOATING_FEATURE_LCD_CONFIG_LOCAL_HBM>' "$FF" 2>/dev/null &&
       grep -q '<SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>[^<]*optical' "$FF" 2>/dev/null &&
       [ -e /sys/class/lcd/panel/local_hbm ]; then
        : > "$LFILE" && chown 1000:1000 "$LFILE" && chmod 644 "$LFILE" && $BB chcon u:object_r:system_data_file:s0 "$LFILE" 2>/dev/null
        echo "Guest biometrics: optical sensor with local HBM: the spot and Samsung's touch request on each touch"
    elif [ -f "$UFILE" ] && [ "${ONEOS_GUEST_FP_SEH_NOLHBM:-1}" = 1 ] &&
         { grep -q '<SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>[^<]*optical' "$FF" 2>/dev/null ||
           ! grep -q '<SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>[^<]*ultrasonic' "$FF" 2>/dev/null; }; then
        # 12-02: any in-display sensor that is not ultrasonic counts as optical (A54 Evolution X d35a450d, Goodix optical:
        # neither line above was logged, the same endless wait as the A34; its feature list may not say "optical").
        # 0.5.57: an optical sensor WITHOUT local HBM (Galaxy A34, MediaTek: no local_hbm node, no LOCAL_HBM feature).
        # Without the marker OneOSSehTouch stayed off, Samsung's HAL was never told of a touch and waited forever
        # (A34 Evolution X 75d80705: "BAUTH_OP_CODE_WAIT_INTERRUPT timeout = -1", the user touched twice, enrolment
        # cancelled after 10 s). Samsung's finger down/up request and full brightness still go; the local_hbm write
        # fails harmlessly (logged). ONEOS_GUEST_FP_SEH_NOLHBM=0 turns it off.
        : > "$LFILE" && chown 1000:1000 "$LFILE" && chmod 644 "$LFILE" && $BB chcon u:object_r:system_data_file:s0 "$LFILE" 2>/dev/null
        echo "Guest biometrics: optical sensor without local HBM: Samsung's touch request and full brightness on each touch"
        # 0.5.73 (S23 FE R3096: enrolment never advanced, the HAL never saw a finger): One UI lights such a sensor with
        # the panel's own light circle (fp_green_circle 1/0) when SEC_FLOATING_FEATURE_LCD_CONFIG_SELFMASK_VERSION >= 1
        # (FP_FEATURE_HW_LIGHT_SOURCE). OneOSSehTouch draws it at each touch where this marker is.
        sm=$(sed -n 's/.*<SEC_FLOATING_FEATURE_LCD_CONFIG_SELFMASK_VERSION>\([0-9]*\)<.*/\1/p' /vendor/etc/floating_feature.xml "$FF" 2>/dev/null | head -n 1)
        GFILE=$STAGE/data/system/oneos_fp_green
        if [ "${sm:-0}" -ge 1 ] 2>/dev/null && [ -e /sys/class/lcd/panel/fp_green_circle ] && [ "${ONEOS_GUEST_FP_GREEN:-1}" = 1 ]; then
            : > "$GFILE" && chown 1000:1000 "$GFILE" && chmod 644 "$GFILE" && $BB chcon u:object_r:system_data_file:s0 "$GFILE" 2>/dev/null
            echo "Guest biometrics: the panel's light circle at each touch (self mask $sm, /sys/class/lcd/panel/fp_green_circle)"
        else
            echo "Guest biometrics: no panel light circle (self mask '${sm:-none}', fp_green_circle $([ -e /sys/class/lcd/panel/fp_green_circle ] && echo present || echo absent); panel: $(ls /sys/class/lcd/panel 2>/dev/null | tr '\n' ' ' | cut -c1-400))"
        fi
    elif [ -f "$UFILE" ]; then
        echo "Guest biometrics: in-display sensor left to the guest (fingerprint features: '$(sed -n 's/.*<SEC_FLOATING_FEATURE_BIOAUTH_CONFIG_FINGERPRINT_FEATURES>\([^<]*\)<.*/\1/p' "$FF" 2>/dev/null | head -n 1)')"
    fi
    # A guest whose SystemUI never reports the finger (ColorOS: OPPO's panel driver tells OPPO's HAL, which a
    # Galaxy has not; 0.5.20, A36: the icon did nothing): OneOSFpTouch in services_patched.jar
    # (guest_fp_touchwatch.py) reads the touch panel. "<evdev node> <max x> <max y> <panel width> <panel height>".
    TFILE=$STAGE/data/system/oneos_fp_touch
    rm -f "$TFILE"
    # HyperOS too (11-19, A36): its fingerprint icon tells Xiaomi's touch driver and display ("fodCallBack ...
    # cmdSendToTouch:1 ... writeRes:false"), never Samsung's HAL, so the sensor never scanned.
    if [ -f "$LFILE" ] && [ -f "$UFILE" ] && { [ -e "$ROOTFS/system/framework/oplus-services.jar" ] ||
       [ -e "$ROOTFS/system/system_ext/framework/miui-services.jar" ] || [ -e "$ROOTFS/system_ext/framework/miui-services.jar" ]; } &&
       [ "${ONEOS_GUEST_FP_TOUCHWATCH:-1}" = 1 ]; then
        TDEV=''
        for e in /sys/class/input/event*; do
            case "$(cat "$e/device/name" 2>/dev/null)" in sec_touchscreen|*_touchscreen) TDEV=/dev/input/${e##*/}; break ;; esac
        done
        TMAX=$([ -n "$TDEV" ] && getevent -p "$TDEV" 2>/dev/null | awk '$1 == "0035" { for (i = 1; i <= NF; i++) if ($i == "max") x = $(i + 1) }
            $1 == "0036" { for (i = 1; i <= NF; i++) if ($i == "max") y = $(i + 1) } END { gsub(",", "", x); gsub(",", "", y); if (x > 0 && y > 0) print x, y }')
        if [ -n "$TMAX" ] && [ -n "$UWH" ]; then
            echo "$TDEV $TMAX $UWH" > "$TFILE" && chown 1000:1000 "$TFILE" && chmod 644 "$TFILE" &&
                $BB chcon u:object_r:system_data_file:s0 "$TFILE" 2>/dev/null
            echo "Guest biometrics: finger on the sensor from the touch panel ($(cat "$TFILE"))"
        else
            echo "Guest biometrics: touch panel not found for the sensor watcher (device '$TDEV', range '$TMAX')"
        fi
    fi
else
    # No removal guard in this set (or turned off): no copied lists may stay from an earlier stage.
    rm -f "$STAGE/data/system/users/0"/settings_fingerprint*.xml "$STAGE/data/system/users/0/settings_face.xml" "$STAGE/data/system/users/0/face_enrolled_position_0.xml" 2>/dev/null
fi
# Bluetooth on OxygenOS 16 (the CPH2745 build's libbluetooth_jni.so only; 0.5.17, from a tester's own module
# on his Galaxy A17: "Guest-only BQR crash bypass"): bluetooth::bqr::vendor_specific_event_callback returns at
# once, so a vendor-specific Bluetooth quality report event (diagnostics only) from a Galaxy's chip no longer
# takes the stack down. One instruction: the shadow-stack push after its BTI landing pad becomes RET, before
# the return address is signed, so it is safe on every CPU. Made here from the image's own file, only when
# both hashes match (before and after); anything else is left as it is. ONEOS_GUEST_BT_BQR_PATCH=0: off.
# OnePlus Pad 4 on OxygenOS 17 (the OPD2514 build's library, BuildId aba6967c; 0.5.65, Galaxy Tab S11 Ultra report
# 8237b690daaa7ff2: Bluetooth aborted 6 times in 40 s, then off): OPPO's controller start sends its HDT vendor
# command (0xfc5b) when a persist.vendor.bluetooth.support*hdt property says yes; the Galaxy's controller answers
# UNKNOWN_HCI_COMMAND and the IsValid assertion in read_local_hdt_features_handler takes the stack down. The
# function that queues the HDT commands (0xce3490, its caller ignores x0) returns at once, and BTM_IsOPPHDTSupported
# (0xab30e8) returns false, so no later HDT command goes to a peer either. The library has BTI + PAC: BTI C
# replaces PACIASP before RET. Same hash pins and fallback as above. ONEOS_GUEST_BT_HDT_PATCH=0: off.
BTJ="$ROOTFS/system/lib64/libbluetooth_jni.so"
BTJ_NEW=; BTJ_WHAT=
if [ -f "$BTJ" ] && [ ! -L "$BTJ" ]; then
    case "$($BB sha256sum "$BTJ" 2>/dev/null | cut -c1-64)" in
        a82e3a5a6396a2338d8889404ebfeb2976247550291a3c5fb07a358657036621)
            [ "${ONEOS_GUEST_BT_BQR_PATCH:-1}" = 1 ] &&
                BTJ_NEW=c7a41a6f64e09204c3d1833c0abf631e889c62a8a9c8fbb8f8855eaf17e6abf3 BTJ_WHAT="no BQR vendor-event callback" ;;
        61b7da95fd9f0973a44f83bd8bb6c42bb750463812f66c95b5c392934cc4a051)
            [ "${ONEOS_GUEST_BT_HDT_PATCH:-1}" = 1 ] &&
                BTJ_NEW=4ae3d0634d8651daaaf37defb93a5a702b85d081102bb884f76e2b26b98af590 BTJ_WHAT="no OPPO HDT vendor command" ;;
    esac
fi
if [ -n "$BTJ_NEW" ]; then
    BTP="$STAGE/libbluetooth_jni_patched.so"
    if [ "$($BB sha256sum "$BTP" 2>/dev/null | cut -c1-64)" != "$BTJ_NEW" ]; then
        rm -f "$BTP.tmp"
        cp -f "$BTJ" "$BTP.tmp" &&
            case "$BTJ_NEW" in
                c7a41a6f*) $BB printf '\300\003\137\326' | $BB dd of="$BTP.tmp" bs=1 seek=8231888 count=4 conv=notrunc 2>/dev/null ;;
                4ae3d063*) $BB printf '\137\044\003\325\300\003\137\326' | $BB dd of="$BTP.tmp" bs=1 seek=13513872 count=8 conv=notrunc 2>/dev/null &&
                    $BB printf '\137\044\003\325\000\000\200\122\300\003\137\326' | $BB dd of="$BTP.tmp" bs=1 seek=11219176 count=12 conv=notrunc 2>/dev/null ;;
            esac &&
            [ "$($BB sha256sum "$BTP.tmp" 2>/dev/null | cut -c1-64)" = "$BTJ_NEW" ] && mv -f "$BTP.tmp" "$BTP" ||
            { rm -f "$BTP.tmp"; echo "Bluetooth library patch ($BTJ_WHAT): not made (hash after the change did not match); the image's own library stays"; }
    fi
    if [ "$($BB sha256sum "$BTP" 2>/dev/null | cut -c1-64)" = "$BTJ_NEW" ]; then
        chmod 644 "$BTP"
        $BB chcon u:object_r:system_lib_file:s0 "$BTP" 2>/dev/null || true
        $BB umount -l "$BTJ" 2>/dev/null || true
        $BB mount --bind "$BTP" "$BTJ" && echo "Bound libbluetooth_jni_patched.so -> $BTJ ($BTJ_WHAT)"
    fi
fi
# Short-circuit uncached blocking binder lookups for absent QTI Perf/IOP and OPPO URCC HALs
# on Samsung hosts (30+ synchronous servicemanager/hwservicemanager IPCs per app launch/swipe).
# PAC/BTI-safe (BTI C replaces PACIASP before RET), hash-pinned before and after; guest-only
# bind mounts, host /vendor untouched. ONEOS_GUEST_HAL_STUB_PATCH=0: off.
if [ "${ONEOS_GUEST_HAL_STUB_PATCH:-1}" = 1 ]; then
    vintf_has() {
        for mf in /vendor/etc/vintf/manifest.xml /vendor/etc/vintf/manifest/*.xml \
                  /odm/etc/vintf/manifest.xml /odm/etc/vintf/manifest/*.xml; do
            [ -f "$mf" ] && grep -qF "$1" "$mf" 2>/dev/null && return 0
        done
        return 1
    }
    hal_stub_bind() {
        hs_src=$1; hs_dst=$2; hs_old=$3; hs_new=$4; hs_label=$5; shift 5
        [ -f "$hs_src" ] && [ ! -L "$hs_src" ] || return 0
        [ "$($BB sha256sum "$hs_src" 2>/dev/null | cut -c1-64)" = "$hs_old" ] || return 0
        if [ "$($BB sha256sum "$hs_dst" 2>/dev/null | cut -c1-64)" != "$hs_new" ]; then
            rm -f "$hs_dst.tmp"
            if cp -f "$hs_src" "$hs_dst.tmp"; then
                hs_ok=1
                for spec in "$@"; do
                    hs_off=${spec%%:*}; hs_kind=${spec#*:}
                    case "$hs_kind" in
                        ret0)  $BB printf '\137\044\003\325\000\000\200\122\300\003\137\326' | $BB dd of="$hs_dst.tmp" bs=1 seek="$hs_off" count=12 conv=notrunc 2>/dev/null || hs_ok=0 ;;
                        retm1) $BB printf '\137\044\003\325\000\000\200\022\300\003\137\326' | $BB dd of="$hs_dst.tmp" bs=1 seek="$hs_off" count=12 conv=notrunc 2>/dev/null || hs_ok=0 ;;
                        void)  $BB printf '\137\044\003\325\300\003\137\326' | $BB dd of="$hs_dst.tmp" bs=1 seek="$hs_off" count=8 conv=notrunc 2>/dev/null || hs_ok=0 ;;
                        *) hs_ok=0 ;;
                    esac
                done
                if [ "$hs_ok" = 1 ] && [ "$($BB sha256sum "$hs_dst.tmp" 2>/dev/null | cut -c1-64)" = "$hs_new" ]; then
                    mv -f "$hs_dst.tmp" "$hs_dst"
                else
                    rm -f "$hs_dst.tmp"
                    echo "HAL stub patch ($hs_label): hash mismatch after patch; image library kept"
                    return 0
                fi
            else
                rm -f "$hs_dst.tmp"
                return 0
            fi
        fi
        if [ "$($BB sha256sum "$hs_dst" 2>/dev/null | cut -c1-64)" = "$hs_new" ]; then
            chmod 644 "$hs_dst"
            $BB chcon u:object_r:system_lib_file:s0 "$hs_dst" 2>/dev/null || true
            $BB umount -l "$hs_src" 2>/dev/null || true
            $BB mount --bind "$hs_dst" "$hs_src" && echo "Bound ${hs_dst##*/} -> $hs_src ($hs_label)"
        fi
    }
    # 0.5.62: on Qualcomm hosts too when the phone has no QTI perf HAL (Samsung's own HyPer instead).
    if ! vintf_has "vendor.qti.hardware.perf"; then
        hal_stub_bind \
            "$ROOTFS/system/system_ext/lib64/libqti-perfd-client_system.so" \
            "$STAGE/libqti-perfd-client_system_patched.so" \
            1d2e604555fdc7d002bd21df3dbdb9a13a5b3e46ba02bd3ca275f8ede7db623d \
            67de236f12d1668e88551923a3df1d0664cc032a626cbe61ef0bcfc3f0f01128 \
            "no absent QTI IPerf binder storm" \
            52560:ret0 52964:ret0 57148:ret0 76052:ret0
        hal_stub_bind \
            "$ROOTFS/system/system_ext/lib64/libqti_performance.so" \
            "$STAGE/libqti_performance_patched.so" \
            a7f01d33e898857ffb78b074c68983371dd5c1c6f7466500f6b40fc97e3cb802 \
            21114a68c7c8321aa203b85eca4633b9b31b4787a32136efd14345b19cac87c5 \
            "no absent QTI IIop binder storm" \
            23612:void
    fi
    if ! vintf_has "vendor.oplus.hardware.urcc"; then
        if [ "${ONEOS_GUEST_URCC_BRIDGE:-1}" = 1 ] && [ -f "$STAGE/OneOSEdmStub.dex" ] && [ ! -L "$STAGE/OneOSEdmStub.dex" ] && vintf_has "vendor.samsung.hardware.hyper"; then
            $BB umount -l "$ROOTFS/system/system_ext/lib64/liboplus-uah-client.so" 2>/dev/null || true
        else
            hal_stub_bind \
                "$ROOTFS/system/system_ext/lib64/liboplus-uah-client.so" \
                "$STAGE/liboplus-uah-client_patched.so" \
                acd28809b6fd813e887f0f4e9e5b42ed477ee72dca1b904956359f989b185073 \
                315588d55554fa28e6f2378d28d0210dee26b2df82333d9542586b607c7c8085 \
                "no absent OPPO URCC/UAH binder storm" \
                69156:void 119892:retm1
        fi
    fi
    if ! vintf_has "vendor.oplus.hardware.performance"; then
        hal_stub_bind \
            "$ROOTFS/system/lib64/oplus_performance_shared.so" \
            "$STAGE/oplus_performance_shared_patched.so" \
            7651c2b8eac89fe8fa55302304a7b79f5a706b4322eccb55042a15379207e28a \
            384a0033f81d074d490f71f65c455a0a861d9cd52f334e8c12362a74898812b8 \
            "no absent OPPO IPerformance binder stall (shared)" \
            67264:ret0
        hal_stub_bind \
            "$ROOTFS/system/system_ext/lib64/libaudioclientextimpl.so" \
            "$STAGE/libaudioclientextimpl_patched.so" \
            cef9607a1d9677bbc03610db7924af90345096adbbab39998a6cad491dc73c00 \
            77523feba81ef3a6cdb767001f37e36d9731bf64243c3602ef886d08f733ba9e \
            "no absent OPPO IPerformance binder stall (audioclient)" \
            117892:ret0
        hal_stub_bind \
            "$ROOTFS/system/lib64/liboplusvideoboostservice.so" \
            "$STAGE/liboplusvideoboostservice_patched.so" \
            53d5546ccba7564a90032fe1e7b0ebd37d7346a63e9f38436424f5b2070d3634 \
            8723cc19df01e775866603c68ef86df6a5e92ab818598d8a5c33feadcc95c919 \
            "no absent OPPO IPerformance binder stall (videoboost)" \
            131908:ret0
    fi
fi
# Qualcomm guest image on a non-QTI host that already runs its own standalone
# IHalAdapterVendorExtension/default (e.g. Samsung Exynos AIDL Galaxy A56 with
# audio_parameter_parser_service / Audio_ParameterParser_exynos): ColorOS 17's
# audioserver dlopens /system_ext/lib64/libaudiohalvendorextn.so (which carries
# C++-mangled 3qti5audio4core7VString / qti-audio-types-aidl rather than literal
# dotted qti.audio.core.VString) and registers it as IHalAdapterVendorExtension/default,
# hijacking the service name from Samsung's Exynos parser. Exynos HAL rejects every
# qti.audio.core.VString parcel with UnsupportedOperationException (breaking stereo
# earpiece amp, Dolby KVPs, and amp temp). Mask the QTI extension library when it is
# dlopen'd (not DT_NEEDED) so guest audioserver binds directly to the host's parser.
# ONEOS_GUEST_KEEP_QTI_AUDIO_EXT=1 leaves it unmasked.
if [ "${ONEOS_GUEST_KEEP_QTI_AUDIO_EXT:-0}" != 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ]; then
    QVE_SEEN=" "
    QVE_LIST="$GUEST_SYSTEM_EXT/lib64/libaudiohalvendorextn.so $ROOTFS/system/lib64/libaudiohalvendorextn.so"
    [ ! -L "$ROOTFS/system/system_ext" ] && QVE_LIST="$QVE_LIST $ROOTFS/system/system_ext/lib64/libaudiohalvendorextn.so"
    for QVE in $QVE_LIST; do
        [ -f "$QVE" ] && [ ! -L "$QVE" ] || continue
        case "$QVE_SEEN" in *" $QVE "*) continue ;; esac
        QVE_SEEN="$QVE_SEEN$QVE "
        $BB umount -l "$QVE" 2>/dev/null || true
        $BB tr '\000' '\012' < "$QVE" 2>/dev/null | $BB grep -qE 'qti\.audio\.core|qti[0-9]+audio[0-9]+core|qti-audio-types-aidl' || continue
        if [ -n "$(getprop init.svc.audio_parameter_parser_service)" ] ||
           $BB timeout 3 service check android.media.audio.IHalAdapterVendorExtension/default 2>/dev/null | $BB grep -q ": found"; then
            qve_needed=0
            if command -v readelf >/dev/null 2>&1 &&
               readelf -d "$ROOTFS/system/bin/audioserver" "$ROOTFS"/system/lib64/libaudio*.so "$GUEST_SYSTEM_EXT"/lib64/libaudio*.so 2>/dev/null |
               $BB grep -q 'NEEDED.*libaudiohalvendorextn\.so'; then
                qve_needed=1
            fi
            if [ "$qve_needed" = 0 ]; then
                QVE_EMPTY="$STAGE/libaudiohalvendorextn_disabled.so"
                : > "$QVE_EMPTY"
                chmod 644 "$QVE_EMPTY"
                $BB chcon u:object_r:system_lib_file:s0 "$QVE_EMPTY" 2>/dev/null || true
                if $BB mount --bind "$QVE_EMPTY" "$QVE"; then
                    echo "Audio vendor extension: masked guest QTI $QVE on non-QTI host (preserves host IHalAdapterVendorExtension/default)"
                fi
            else
                echo "Audio vendor extension: guest $QVE is DT_NEEDED, left unmasked"
            fi
        fi
    done
fi
# Video thumbnail black-frame fix on non-Qualcomm ANGLE GPUs (e.g. Exynos Xclipse 940):
# ColorOS/AOSP renderfright (statically linked into libstagefright_framecapture_utils.so)
# emits "precision mediump sampler3D;" inside a GLSL ES 1.00 fragment shader (no #version
# 300 es). Adreno ignores it, while ANGLE strictly fails shader compilation ("'sampler3D' :
# Illegal use of reserved word", GL error 0x0501) and FrameDecoder returns a solid-black
# frame 0 for screen recordings and camera video thumbnails. Replace the exact 28-byte
# ASCII declaration in the guest library's .rodata with 28 spaces (same byte length, valid
# GLSL whitespace) and bind-mount over the guest file. Host One UI is untouched.
# ONEOS_GUEST_RENDERFRIGHT_PATCH=0: off.
if [ "${ONEOS_GUEST_RENDERFRIGHT_PATCH:-1}" = 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ]; then
    RF_GREP=/system/bin/grep
    [ -x "$RF_GREP" ] || RF_GREP=$(command -v grep 2>/dev/null || true)
    RF_OLD_HEX=707265636973696f6e206d656469756d702073616d706c657233443b
    RF_NEW_HEX=20202020202020202020202020202020202020202020202020202020
    RF_SEEN=" "
    RF_BOUND=0
    for rdir_spec in \
        "sys64:$ROOTFS/system/lib64" \
        "sys32:$ROOTFS/system/lib" \
        "ext64:$GUEST_SYSTEM_EXT/lib64"; do
        rtag=${rdir_spec%%:*}
        rdir=${rdir_spec#*:}
        [ -d "$rdir" ] || continue
        for rlib in \
            "$rdir/libstagefright_framecapture_utils.so" \
            "$rdir/libstagefright.so" \
            "$rdir/libstagefright_renderfright.so" \
            "$rdir/librenderfright.so" \
            "$rdir/libmediaplayerservice.so" \
            "$rdir"/lib*framecapture*.so \
            "$rdir"/lib*renderfright*.so; do
            [ -f "$rlib" ] && [ ! -L "$rlib" ] || continue
            case "$RF_SEEN" in *" $rlib "*) continue ;; esac
            RF_SEEN="$RF_SEEN$rlib "
            if $BB awk -v m="$rlib" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
                $BB umount -l "$rlib" 2>/dev/null || true
            fi
            rbase=${rlib##*/}
            RFP="$STAGE/rf_patch_${rtag}_${rbase}"
            RFM="$RFP.src"
            RF_SRC_SHA=$($BB sha256sum "$rlib" 2>/dev/null | $BB cut -c1-64)
            [ -n "$RF_SRC_SHA" ] || continue
            RF_HOW=""
            if [ -f "$RFP" ] && [ -f "$RFM" ]; then
                read -r RF_C_SRC RF_C_PAT < "$RFM" 2>/dev/null || true
                if [ "$RF_C_SRC" = "$RF_SRC_SHA" ] && [ -n "$RF_C_PAT" ] &&
                   [ "$($BB sha256sum "$RFP" 2>/dev/null | $BB cut -c1-64)" = "$RF_C_PAT" ]; then
                    RF_HOW="cached"
                fi
            fi
            if [ -z "$RF_HOW" ]; then
                $BB tr '\000' '\012' < "$rlib" | $BB grep -qF "precision mediump sampler3D;" || continue
                RFO=""
                if [ -n "$RF_GREP" ]; then
                    RFO=$({
                        LC_ALL=C "$RF_GREP" -aobF "precision mediump sampler3D;" "$rlib" 2>/dev/null
                        $BB tr '\000' '\012' < "$rlib" | LC_ALL=C "$RF_GREP" -aobF "precision mediump sampler3D;" 2>/dev/null
                    } | $BB cut -d: -f1 | $BB grep -E '^[0-9]+$' | $BB sort -un)
                fi
                if [ -z "$RFO" ]; then
                    echo "renderfright sampler3D patch: matched $rlib but found no byte offsets; skipped"
                    continue
                fi
                RF_ORIG_SZ=$($BB stat -c %s "$rlib" 2>/dev/null || $BB wc -c < "$rlib" | $BB tr -d ' ')
                rm -f "$RFP.tmp"
                if ! cp -f "$rlib" "$RFP.tmp"; then
                    echo "renderfright sampler3D patch: failed to copy $rlib"
                    continue
                fi
                RF_OK=1
                RF_N=0
                for roff in $RFO; do
                    if [ "$($BB dd if="$RFP.tmp" bs=1 skip="$roff" count=28 2>/dev/null | $BB od -An -tx1 | $BB tr -d ' \n')" != "$RF_OLD_HEX" ]; then
                        RF_OK=0
                        break
                    fi
                    $BB printf '                            ' | $BB dd of="$RFP.tmp" bs=1 seek="$roff" count=28 conv=notrunc 2>/dev/null || { RF_OK=0; break; }
                    if [ "$($BB dd if="$RFP.tmp" bs=1 skip="$roff" count=28 2>/dev/null | $BB od -An -tx1 | $BB tr -d ' \n')" != "$RF_NEW_HEX" ]; then
                        RF_OK=0
                        break
                    fi
                    RF_N=$((RF_N + 1))
                done
                RF_NEW_SZ=$($BB stat -c %s "$RFP.tmp" 2>/dev/null || $BB wc -c < "$RFP.tmp" | $BB tr -d ' ')
                if [ "$RF_OK" = 1 ] && [ "$RF_N" -gt 0 ] && [ "$RF_NEW_SZ" = "$RF_ORIG_SZ" ] &&
                   ! { $BB tr '\000' '\012' < "$RFP.tmp" | $BB grep -qF "precision mediump sampler3D;"; }; then
                    RF_PAT_SHA=$($BB sha256sum "$RFP.tmp" 2>/dev/null | $BB cut -c1-64)
                    if [ -n "$RF_PAT_SHA" ] && mv -f "$RFP.tmp" "$RFP"; then
                        printf '%s %s\n' "$RF_SRC_SHA" "$RF_PAT_SHA" > "$RFM"
                        RF_HOW="patched $RF_N occurrence(s)"
                    else
                        rm -f "$RFP.tmp"
                        echo "renderfright sampler3D patch: failed to finalize $RFP"
                        continue
                    fi
                else
                    rm -f "$RFP.tmp"
                    echo "renderfright sampler3D patch: verification failed for $rlib (ok=$RF_OK n=$RF_N sz=$RF_NEW_SZ/$RF_ORIG_SZ); original kept"
                    continue
                fi
            fi
            chmod 644 "$RFP"
            $BB chcon u:object_r:system_lib_file:s0 "$RFP" 2>/dev/null || true
            if $BB mount --bind "$RFP" "$rlib"; then
                RF_BOUND=$((RF_BOUND + 1))
                echo "Bound ${RFP##*/} -> $rlib (renderfright GLSL ES 1.00 sampler3D fix, $RF_HOW)"
            fi
        done
    done
    [ "$RF_BOUND" -gt 0 ] || echo "renderfright sampler3D patch: no matching library found in guest (nothing patched)"
fi
# Samsung SoundBoosterPlus + One UI audio pipeline fix on ColorOS guest (S24 FE / Samsung vendor soundfx):
# 1) In /vendor/lib64/soundfx/libsamsungSoundbooster_plus.so, SB_init sets ctx->state = 2 while
#    SB_command(EFFECT_CMD_ENABLE) rejects ctx->state != 1 with -38 (-ENOSYS). Treat -38 as 0 in
#    EffectModule::start_l and updateState so SoundBoosterPlus becomes ACTIVE (003).
# 2) Match One UI's exact session-0 order (DAX3_S -> SoundBoosterPlus -> SoundAlive) in
#    EffectChain::getInsertPosition_l, feed full-scale 0 dBFS audio + real stream volume into
#    EffectChain::process_l/setVolume_l, pass real stream volume (not 1.0) to VOLUME_IND effects
#    before SoundAlive on session 0 (0x0ebca0), and apply ONLY the residual volume returned by
#    setVolume_l after process_l (eliminates V^2 double-attenuation when SoundAlive VOLUME_CTRL returns 1.0).
# 3) Allow session-0 effect attachment to every speaker MIXER output (PRIMARY/DEEP_BUFFER/FAST via
#    priority=0x5100xxxx in createEffect), skip cross-thread session-0 dup denial (0x082720), and route
#    FAST tracks through NormalMixer -> EffectChain when session-0 EffectChain is active on that thread.
# 4) Track AudioFlinger::setMode in g_audio_mode (0x07b008 -> 0x260e00) and bypass session-0 effects
#    cleanly in EffectChain::process_l (0x0e3f08 -> 0x1fa0ac) during IN_CALL (2) / IN_COMMUNICATION (3)
#    or on AUDIO_DEVICE_OUT_EARPIECE (0x1), since libswdap.so maps EARPIECE to SPEAKER and boosts calls.
# 5) Hold last non-zero stream volume across pause/tail/idle cycles (0x1f9de0 -> 0x1fa120) instead of
#    calling EffectChain::setVolume_l(0, 0), preventing Dolby DAX3_S pregain=-130 dB (+65 dB) pause spikes,
#    SoundBoosterPlus mid-tail SB_reset clicks, and SoundAlive buffer reset / unattenuated tail.
# Guest libaudioflinger.so only; host /vendor untouched. Hash-pinned before and after. ONEOS_GUEST_SOUNDBOOSTER_PATCH=0: off.
AFJ="$ROOTFS/system/lib64/libaudioflinger.so"
AFJ_OLD=754a3a034c465137f4bf32470c87a65ed329b5f56915bab12464b48b7dfe74f6
AFJ_NEW=456be3275bebeab5016931a6083b115e7af79077c2da09edfa114d4c25ea6985
if [ "${ONEOS_GUEST_SOUNDBOOSTER_PATCH:-1}" = 1 ] && [ -f /vendor/lib64/soundfx/libsamsungSoundbooster_plus.so ] &&
   [ -f "$AFJ" ] && [ ! -L "$AFJ" ] && [ ! -L "$ROOTFS/system/lib64" ]; then
    if $BB awk -v m="$AFJ" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
        $BB umount -l "$AFJ" 2>/dev/null || true
    fi
    if [ "$($BB sha256sum "$AFJ" 2>/dev/null | $BB cut -c1-64)" = "$AFJ_OLD" ]; then
        AFP="$STAGE/libaudioflinger_sb_patched.so"
        if [ "$($BB sha256sum "$AFP" 2>/dev/null | $BB cut -c1-64)" != "$AFJ_NEW" ]; then
            rm -f "$AFP.tmp"
            cp -f "$AFJ" "$AFP.tmp" &&
                $BB printf '\134\241\030\000\000\000\000\000\134\241\030\000\000\000\000\000' | $BB dd of="$AFP.tmp" bs=1 seek=208 count=16 conv=notrunc 2>/dev/null &&
                $BB printf '\020\016\000\000\000\000\000\000' | $BB dd of="$AFP.tmp" bs=1 seek=328 count=8 conv=notrunc 2>/dev/null &&
                $BB printf '\011\262\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=840668 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\237\256\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=844180 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\250\305\002\224' | $BB dd of="$AFP.tmp" bs=1 seek=1344896 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\112\225\002\224' | $BB dd of="$AFP.tmp" bs=1 seek=1394496 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\163\246\002\224' | $BB dd of="$AFP.tmp" bs=1 seek=1377052 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\063\270\002\224' | $BB dd of="$AFP.tmp" bs=1 seek=1358944 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\151\130\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=933640 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\025\127\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=934584 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\051\071\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=965348 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\012\066\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=968572 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\344\065\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=968780 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\007\342\005\224' | $BB dd of="$AFP.tmp" bs=1 seek=530420 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\270\137\003\224' | $BB dd of="$AFP.tmp" bs=1 seek=1188184 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\366\070\004\224' | $BB dd of="$AFP.tmp" bs=1 seek=965792 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\133\336\005\224' | $BB dd of="$AFP.tmp" bs=1 seek=534304 count=4 conv=notrunc 2>/dev/null &&
                $BB printf '\045\374\005\224' | $BB dd of="$AFP.tmp" bs=1 seek=503816 count=4 conv=notrunc 2>/dev/null &&
                {
                    $BB printf '\037\230\000\061\340\003\200\032\037\000\000\161\300\003\137\326\037\230\000\061\340\003\200\032\010\000\010\052\300\003\137\326\050\003\000\360\010\001\064\221\011\001\200\122\012\001\100\371\137\001\033\353\240\000\000\124\010\201\000\221\051\005\000\161'
                    $BB printf '\141\377\377\124\007\000\000\024\037\021\000\271\152\207\117\371\153\203\117\371\137\001\013\353\101\000\000\124\037\005\000\371\150\207\117\371\300\003\137\326\151\153\145\271\077\025\000\161\201\003\000\124\051\003\000\360\051\001\064\221\012\001\200\122'
                    $BB printf '\014\000\200\322\053\001\100\371\177\001\033\353\200\001\000\124\153\000\000\265\114\000\000\265\354\003\011\252\051\201\000\221\112\005\000\161\001\377\377\124\314\001\000\264\351\003\014\252\073\001\000\371\077\005\000\371\077\021\000\271\053\005\100\371'
                    $BB printf '\177\001\000\353\300\000\000\124\040\005\000\371\077\025\000\271\013\000\200\022\053\031\000\271\077\035\000\271\300\003\137\326\360\003\010\252\000\002\037\326\001\011\051\036\050\003\000\360\010\001\064\221\011\001\200\122\012\001\100\371\137\001\033\353'
                    $BB printf '\240\000\000\124\010\201\000\221\051\005\000\161\141\377\377\124\300\003\137\326\012\005\100\371\212\000\000\264\003\021\100\275\143\150\041\036\003\021\000\275\300\003\137\326\010\011\057\036\051\003\000\360\051\001\064\221\012\001\200\122\053\001\100\371'
                    $BB printf '\177\001\033\353\240\000\000\124\051\201\000\221\112\005\000\161\141\377\377\124\300\003\137\326\053\005\100\371\213\000\000\264\040\021\100\275\000\150\050\036\040\021\000\275\300\003\137\326\150\142\100\271\210\014\000\065\173\014\000\264\050\003\000\360'
                    $BB printf '\010\001\064\221\011\001\200\122\012\005\100\371\137\001\023\353\240\000\000\124\010\201\000\221\051\005\000\161\141\377\377\124\131\000\000\024\011\001\100\371\351\012\000\264\052\151\145\271\137\025\000\161\201\012\000\124\052\255\122\371\112\012\000\264'
                    $BB printf '\053\215\122\371\013\012\000\264\177\021\100\361\310\011\000\124\054\165\102\271\214\011\000\064\237\041\000\161\110\011\000\124\320\000\000\024\341\003\047\036\000\150\041\036\002\020\056\036\000\170\042\036\015\160\251\122\243\001\047\036\003\010\043\036'
                    $BB printf '\155\000\041\036\016\040\240\122\277\001\016\153\315\201\215\032\016\031\100\271\337\005\000\061\057\000\200\122\343\001\237\032\015\031\000\271\377\003\001\321\375\173\000\251\350\047\001\251\340\043\000\275\355\047\000\271\355\053\000\271\355\057\000\271'
                    $BB printf '\340\003\023\252\341\243\000\221\342\263\000\221\113\306\373\227\340\043\100\275\355\047\100\271\356\077\105\051\350\047\101\251\375\173\100\251\377\003\001\221\337\001\017\153\316\041\217\032\001\025\100\275\001\150\041\036\000\025\000\275\037\035\000\271'
                    $BB printf '\357\342\226\122\057\032\247\162\342\001\047\036\040\040\042\036\253\003\000\124\117\056\237\122\357\357\247\162\342\001\047\036\040\040\042\036\012\003\000\124\052\255\122\371\053\215\122\371\054\165\102\271\002\020\056\036\102\030\041\036\153\175\254\233'
                    $BB printf '\103\001\100\275\143\010\042\036\103\105\000\274\153\005\000\361\201\377\377\124\337\001\015\153\100\001\000\124\017\340\237\122\357\037\240\162\337\001\017\153\342\000\000\124\316\000\000\064\301\001\043\036\017\160\246\122\342\001\047\036\041\010\042\036'
                    $BB printf '\001\035\000\275\165\066\100\371\300\003\137\326\150\142\100\271\210\003\000\065\050\003\000\360\010\001\064\221\011\001\200\122\012\005\100\371\137\001\023\353\240\000\000\124\010\201\000\221\051\005\000\161\141\377\377\124\022\000\000\024\000\035\100\275'
                    $BB printf '\010\040\040\036\355\001\000\124\037\035\000\271\011\001\100\371\211\001\000\264\052\255\122\371\112\001\000\264\053\215\122\371\054\165\102\271\153\175\254\233\313\000\000\264\101\001\100\275\041\010\040\036\101\105\000\274\153\005\000\361\201\377\377\124'
                    $BB printf '\364\117\106\251\300\003\137\326\213\142\100\271\213\000\000\065\353\063\104\051\254\057\074\051\300\003\137\326\267\137\074\051\300\003\137\326\050\011\035\022\212\142\100\271\152\001\000\065\014\102\073\325\053\005\033\022\177\001\001\161\141\000\000\124'
                    $BB printf '\010\002\200\122\004\000\000\024\037\101\000\161\101\000\000\124\010\000\200\122\014\102\033\325\300\003\137\326\353\003\010\052\010\011\035\022\212\142\100\271\052\001\000\065\153\005\033\022\177\001\001\161\141\000\000\124\010\002\200\122\300\003\137\326'
                    $BB printf '\037\101\000\161\101\000\000\124\010\000\200\122\300\003\137\326\240\276\100\271\000\001\000\065\366\000\000\065\350\176\020\123\011\040\212\122\037\001\011\153\141\000\000\124\340\076\000\022\367\003\037\052\300\003\137\326\150\072\150\271\310\001\000\064'
                    $BB printf '\151\202\117\371\152\206\117\371\077\001\012\353\100\001\000\124\053\205\100\370\253\377\377\264\154\141\100\271\154\377\377\065\154\045\100\371\153\051\100\371\237\001\013\353\340\376\377\124\350\003\037\052\300\003\137\326\213\000\000\124\210\142\100\271'
                    $BB printf '\110\000\000\064\015\307\373\027\300\003\137\326\166\000\000\064\100\000\000\066\120\045\372\027\300\003\137\326\050\003\000\320\023\001\016\271\373\007\000\271\300\003\137\326\150\142\100\271\150\003\000\065\133\003\000\264\050\003\000\320\011\001\116\271'
                    $BB printf '\051\011\000\121\077\005\000\161\151\002\000\124\010\001\064\221\011\001\200\122\012\005\100\371\137\001\023\353\240\000\000\124\010\201\000\221\051\005\000\161\141\377\377\124\041\377\377\027\011\001\100\371\111\001\000\264\052\111\101\371\053\115\101\371'
                    $BB printf '\137\001\013\353\300\000\000\124\114\011\100\271\237\005\000\161\141\000\000\124\364\117\106\251\151\250\373\027\025\377\377\027\000\021\100\275\341\003\047\036\000\150\041\036\002\020\056\036\000\170\042\036\355\342\226\122\055\032\247\162\243\001\047\036'
                    $BB printf '\000\040\043\036\212\345\377\124\000\025\100\275\000\040\043\036\052\345\377\124\037\035\000\271\153\377\377\027'
                } | $BB dd of="$AFP.tmp" bs=1 seek=2071552 count=1372 conv=notrunc 2>/dev/null &&
                [ "$($BB sha256sum "$AFP.tmp" 2>/dev/null | $BB cut -c1-64)" = "$AFJ_NEW" ] && mv -f "$AFP.tmp" "$AFP" ||
                { rm -f "$AFP.tmp"; echo "SoundBoosterPlus AudioFlinger patch: not made (hash after the change did not match); the image's own library stays"; }
        fi
        if [ "$($BB sha256sum "$AFP" 2>/dev/null | $BB cut -c1-64)" = "$AFJ_NEW" ]; then
            chmod 644 "$AFP"
            $BB chcon u:object_r:system_lib_file:s0 "$AFP" 2>/dev/null || true
            $BB mount --bind "$AFP" "$AFJ" && echo "Bound libaudioflinger_sb_patched.so -> $AFJ (SoundBoosterPlus ENOSYS + OneUI pipeline + multi-output)"
        fi
    fi
fi
# One UI 9.5's audio HAL client (libaudiohal@aidl.so, StreamHalAidl::getBufferSize) divides the primary
# module's stream buffer by 8 unless the HAL answers its l_uhq_buffer_scaling parameter with 0, an answer
# only One UI 9.5's own audio HALs give. On a phone whose AIDL audio HAL is older every output got an
# eighth of the HAL's buffer: Exynos A56, A57 and S26 FE sessions had a 120-frame primary and a 24-frame
# fast output (0.5 ms mix periods) where every other system on the same phones has 960 and 192, and the
# fast mixer underran thousands of times (S26 FE 4bb06b8c: 10799 underruns, 38579 overruns; A57
# 2ba7dba7: 1280): crackling sound. The session binds a copy without the division (one instruction,
# lsr #3 at 0x15bd18 -> nop), made here from the image's file only (sha256 pinned before and after); a
# phone already on One UI 9.5 keeps the image's. ONEOS_GUEST_AUDIO_BUFFER_SCALING=1 leaves it alone.
# 0.5.43: never `service list` here (0.5.39-0.5.42 did): it asks every service for its interface, One UI's
# surfaceflinger is frozen behind the gap splash at this point, so it never returned and the switch hung on
# the OneOS logo before the guest started (S22 Exynos ee0596c2, S23 FE 6110a679: the log ends at the
# renderfright line; the same hang as 0.4.11, guest_props.sh). Only a servicemanager lookup, with a timeout.
AHL="$ROOTFS/system/lib64/libaudiohal@aidl.so"
AHS="$STAGE/libaudiohal_aidl.session.so"
rm -f "$AHS"
HOST_ONEUI=$(getprop ro.build.version.oneui); case "$HOST_ONEUI" in ''|*[!0-9]*) HOST_ONEUI=0 ;; esac
# 0.5.79 test 3 (S26 FE SM-S741U on S741USQS4AZL3, @NelsonTheCoolCat fea721eb and f82a1e1e: "no audio
# programs work", the system hangs at the first song): this Exynos HAL asserts in
# AudioHalOdmAdapterStream::checkConditionBeforeWriteStream that each write on the primary stream is exactly
# one ALSA period ("bytes != current_pcm_size": 960 frames, 3840 bytes), and its stream descriptor now
# reports 8 periods (StreamHalAidl getBufferSize 30720 bytes). One UI 9.5's own division by 8 is that period;
# the half (beta 3) or whole buffer above wrote 4 or 8 periods, the HAL aborted every 6 s and the guest's
# audioserver hung (TimeCheck on IAudioFlinger::dump) until the system died. A HAL with that check gets the
# image's library as it is: with the check on, only one-period writes play, whatever the descriptor says.
AHL_STRICT=""
for f in /apex/com.android.hardware.audio.exynos/lib64/libaudioprimary_exynos.so /vendor/lib64/libaudioprimary_exynos.so; do
    [ -f "$f" ] && $BB grep -aqF 'bytes != current_pcm_size' "$f" 2>/dev/null && { AHL_STRICT="$f"; break; }
done
if [ -f "$AHL" ] && [ ! -L "$AHL" ] && [ -n "$AHL_STRICT" ] && [ "${ONEOS_GUEST_AUDIO_BUFFER_SCALING:-auto}" != 0 ] &&
   grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    echo "Audio buffers: One UI 9.5's audio client left as it is (the phone's audio HAL $AHL_STRICT takes only one-period writes; ONEOS_GUEST_AUDIO_BUFFER_SCALING=0 patches anyway)"
elif [ -f "$AHL" ] && [ ! -L "$AHL" ] && [ "${ONEOS_GUEST_AUDIO_BUFFER_SCALING:-0}" != 1 ] &&
   grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null &&
   [ "$HOST_ONEUI" -lt 90500 ] &&
   { $BB grep -rqs 'android.hardware.audio.core' /vendor/etc/vintf/ /odm/etc/vintf/ /apex/*/etc/vintf/ 2>/dev/null ||
     $BB timeout 5 service check android.hardware.audio.core.IModule/default 2>/dev/null | grep -q ': found'; }; then
    if $BB awk -v m="$AHL" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
        $BB umount -l "$AHL" 2>/dev/null || true
    fi
    # Known builds (the lsr #3 is at 0x15bd18 in each): sha256 before -> after the nop.
    # 0.5.79 (owner, A36 One UI 9.5 beta 3 12-16, "still hella laggy"): beta 3's library is another build with
    # the same instruction at the same place; it was left alone ("not the known One UI 9.5 one"), so the guest
    # ran 120/24-frame buffers and its audio threads woke 8 times as often (audio HAL + audioserver about 85 %
    # of one core while typing). Patched live: 960/960/192/144, the same as One UI 9.0 on the phone.
    case "$($BB sha256sum "$AHL" 2>/dev/null | $BB cut -c1-64)" in
        81df53b19c28a84ecbd204735a52ad436e3f93113473eca52fa3a79d00c226a3) AHS_NEW=63d55b95e12f3bfec30930e5a26e4824653df60347b41906d149e7e9bbfe01c9 ;;
        6d458fc3e8cd14f30d2d5ccbe4430c4094dc943d72e4692340820fb396a982fa) AHS_NEW=968dbef8a2ade5d4d56f4472b236714a8e130de07c11c64acb495cc3408ecf40 ;;
        *) AHS_NEW="" ;;
    esac
    # The new instruction: nop (the HAL's whole buffer), or for beta 3 lsr #1 (half of it). 0.5.80 (owner, A36 12-17):
    # with the whole buffer the main output mixed every 20 ms (960 frames, as One UI 9.0 on the phone) and keyboard
    # clicks, 44.1 kHz sound effects the fast path cannot take, came late ("sound delay in keyboard typing"); half of
    # it, 480/96 frames, "keyboard sounds seem better", still a quarter of the wake-ups of the 1/8 buffers.
    AHS_INS='\037\040\003\325'
    case "$AHS_NEW" in 968dbef8*) AHS_INS='\010\375\101\323' ;; esac
    if [ -z "$AHS_NEW" ]; then
        echo "Audio buffers: the image's libaudiohal@aidl.so is not a known One UI 9.5 one; left as it is"
    elif cp "$AHL" "$AHS" &&
         $BB printf "$AHS_INS" | $BB dd of="$AHS" bs=1 seek=1424664 count=4 conv=notrunc 2>/dev/null &&
         [ "$($BB sha256sum "$AHS" 2>/dev/null | $BB cut -c1-64)" = "$AHS_NEW" ] &&
         chmod 644 "$AHS" && chown 0:0 "$AHS" &&
         { $BB chcon u:object_r:system_lib_file:s0 "$AHS" 2>/dev/null || true; } &&
         $BB mount --bind "$AHS" "$AHL"; then
        echo "Audio buffers: One UI 9.5's audio client keeps the HAL's whole stream buffer (One UI ${HOST_ONEUI} audio HAL; no 1/8 buffers, no crackling)"
    else
        rm -f "$AHS"
        echo "!!! Audio buffers: could not make or bind libaudiohal@aidl.so without the 1/8 buffers; sound may crackle"
    fi
elif [ -f "$AHL" ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    echo "Audio buffers: the image's libaudiohal@aidl.so left as it is (One UI ${HOST_ONEUI}; ONEOS_GUEST_AUDIO_BUFFER_SCALING=${ONEOS_GUEST_AUDIO_BUFFER_SCALING:-0}; no AIDL audio HAL found)"
fi
# ColorOS 17 (coloros17-findx9u-in-1105) extends AudioHalVolumeCurve::DeviceCategory with A2DP (5)
# and USB_HEADSET (6). Samsung's AIDL audio HAL (IConfig::getEngineConfig) only returns AOSP
# categories 0..4 (HEADSET..HEARING_AID), so every A2DP/USB_HEADSET lookup logs
# "E APM::VolumeCurve: Invalid device category 5/6 for Volume Curve" and falls back to 0.0 dB
# (100% maximum volume even at slider step 1 on non-AVRCP-AbsVol speakers and for ring/notif/system).
# Hook DevicesFactoryHalAidl::getEngineConfig (0x13eea4 -> 0x170010, PHDR[2] filesz/memsz 0x128010 ->
# 0x128300) to append deep-copied HEADSET (0) curves for missing categories 5 and 6 before
# ndk2cpp_AudioHalEngineConfig. Guest libaudiohal@aidl.so only; host /vendor untouched. Hash-pinned
# before and after. ONEOS_GUEST_AIDL_VOL_CURVE_PATCH=0 leaves it alone.
AHC_OLD=b056128f615cfea0e5b124b9038fe5871baf18230bd0119d0c1c2c07c3f5220d
AHC_NEW=31604333cc8a25db683471fe96e8115ca3bd74434090cf0e4f56ceff9c8e0df6
AHC="$STAGE/libaudiohal_aidl_volcurve.so"
# 0.5.80 (A36 One UI 9.5 beta 3 12-17: 120/24-frame buffers again after "Audio buffers: ... keeps the HAL's whole
# stream buffer"): this block unmounted whatever was bound on the library before it checked for ColorOS's, so since
# PR #456 (12-06) it took the One UI 9.5 copy above off again in every One UI 9.5 session on an AIDL audio HAL
# (A56, A57, S26 FE, A36) and the guest ran 1/8 buffers. Not when that copy was made this start.
if [ "${ONEOS_GUEST_AIDL_VOL_CURVE_PATCH:-1}" = 1 ] && [ ! -f "$AHS" ] && [ -f "$AHL" ] && [ ! -L "$AHL" ] &&
   { $BB grep -rqs 'android.hardware.audio.core' /vendor/etc/vintf/ /odm/etc/vintf/ /apex/*/etc/vintf/ 2>/dev/null ||
     $BB timeout 5 service check android.hardware.audio.core.IModule/default 2>/dev/null | grep -q ': found'; }; then
    if $BB awk -v m="$AHL" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo 2>/dev/null; then
        $BB umount -l "$AHL" 2>/dev/null || true
    fi
    if [ "$($BB sha256sum "$AHL" 2>/dev/null | $BB cut -c1-64)" = "$AHC_OLD" ]; then
        if [ "$($BB sha256sum "$AHC" 2>/dev/null | $BB cut -c1-64)" != "$AHC_NEW" ]; then
            cp "$AHL" "$AHC.tmp" &&
                $BB printf '\000\203\022\000\000\000\000\000\000\203\022\000\000\000\000\000' | $BB dd of="$AHC.tmp" bs=1 seek=208 count=16 conv=notrunc 2>/dev/null &&
                $BB printf '\133\304\000\224' | $BB dd of="$AHC.tmp" bs=1 seek=1306276 count=4 conv=notrunc 2>/dev/null &&
                {
                    $BB printf '\077\043\003\325\375\173\271\251\375\003\000\221\363\123\001\251\365\133\002\251\367\143\003\251\371\153\004\251\373\163\005\251\340\043\006\251\200\011\000\264\023\120\102\251\123\011\000\264\177\002\024\353\002\011\000\124\165\132\102\251\165\010\000\264'
                    $BB printf '\277\002\026\353\042\010\000\124\367\003\025\252\170\000\200\122\351\003\025\252\052\001\100\071\152\000\000\065\367\003\011\252\010\000\000\024\137\025\000\161\141\000\000\124\030\003\037\022\004\000\000\024\137\031\000\161\101\000\000\124\030\003\000\022'
                    $BB printf '\051\201\000\221\077\001\026\353\143\376\377\124\370\005\000\064\331\002\025\313\037\017\000\161\011\004\200\322\012\010\200\322\111\001\211\232\072\003\011\213\340\003\032\252\245\371\377\227\300\004\000\264\373\003\000\252\341\003\025\252\342\003\031\252'
                    $BB printf '\270\377\377\227\174\003\031\213\351\252\100\251\026\000\200\322\211\000\000\264\137\001\011\353\111\000\000\124\126\001\011\313\271\000\200\122\370\001\000\066\231\003\000\371\237\377\000\251\237\017\000\371\126\001\000\264\340\003\026\252\221\371\377\227'
                    $BB printf '\340\000\000\264\200\007\000\371\011\000\026\213\211\047\001\251\341\006\100\371\342\003\026\252\242\377\377\227\234\203\000\221\030\177\001\123\071\007\000\021\370\375\377\065\141\032\100\371\340\003\025\252\041\000\000\313\216\371\377\227\151\003\032\213'
                    $BB printf '\173\022\000\371\151\246\002\251\163\342\000\221\177\002\024\353\103\367\377\124\340\043\106\251\373\163\105\251\371\153\104\251\367\143\103\251\365\133\102\251\363\123\101\251\375\173\307\250\277\043\003\325\101\376\377\027'
                } | $BB dd of="$AHC.tmp" bs=1 seek=1507344 count=376 conv=notrunc 2>/dev/null &&
                [ "$($BB sha256sum "$AHC.tmp" 2>/dev/null | $BB cut -c1-64)" = "$AHC_NEW" ] && mv -f "$AHC.tmp" "$AHC" ||
                { rm -f "$AHC.tmp"; echo "Audio volume curves: ColorOS 17 libaudiohal@aidl.so patch not made (hash after the change did not match); the image's own library stays"; }
        fi
        if [ "$($BB sha256sum "$AHC" 2>/dev/null | $BB cut -c1-64)" = "$AHC_NEW" ]; then
            chmod 644 "$AHC" && { chown 0:0 "$AHC" 2>/dev/null || true; }
            $BB chcon u:object_r:system_lib_file:s0 "$AHC" 2>/dev/null || true
            $BB mount --bind "$AHC" "$AHL" && echo "Bound libaudiohal_aidl_volcurve.so -> $AHL (ColorOS 17 AIDL A2DP/USB_HEADSET volume curves)"
        fi
    fi
fi
# libcomposer_ext_patched.so (vivo OriginOS, MediaTek): its ComposerExt client
# asked 21 times, 100 ms apart, for MediaTek's IComposerExt (no such service on
# a Samsung vendor) on every display power-mode change, stalling SurfaceFlinger
# 2.2 s each time (seventh run: about 25 s from cover to inner). The patched one
# gives up after the first try (make-overlays.sh, pinned to the image's build).
HCE="$GUEST_SYSTEM_EXT/lib64/libcomposer_ext.so"
if [ -f "$STAGE/libcomposer_ext_patched.so" ] && [ -f "$HCE" ] && [ ! -L "$HCE" ]; then
    chmod 644 "$STAGE/libcomposer_ext_patched.so"
    $BB chcon u:object_r:system_lib_file:s0 "$STAGE/libcomposer_ext_patched.so" 2>/dev/null || true
    $BB umount -l "$HCE" 2>/dev/null || true
    $BB mount --bind "$STAGE/libcomposer_ext_patched.so" "$HCE" &&
        echo "Bound libcomposer_ext_patched.so -> $HCE (one IComposerExt try)"
fi
# MediaTek's frame hooks in every app's libgui (libged_kpi.so: the GPU's /proc/ged;
# libdisp_dejitter.so: the display's frame timestamps) fail on a Qualcomm phone,
# every frame, with three to six log lines (tenth CN run: 157 000 lines in 12 minutes,
# logd dropping 1 219 times). libgui loads both with dlopen and runs without them;
# nothing links them. Hidden from the guest (vivo images; ONEOS_GUEST_MTK_FRAME_HOOKS=1
# keeps them).
if [ -e "$ROOTFS/system/framework/vivo-services.jar" ] && [ "${ONEOS_GUEST_MTK_FRAME_HOOKS:-0}" != 1 ]; then
    : > "$STAGE/oneos_empty_lib" && chmod 644 "$STAGE/oneos_empty_lib"
    for l in libged_kpi.so libdisp_dejitter.so; do
        for d in "$GUEST_SYSTEM_EXT/lib64" "$GUEST_SYSTEM_EXT/lib"; do
            [ -f "$d/$l" ] && [ ! -L "$d/$l" ] || continue
            $BB umount -l "$d/$l" 2>/dev/null || true
            $BB mount --bind "$STAGE/oneos_empty_lib" "$d/$l" && echo "Hid guest ${d#"$ROOTFS"/}/$l (MediaTek frame hook without its driver)"
        done
    done
fi
if [ -f "$STAGE/libaudio_aidl_conversion_common_cpp_patched.so" ]; then
    $BB umount -l "$ROOTFS/system/lib64/libaudio_aidl_conversion_common_cpp.so" 2>/dev/null || true
    $BB mount --bind "$STAGE/libaudio_aidl_conversion_common_cpp_patched.so" "$ROOTFS/system/lib64/libaudio_aidl_conversion_common_cpp.so"
    echo "Bound libaudio_aidl_conversion_common_cpp_patched.so"
fi
if [ -f "$STAGE/libaudioclient_aidl_conversion_patched.so" ]; then
    $BB umount -l "$ROOTFS/system/lib64/libaudioclient_aidl_conversion.so" 2>/dev/null || true
    $BB mount --bind "$STAGE/libaudioclient_aidl_conversion_patched.so" "$ROOTFS/system/lib64/libaudioclient_aidl_conversion.so"
    echo "Bound libaudioclient_aidl_conversion_patched.so"
fi
if [ -f "$STAGE/framework-res_patched.apk" ]; then
    $BB umount -l "$ROOTFS/system/framework/framework-res.apk" 2>/dev/null || true
    $BB mount --bind "$STAGE/framework-res_patched.apk" "$ROOTFS/system/framework/framework-res.apk"
    echo "Bound framework-res_patched.apk -> $ROOTFS/system/framework/framework-res.apk"
fi

if [ -f "$STAGE/PermissionController_patched.apk" ]; then
    chmod 644 "$STAGE/PermissionController_patched.apk"
    PERM_APK=$(find "$ROOTFS/apex/com.android.permission" -name "PermissionController.apk" 2>/dev/null | head -n 1)
    if [ -n "$PERM_APK" ]; then
        $BB umount -l "$PERM_APK" 2>/dev/null || true
        $BB mount --bind "$STAGE/PermissionController_patched.apk" "$PERM_APK"
        echo "Bound PermissionController_patched.apk -> $PERM_APK"
    fi
fi



echo "=== 5. $(date +%T) Setting up Isolated Data & Bridges ==="
mkdir -p "$STAGE/data/adb" "$STAGE/data/apex" "$STAGE/data/dalvik-cache/arm64"

# Give the guest the host's authorised ADB keys, so this machine is accepted
# silently. (ColorOS 17's guest system_server does run an AdbDebuggingManager:
# it drives One UI's adbd over /dev/socket/adbd, which is how Wireless debugging
# pairs in the guest; see the bind of /data/misc/adb further down.)
# Pre-seed adb_enabled=1 into the guest's settings before its system_server runs.
# The in-boot fix (in fix_app_dirs.sh) only lands once the framework is up, but
# UsbDeviceManager drops the adb USB function within seconds of system_server
# starting -- which is why adb dies right after the guest boots and macOS stops
# seeing the phone entirely. Writing the XML now keeps the gadget stable through
# the whole boot.
GSET="$STAGE/data/system/users/0/settings_global.xml"
# OneOS: only ever change the value of an existing entry, and only in a text
# XML file. Inserting <setting id="adb_enabled" ...> gave the entry a non-numeric
# id; ColorOS's SettingsProvider then failed to parse settings_global.xml, moved
# it aside and aborted system_server ("No fallback file found"). Any line a
# previous run inserted is removed again. If there is no entry yet, the UI
# activator's "settings put global adb_enabled 1" sets it once the guest is up.
# Each key is checked after the edit and that one edit is undone if the file
# did not come out as expected.
seed_settings() {
    f=$1; label=$2; shift 2
    [ -f "$f" ] && [ "$(head -c 5 "$f")" = "<?xml" ] || { echo "Guest $label: no text settings file, not seeded"; return; }
    for kv in "$@"; do
        k=${kv%=*}; v=${kv#*=}
        cp -f "$f" "$f.oneos-prev"
        if grep -q "name=\"$k\" " "$f"; then
            if grep "name=\"$k\" " "$f" | grep -q ' value="'; then
                sed -i "/name=\"$k\" /s/ value=\"[^\"]*\"/ value=\"$v\"/" "$f"
            else
                sed -i "s/ name=\"$k\" / name=\"$k\" value=\"$v\" /" "$f"
            fi
        else
            NEXT_ID=$(( $(grep -o ' id="[0-9]*"' "$f" | tr -dc '0-9\n' | sort -n | tail -1) + 1 ))
            sed -i "s#</settings>#<setting id=\"$NEXT_ID\" name=\"$k\" value=\"$v\" package=\"android\" />\n</settings>#" "$f"
        fi
        if [ "$(grep -c "name=\"$k\" value=\"$v\"" "$f")" != 1 ] || ! tail -c 32 "$f" | grep -q '</settings>'; then
            cp -f "$f.oneos-prev" "$f"
            echo "WARNING: Guest $label: could not set $k=$v, left as it was"
        else
            echo "Guest $label: $k=$v"
        fi
    done
    rm -f "$f.oneos-prev"
}
# A first ColorOS boot that died part-way leaves some of user 0's settings
# files and not the others. SettingsProvider then takes the upgrade path and
# crashes on the missing one in every later session (Galaxy S25, 2026-10-23:
# "No settings state /data/system/users/0/settings_global.xml", "Upgrading
# settings for user: 0 ... from version: 201", then a NullPointerException in
# SettingsRegistry$UpgradeController.onUpgradeLocked and system_server gone).
# Such a partial set is moved aside (never deleted) so ColorOS writes all three
# fresh. A stage that ran fine has all three; one never booted has none.
U0="$STAGE/data/system/users/0"
s_have=0; s_miss=0
for n in settings_global.xml settings_secure.xml settings_system.xml; do
    if [ -f "$U0/$n" ]; then s_have=$((s_have + 1)); else s_miss=$((s_miss + 1)); fi
done
if [ "$s_have" -gt 0 ] && [ "$s_miss" -gt 0 ]; then
    s_aside="$U0/oneos-partial-settings-$(date +%s)"
    if mkdir -p "$s_aside"; then
        for n in settings_global.xml settings_secure.xml settings_system.xml; do
            for f in "$U0/$n" "$U0/$n.fallback" "$U0/$n.bak"; do
                [ -f "$f" ] && mv -f "$f" "$s_aside/"
            done
        done
        echo "Guest settings: a partial set from an earlier first boot ($s_have of 3 files) moved to ${s_aside#$STAGE/}; ColorOS writes all three fresh"
    else
        echo "WARNING: guest settings are a partial set ($s_have of 3 files) and could not be moved aside"
    fi
fi
sed -i '/<setting id="adb_enabled" /d' "$GSET" 2>/dev/null
# adb_enabled=1: without it the guest's UsbDeviceManager drops adb from the
# USB gadget seconds after its system_server starts.
# OneOS: only when One UI has USB debugging on (oneos_switch.sh saved it
# in host_adb_on); a phone without it does not get adb from the guest either.
# data/oneos_host_adb tells fix_app_dirs.sh the same.
HOST_ADB=$(cat "$STAGE/host_adb_on" 2>/dev/null)
ADB_SEED=""
if [ "$HOST_ADB" = 1 ]; then
    ADB_SEED=adb_enabled=1; touch "$STAGE/data/oneos_host_adb"
else
    rm -f "$STAGE/data/oneos_host_adb"
fi
echo "Guest adb: $([ "$HOST_ADB" = 1 ] && echo 'on (One UI has USB debugging on)' || echo 'left alone (One UI has USB debugging off)')"
# auto_time=0 / auto_time_zone=0: the clock is the host's, and ColorOS's time
# detection set it to 1 Jan 2026 during a session.
# device_provisioned=1 / user_setup_complete=1: the image has no setup wizard,
# but with them at 0 ColorOS keeps the device in "setup" mode: the phone app
# opens its APN list over the home screen, Quick Settings, notifications and
# the home gesture stay off, and mobile data is forced off. Set before boot so
# no setup-complete observer fires (one writes persist.sys.* props).
# launcher_support_card_no_padding=1 (what the launcher itself writes): with it
# missing, Launcher.onCreate queries its own provider on the main thread, a
# suspect for the onCreate hang in runs 23-25.
# With Google services presented (GMS_WANT, top) the two provisioned keys are
# left to Pixel's setup wizard, which sets both when it finishes: a stage it
# has set up already has them, one it has not keeps its wizard.
# vivo OriginOS: the only wizard is vivo's (com.vivo.setupwizard), and it stops at
# its vivo account step (fifth CN run: nothing there, no way on). Setup is marked
# done before boot, Google services or not; a Google account can be added in
# Settings. vivo's wizard also reads setup_wizard_has_run (Secure, then System).
# ONEOS_GUEST_VIVO_SETUP=1 keeps the wizard.
PROV_GLOBAL=device_provisioned=1
PROV_SECURE=user_setup_complete=1
if [ "$GMS_WANT" = 1 ]; then
    if [ -f "$ROOTFS/system/framework/vivo-services.jar" ] && [ "${ONEOS_GUEST_VIVO_SETUP:-0}" != 1 ]; then
        PROV_SECURE="user_setup_complete=1 setup_wizard_has_run=1"
        echo "Guest setup: marked done (vivo's setup wizard stops at its vivo account; ONEOS_GUEST_VIVO_SETUP=1 keeps it)"
    else
        PROV_GLOBAL=""; PROV_SECURE=""
        echo "Guest setup: device_provisioned / user_setup_complete left to Pixel's setup wizard (Google services presented)"
    fi
fi
seed_settings "$GSET" settings_global $ADB_SEED auto_time=0 auto_time_zone=0 $PROV_GLOBAL launcher_support_card_no_padding=1
[ -z "$PROV_SECURE" ] || seed_settings "$STAGE/data/system/users/0/settings_secure.xml" settings_secure $PROV_SECURE
if [ "${HOST_5G:-0}" = 1 ] && [ -n "${GUEST_SYSTEM_EXT:-}" ] && [ -f "$GUEST_SYSTEM_EXT/framework/oplus-telephony-common.jar" ]; then
    seed_settings "$GSET" settings_global oplus_customize_5g_test_version=1
    echo "Guest 5G UI: seeded oplus_customize_5g_test_version=1"
fi
# 0.5.56: One UI's Separate app sound left on in the guest (global multisound_state=1) is sent to the audio policy
# at every audioserver start; at boot its Bluetooth output is not there yet and audioserver dies in
# AudioPolicyManager::setMultiSoundEnabled (SIGSEGV), restarts, gets it again: black screen until a forced reset
# (Galaxy S25, One UI 9.5 S26U image, report 3b195e10, 9 crashes in 90 s). Off at start; it can be switched on
# again in the session once the headphones are connected. ONEOS_GUEST_KEEP_MULTISOUND=1 keeps it.
if [ "${ONEOS_GUEST_KEEP_MULTISOUND:-0}" != 1 ] && grep -q 'name="multisound_state" value="1"' "$GSET" 2>/dev/null; then
    seed_settings "$GSET" settings_global multisound_state=0
fi

echo "=== 5.1 $(date +%T) settings seeded ==="
# The switcher's return combo (hold Volume Up + Volume Down 3 s, read on the
# host) is also Android's accessibility shortcut, and ColorOS aims that at
# TalkBack: settings_secure id 26, accessibility_shortcut_target_service from
# SettingsProvider's config_preinstalled_screen_reader_service, written at the
# guest's first boot. Run 34 (all.log): the first hold showed the shortcut's
# warning dialog at 16:43:59.409 and saved accessibility_shortcut_dialog_shown=1;
# the host watcher acted only at 16:44:06, so the user held the keys again, and
# with the dialog seen the shortcut needs only 1 s: TalkBack came on at
# 16:44:02.839 (enabled_accessibility_services, accessibility_enabled,
# touch_exploration_enabled: ids 1145-1148 in the staged file, all four new in
# run 34). An empty target turns the shortcut off (a missing one
# would fall back to config_defaultAccessibilityService): KeyGestureController
# then has no rule for the chord and the keys stay volume keys. Done only while
# the target is still the factory TalkBack one, so a shortcut picked later in
# Settings is kept; TalkBack goes off with it only when it is the sole enabled
# service, as the shortcut left it. ONEOS_GUEST_A11Y_SHORTCUT=1 keeps
# ColorOS's shortcut.
SSET="$STAGE/data/system/users/0/settings_secure.xml"
if [ "${ONEOS_GUEST_A11Y_SHORTCUT:-0}" != 1 ] &&
   grep -q 'name="accessibility_shortcut_target_service" value="com\.google\.android\.marvin\.talkback/' "$SSET" 2>/dev/null; then
    A11Y="accessibility_shortcut_target_service="
    grep -q 'name="accessibility_shortcut_dialog_shown" value="1"' "$SSET" && A11Y="$A11Y accessibility_shortcut_dialog_shown=0"
    grep -q -E 'name="enabled_accessibility_services" value="com\.google\.android\.marvin\.talkback/[^":]*TalkBackService"' "$SSET" &&
        A11Y="$A11Y enabled_accessibility_services= accessibility_enabled=0 touch_exploration_enabled=0"
    seed_settings "$SSET" settings_secure $A11Y
fi
A11T=$(sed -n 's/.* name="accessibility_shortcut_target_service" value="\([^"]*\)".*/\1/p' "$SSET" 2>/dev/null | head -n 1)
A11S=$(sed -n 's/.* name="enabled_accessibility_services" value="\([^"]*\)".*/\1/p' "$SSET" 2>/dev/null | head -n 1)
echo "Guest accessibility shortcut target: ${A11T:-none}; enabled services: ${A11S:-none}"

# Mobile data follows One UI's switch (oneos_switch.sh [4/6] saved it).
# Run 33: the guest's mobile_data and mobile_data2 were 0 (sub 2 = SIM 2 is
# the guest's data SIM, multi_sim_data_call=2) while One UI had mobile_data=1,
# so ColorOS never set up a data call (DSMGR-1 mIsDataEnabled=false all
# session), SIM 2's NR leg came without a data context id (all.log
# 14:42:04-14:42:12, mContextIds=[]) and the 5G icon could not show. On Wi-Fi
# nothing changes: mobile_data_always_on is 0, so no cellular data call while
# Wi-Fi is the default network. ONEOS_GUEST_MOBILE_DATA=0 leaves the guest's
# own values (the switch in ColorOS's Quick Settings is kept across sessions).
HMD=$(cat "$STAGE/host_mobile_data" 2>/dev/null)
GDDS=$(sed -n 's/.*name="multi_sim_data_call" value="\([0-9][0-9]*\)".*/\1/p' "$GSET" 2>/dev/null | head -1)
# 0.4.87: HyperOS keeps the switch per SIM slot, not per subscription: on a
# MIUI ROM DataSettingsManager.isUserDataEnabled reads mobile_data<phone id>
# (telephony-common.jar). S25 Ultra ba784a19: the SIM was sub 1 in slot 0, so
# mobile_data1=1 switched the empty slot 1 on and left the SIM's slot off
# ("Data disallowed reasons: DATA_DISABLED" all session, no data call asked).
# Both slots, as HyperOS's own switch sets them; with two SIMs its framework
# turns the one that is not the data SIM off again. No guest data sub needed.
# A first start has no settings file yet: HyperOS starts with the switch off.
if [ "${ONEOS_GUEST_MOBILE_DATA:-1}" = 1 ] && [ "$HMD" = 1 ] &&
    { [ -e "$MIUI_FW/miui-services.jar" ] || [ -L "$MIUI_FW/miui-services.jar" ]; }; then
    seed_settings "$GSET" settings_global mobile_data=1 mobile_data0=1 mobile_data1=1
elif [ "${ONEOS_GUEST_MOBILE_DATA:-1}" = 1 ] && [ "$HMD" = 1 ] && [ -n "$GDDS" ]; then
    seed_settings "$GSET" settings_global mobile_data=1 "mobile_data$GDDS=1"
else
    echo "Guest mobile data: left as it is (One UI: ${HMD:-unknown}, guest data sub: ${GDDS:-none})"
fi
# One UI 9.5 on the Fold8 / F8U: the taskbar defaults One UI writes on a fold's first boot. A guest whose first boot
# ran without the fold profile (F8U 12-02: the profile was skipped) never got them: the taskbar window came up empty
# and stayed hidden until the user switched Taskbar off and on, which wrote these four. Only where task_bar is unset.
if [ "$ONEUI95_IMAGE" = 1 ] && case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac &&
   [ -f "$GSET" ] && ! grep -q 'name="task_bar" ' "$GSET"; then
    seed_settings "$GSET" settings_global task_bar=1 taskbar_style_type=1 sem_task_bar_available=1 taskbar_recent_apps_enabled=1
fi
# A binary-XML settings file (Pixel: starts with ABX) cannot be read here:
# run 43 printed "not forced" for it every time. The UI activator sets and
# logs the guest's density then (oneos_switch.sh, run 44).
if [ "$(head -c 3 "$SSET" 2>/dev/null)" = ABX ]; then
    echo "Guest display size: binary settings, set by the UI activator"
else
    echo "Guest display size: $(grep -o 'name="display_density_forced" value="[^"]*"' "$SSET" 2>/dev/null || echo 'not forced')"
fi
echo "=== 5.2 $(date +%T) accessibility, mobile data, density ==="
# ColorOS's cover screen on a fold (owner, 0.4.10 on the Z Fold8 Ultra: "outer
# display looks 720p", "set to high, still looks blurry"). The guest drew it at
# the panel's full 1080 x 2520 (SurfaceFlinger: 1:1 projection, full-size
# window buffers), but at Samsung's shared ro.sf.lcd_density 480, a 360 dp wide
# phone layout, about 14% larger than One UI's 420 on the same 422 dpi panel.
# The cover gets its own forced density in the guest's display_settings.xml,
# keyed like WindowManager keys it (the uniqueId, or port:<n> when the file
# says identifier 1), so the inner panel and Settings.Secure
# display_density_forced (display 0 at boot, whichever panel it is) stay as
# they are: auto = the panel's real dpi down to a multiple of 20 (420 here,
# also one of ColorOS's own display sizes), only under the base density, and
# never over a size chosen in the guest (an entry with forcedDensity).
# ONEOS_GUEST_COVER_DENSITY=off|auto|<dpi 120-640>.
# HyperOS too (run 10, owner: "feels like a zoomed in fold display like the
# dynamic island stuff is going out of bounds"): its cover ran at 480, 360 dp,
# and the Dynamic Island's window went past the right edge. Not the Pixel
# image, whose own cover is a 480 phone layout.
DSET="$STAGE/data/system/display_settings.xml"
CVD=$(cat "$STAGE/host_cover_display" 2>/dev/null)
CDEN="${ONEOS_GUEST_COVER_DENSITY:-auto}"
CV_GUEST=""
[ -e "$ROOTFS/system/framework/oplus-services.jar" ] && CV_GUEST=ColorOS
{ [ -e "$ROOTFS/system_ext/framework/miui-services.jar" ] || [ -e "$ROOTFS/system/system_ext/framework/miui-services.jar" ]; } && CV_GUEST=HyperOS
# A fold without ro.sf.lcd_density (11-19 report 080a3fee, Z Fold7 on One UI 9.5): SurfaceFlinger
# falls back to 213 (ACONFIGURATION_DENSITY_TV) on both panels, "sw811dp ... 213dpi" on the 422 dpi
# cover, a tablet layout with tiny targets ("resolution extremely large, hard to click"). Every
# guest's cover then gets the panel's own density, the base counted as 213.
CV_BASE=$(getprop ro.sf.lcd_density)
case "$CV_BASE" in ''|*[!0-9]*) CV_BASE=213 ;; esac
[ -z "$CV_GUEST" ] && [ "$CV_BASE" -le 213 ] && CV_GUEST="this system (no ro.sf.lcd_density, base 213)"
if [ "$FORM" != fold ] || [ -z "$CV_GUEST" ] || [ "$CDEN" = off ]; then
    :
elif [ "$(echo "$CVD" | wc -w)" != 5 ]; then
    echo "Cover density: not set (the cover panel was not read)"
else
    set -- $CVD
    CV_UID=$1 CV_PORT=$2 CV_XDPI=$5
    BASE=$CV_BASE
    case "$CDEN" in
        auto) CDEN=$((CV_XDPI / 20 * 20)) ;;
        [1-9][0-9][0-9]) [ "$CDEN" -ge 120 ] && [ "$CDEN" -le 640 ] || CDEN=0 ;;
        *) CDEN=0 ;;
    esac
    if [ "$CDEN" -lt 120 ] 2>/dev/null || [ -z "$BASE" ] || [ "$CDEN" -ge "$BASE" ]; then
        echo "Cover density: left at ${BASE:-the base} (${ONEOS_GUEST_COVER_DENSITY:-auto} gives $CDEN for $CV_XDPI dpi)"
    else
        mkdir -p "$STAGE/data/system"
        DTXT="$STAGE/display_settings.txt"
        rm -f "$DTXT"
        if [ ! -s "$DSET" ]; then
            printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" '<display-settings>' '</display-settings>' > "$DTXT"
        elif [ "$(head -c 3 "$DSET")" = ABX ]; then
            abx2xml "$DSET" "$DTXT" 2>/dev/null || rm -f "$DTXT"
        else
            cp "$DSET" "$DTXT"
        fi
        IDT=$(sed -n 's/.*<config identifier="\([0-9]*\)".*/\1/p' "$DTXT" /vendor/etc/display_settings.xml 2>/dev/null | head -n 1)
        CV_NAME=$CV_UID; [ "$IDT" = 1 ] && CV_NAME="port:$CV_PORT"
        if [ ! -s "$DTXT" ] || ! grep -q '</display-settings>' "$DTXT"; then
            echo "Cover density: not set (display_settings.xml not readable)"
        elif grep "<display name=\"$CV_NAME\"" "$DTXT" | grep -q 'forcedDensity='; then
            echo "Cover density: $(grep "<display name=\"$CV_NAME\"" "$DTXT" | sed -n 's/.*forcedDensity="\([0-9]*\)".*/\1/p') kept (chosen in $CV_GUEST)"
        else
            if grep -q "<display name=\"$CV_NAME\"" "$DTXT"; then
                sed -i "s|<display name=\"$CV_NAME\"|<display name=\"$CV_NAME\" forcedDensity=\"$CDEN\"|" "$DTXT"
            else
                awk -v e="<display name=\"$CV_NAME\" forcedDensity=\"$CDEN\" />" '/<\/display-settings>/ { print e } { print }' "$DTXT" > "$DTXT.new" && mv -f "$DTXT.new" "$DTXT"
            fi
            CTX=$(ls -Z "$DSET" 2>/dev/null | awk '{ print $1 }')
            case "$CTX" in u:object_r:*) ;; *) CTX=u:object_r:system_data_file:s0 ;; esac
            if grep -q "forcedDensity=\"$CDEN\"" "$DTXT" && mv -f "$DTXT" "$DSET"; then
                chown 1000:1000 "$DSET"; chmod 600 "$DSET"; $BB chcon "$CTX" "$DSET" 2>/dev/null
                echo "Cover density: $CDEN for $CV_NAME ($CV_XDPI dpi panel, base $BASE)"
            else
                echo "Cover density: not set (display_settings.xml not written)"
            fi
        fi
        rm -f "$DTXT" "$DTXT.new"
    fi
fi
# 0.5.40, One UI 9.5 (owner, S22 Ultra test13 and S24 Ultra 8224e3b4): Screen resolution QHD -> FHD/HD in the
# guest's settings left the screen zoomed out, and switching back did not undo it; only a reset did. The switch
# is a forced size (and density) in the guest's display_settings.xml, which WindowManager reapplies at every
# boot. A new session starts without it: an entry with forcedWidth loses forcedWidth, forcedHeight and its
# forcedDensity (the resolution switch sets them together); a density chosen alone (Screen zoom) stays.
# ONEOS_GUEST_KEEP_FORCED_SIZE=1 leaves the file alone.
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ -s "$DSET" ] && [ "${ONEOS_GUEST_KEEP_FORCED_SIZE:-0}" != 1 ]; then
    DTXT="$STAGE/display_settings.txt"
    rm -f "$DTXT" "$DTXT.new"
    if [ "$(head -c 3 "$DSET")" = ABX ]; then
        abx2xml "$DSET" "$DTXT" 2>/dev/null || rm -f "$DTXT"
    else
        cp "$DSET" "$DTXT"
    fi
    if [ -s "$DTXT" ] && grep -q 'forcedWidth=' "$DTXT"; then
        FS_WAS=$(grep -oE 'forcedWidth="[0-9]*" forcedHeight="[0-9]*"|forcedHeight="[0-9]*" forcedWidth="[0-9]*"' "$DTXT" | head -n 1)
        awk '/<display / && /forcedWidth=/ { gsub(/ forced(Width|Height|Density)="[0-9]*"/, "") } { print }' "$DTXT" > "$DTXT.new"
        CTX=$(ls -Z "$DSET" 2>/dev/null | awk '{ print $1 }')
        case "$CTX" in u:object_r:*) ;; *) CTX=u:object_r:system_data_file:s0 ;; esac
        if grep -q '</display-settings>' "$DTXT.new" && ! grep -q 'forcedWidth=' "$DTXT.new" && mv -f "$DTXT.new" "$DSET"; then
            chown 1000:1000 "$DSET"; chmod 600 "$DSET"; $BB chcon "$CTX" "$DSET" 2>/dev/null
            echo "Screen resolution: the guest's forced size (${FS_WAS:-?}) cleared for this session (One UI 9.5's resolution switch does not undo itself here)"
        else
            echo "!!! Screen resolution: could not clear the guest's forced size in display_settings.xml"
        fi
    fi
    rm -f "$DTXT" "$DTXT.new"
fi

echo "=== 5.3 $(date +%T) cover density ==="
# OxygenOS's status bar on another phone's panel (0.4.81). The image carries its
# own phone's stable display size (1272 x 2772, config_stableDeviceDisplayWidth
# and Height), DisplayManager keeps it ("mStableDisplaySize=Point(1272, 2772)" in
# all OxygenOS reports of 0.4.72 to 0.4.74, on 1080 and 1440 px panels alike) and
# OPPO's SystemUI sorts the camera hole by halves of that width: a centred hole
# came out HOLE_LEFT_TYPE on the M55s (5514dd7b, 4cb0e1ad: 509..571 of 1080) and
# the A24 (80412f38), HOLE_RIGHT_TYPE on the S22 Ultra (1cb56737: 683..758 of
# 1440), and the status bar laid its clock and icons out for a corner hole.
# ColorOS has no such resource, takes the panel's size (A34 7e5896b0: 1080,
# HOLE_CENTER_TYPE) and is right while the host and guest use the same panel
# mode.  On a QHD Galaxy left at FHD+ in One UI, however, the ColorOS guest
# starts the whole 1440 px panel while display-manager-state.xml still says
# 1080 px.  Components which use DisplayManager's stable size then disagree
# with the components which use the active display.  The size DisplayManager
# has saved in display-manager-state.xml wins over the resource, so the panel's
# own size (oneos_switch.sh: host_panel_size) is written there before every
# OxygenOS and ColorOS boot. Not on a fold (two panels, one stable size).
# ONEOS_GUEST_STABLE_SIZE=0: left alone.
# The reports after it (0.4.81 to 0.4.89, seven sessions): mStableDisplaySize
# was the panel's and the status bar the same as before. OPPO's SystemUI reads
# the resource itself ("ScreenSizeHelper--> StableDisplayWidthSize =
# config_stableDeviceDisplayWidth: 1272", Galaxy A35 b06d044f), so since 0.4.90
# the UI activator overlays the resource too (oneos_switch.sh, "stable display
# size"). This write stays: DisplayManager's own value, right from the boot on.
DMS="$STAGE/data/system/display-manager-state.xml"
HPS=$(cat "$STAGE/host_panel_size" 2>/dev/null)
if [ "${ONEOS_GUEST_STABLE_SIZE:-1}" != 1 ] || [ "$FORM" = fold ] ||
        ! grep -qE '^  "image": "(oxygenos|coloros)' "$STAGE/.oneos_stage" 2>/dev/null; then
    :
elif [ "$(echo "$HPS" | wc -w)" != 2 ]; then
    echo "Stable display size: not set (the panel's size was not read)"
else
    SW=${HPS% *}; SH=${HPS#* }
    # A first start: the folder as init makes it (it sets owner, mode and label again).
    if [ ! -d "$STAGE/data/system" ]; then
        mkdir -p "$STAGE/data/system" && chown 1000:1000 "$STAGE/data/system" && chmod 775 "$STAGE/data/system"
        $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/system" 2>/dev/null
    fi
    DMT="$STAGE/display_manager_state.txt"
    rm -f "$DMT"
    if [ ! -s "$DMS" ]; then
        printf '%s\n' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" '<display-manager-state>' '</display-manager-state>' > "$DMT"
    elif [ "$(head -c 3 "$DMS")" = ABX ]; then
        abx2xml "$DMS" "$DMT" 2>/dev/null || rm -f "$DMT"
    else
        cp "$DMS" "$DMT"
    fi
    WAS=$(sed -n 's|.*<stable-display-width>\([0-9]*\)</stable-display-width>.*|\1|p' "$DMT" 2>/dev/null | head -n 1)x$(sed -n 's|.*<stable-display-height>\([0-9]*\)</stable-display-height>.*|\1|p' "$DMT" 2>/dev/null | head -n 1)
    if [ ! -s "$DMT" ] || ! grep -q '</display-manager-state>' "$DMT"; then
        echo "Stable display size: not set (display-manager-state.xml not readable)"
    elif [ "$WAS" = "${SW}x${SH}" ]; then
        echo "Stable display size: $WAS already (the panel's)"
    else
        if grep -q '<stable-display-width>[0-9]*</stable-display-width>' "$DMT" && grep -q '<stable-display-height>[0-9]*</stable-display-height>' "$DMT"; then
            sed -i -e "s|<stable-display-width>[0-9]*</stable-display-width>|<stable-display-width>$SW</stable-display-width>|" \
                -e "s|<stable-display-height>[0-9]*</stable-display-height>|<stable-display-height>$SH</stable-display-height>|" "$DMT"
        else
            # No saved size yet (a first boot), or a half-written one: one whole element.
            sed -i -e 's|<stable-device-values>.*</stable-device-values>||' -e 's|<stable-device-values */>||' \
                -e "s|</display-manager-state>|<stable-device-values><stable-display-height>$SH</stable-display-height><stable-display-width>$SW</stable-display-width></stable-device-values></display-manager-state>|" "$DMT"
        fi
        CTX=$(ls -Z "$DMS" 2>/dev/null | awk '{ print $1 }')
        case "$CTX" in u:object_r:*) ;; *) CTX=u:object_r:system_data_file:s0 ;; esac
        if grep -q "<stable-display-width>$SW</stable-display-width>" "$DMT" && grep -q "<stable-display-height>$SH</stable-display-height>" "$DMT" &&
                mv -f "$DMT" "$DMS"; then
            chown 1000:1000 "$DMS"; chmod 600 "$DMS"; $BB chcon "$CTX" "$DMS" 2>/dev/null
            echo "Stable display size: $SW x $SH, this panel's (was ${WAS}; OxygenOS sorts the camera hole by it, ColorOS lays out by it)"
        else
            echo "Stable display size: not set (display-manager-state.xml not written)"
        fi
    fi
    rm -f "$DMT"
fi

# ColorOS's touch-idle refresh rate (OTI, oplus_vrr_config.json "touch_idle")
# takes this panel's mode (240 Hz vsync, 120 fps at most) as 240 Hz: it
# rendered at 240 on touch and 60 Hz 2.5 s later, over the 120 Hz policy (run
# 29: 337 s at 240, 104 s at 60, 33 s at 120), which also heats the phone.
# OPlusRusHelper prefers data/system/oplus_vrr_config.json (relative to
# system_server's working directory, the guest's /) when its "version" is
# higher than my_product's. ONEOS_GUEST_OTI=1 keeps ColorOS's own setting.
VRRCFG="$ROOTFS/my_product/etc/oplus_vrr_config.json"
VRRDATA="$STAGE/data/system/oplus_vrr_config.json"
# data/system is only created further down; on a fresh stage (S25U dry run,
# session f075d93a) the write failed and the first session kept OTI on.
mkdir -p "$STAGE/data/system" 2>/dev/null || true
# 0.5.28: this phone's installd and IOemNetd codes for the guest's services.jar (OneOSInstalldCodes,
# OneOSOemNetdCodes in the sets of 0.5.28 on; One UI 9.5 renumbered both): the method lines of the
# stage's host_installd.table (the table the app derived on this phone, which root checked against
# its fingerprint and jar) and One UI's version. Without them the guest sends no installd call and
# no IOemNetd one (fail closed).
ICODES="$STAGE/data/system/oneos_installd_codes"
NHOST="$STAGE/data/system/oneos_oemnetd_host"
rm -f "$ICODES" "$NHOST"
if [ -f "$STAGE/host_installd.table" ]; then
    icn=$(sed -n 's/^methods \([0-9][0-9]*\)$/\1/p' "$STAGE/host_installd.table" | head -n 1)
    if [ -n "$icn" ] && sed -n "5,$((icn + 4))p" "$STAGE/host_installd.table" > "$ICODES" && [ "$(wc -l < "$ICODES")" -eq "$icn" ]; then
        chown 1000:1000 "$ICODES"; chmod 644 "$ICODES"; $BB chcon u:object_r:system_data_file:s0 "$ICODES" 2>/dev/null
        echo "installd: this phone's $icn codes for the guest (data/system/oneos_installd_codes)"
    else
        rm -f "$ICODES"; echo "!!! installd: host_installd.table not readable, the guest sends no installd call"
    fi
else
    echo "!!! installd: no host_installd.table in the stage, the guest sends no installd call"
fi
OUI=$(getprop ro.build.version.oneui)
if [ -n "$OUI" ] && printf '%s\n' "$OUI" > "$NHOST"; then
    chown 1000:1000 "$NHOST"; chmod 644 "$NHOST"; $BB chcon u:object_r:system_data_file:s0 "$NHOST" 2>/dev/null
    echo "IOemNetd: One UI $OUI for the guest (data/system/oneos_oemnetd_host)"
fi
rm -f "$VRRDATA"
if [ -n "${STAGE:-}" ]; then rm -f "$STAGE/data/oneos_oti_enabled"; fi
VRR_OTI_OFF=1
VRR_OTI_AUTO=0
if [ "${ONEOS_GUEST_OTI:-auto}" = 1 ]; then
    VRR_OTI_OFF=0
elif [ "${ONEOS_GUEST_OTI:-auto}" = auto ] &&
     [ -n "${STAGE:-}" ] &&
     [ "$(cat "$STAGE/adaptive_panel" 2>/dev/null)" = 1 ] &&
     grep -qF 'name="oplus.software.display.dynamic_fps_switch"' "$STAGE/oplus_features_config.xml" 2>/dev/null; then
    # 0.5.62 (owner, A36 ColorOS "smooth sometimes, then shit"): every adaptive discrete <=120 Hz panel, the
    # optical-FOD ones too. Without OTI the A36 switched its 60 and 120 Hz display modes about twice a second
    # while in use (SurfaceFlinger log 12-07); with it the physical mode stays 120 Hz and only the render rate
    # drops, as on the S24 FE. ONEOS_GUEST_OTI=0 keeps it off. ColorOS keepHighRefreshRate(1)
    # -> setStatus(1) natively calls setMiscExclusiveMode(120) + setTouchIdleKeepHight(true)
    # during optical FOD capture, and OTI-HW keeps physical activeMode at 120 Hz VSync.
    VRR_OTI_OFF=0
    VRR_OTI_AUTO=1
fi
if [ "$VRR_OTI_OFF" = 0 ] && [ -n "${STAGE:-}" ] && [ -d "$STAGE/data" ] && [ ! -L "$STAGE/data" ]; then
    : > "$STAGE/data/oneos_oti_enabled" 2>/dev/null || true
fi
VRR_SR_CAP=0; [ "${ONEOS_GUEST_SCREENREC_60HZ:-1}" = 1 ] && [ "$(getprop ro.soc.manufacturer)" != QTI ] && VRR_SR_CAP=1
if [ -f "$VRRCFG" ] && { [ "$VRR_OTI_OFF" = 1 ] || [ "$VRR_OTI_AUTO" = 1 ] || [ "$VRR_SR_CAP" = 1 ]; }; then
    {
        if [ "$VRR_OTI_OFF" = 1 ]; then
            sed -e 's/"touch_idle": *true/"touch_idle": false/' -e 's/"version": *[0-9]*/"version": 20991231/' "$VRRCFG"
        elif [ "$VRR_OTI_AUTO" = 1 ]; then
            # On discrete <=120 Hz non-LTPO panels (no 240 Hz VSync mode), keep OTI enabled,
            # allow Dark Mode (stock config omits darkmode_enable -> defaults false; no LTPO
            # gamma flicker on discrete 60/120 Hz panels), ignore OPPO-only nit limits
            # (TouchIdleBean.IGNORE_VALUE=-1; Samsung reports mDiscreteNits=0.0 which failed
            # hw_nit_limit=30), disable OPPO display histogram polling (absent on Samsung),
            # and clear hw_nit_lower_limit* arrays (OPlusOnlineConfigManager.parseHistData
            # populates mOtiDarkKpMap even when histogram_enable=false, which made
            # isSupportHwWithHistogram return false and required >2000 nits in Dark Mode).
            awk '
                function scan_arr_end(s, pos,    i, n, c) {
                    n = length(s)
                    for (i = pos; i <= n; i++) {
                        c = substr(s, i, 1)
                        if (in_str) {
                            if (esc) { esc = 0 }
                            else if (c == "\\") { esc = 1 }
                            else if (c == "\"") { in_str = 0 }
                        } else {
                            if (c == "\"") { in_str = 1 }
                            else if (c == "[") { arr_depth++ }
                            else if (c == "]") {
                                arr_depth--
                                if (arr_depth == 0) return i
                            }
                        }
                    }
                    return 0
                }
                function apply_line_edits(line,    pat, pre, rest, end_pos, out) {
                    sub(/"version"[ \t]*:[ \t]*[0-9]+/, "\"version\": 20991231", line)
                    sub(/"darkmode_enable"[ \t]*:[ \t]*false/, "\"darkmode_enable\": true", line)
                    sub(/"hw_nit_limit"[ \t]*:[ \t]*[-0-9]+/, "\"hw_nit_limit\": -1", line)
                    sub(/"hw_nit_limit_pwm"[ \t]*:[ \t]*[-0-9]+/, "\"hw_nit_limit_pwm\": -1", line)
                    sub(/"histogram_enable"[ \t]*:[ \t]*true/, "\"histogram_enable\": false", line)
                    if (!has_dm && !ins_dm && line ~ /"touch_idle"[ \t]*:[ \t]*true/) {
                        sub(/"touch_idle"[ \t]*:[ \t]*true/, "\"touch_idle\": true, \"darkmode_enable\": true", line)
                        ins_dm = 1
                    }
                    pat = "\"(hw_nit_lower_limit_dark|hw_nit_lower_limit_light|hw_nit_lower_limit)\"[ \t]*:[ \t]*\\["
                    out = ""
                    while (match(line, pat)) {
                        pre = substr(line, 1, RSTART + RLENGTH - 2)
                        rest = substr(line, RSTART + RLENGTH - 1)
                        arr_depth = 0; in_str = 0; esc = 0
                        end_pos = scan_arr_end(rest, 1)
                        if (end_pos > 0) {
                            out = out pre "[]"
                            line = substr(rest, end_pos + 1)
                        } else {
                            printf "%s", out pre
                            return 1
                        }
                    }
                    print out line
                    return 0
                }
                NR == FNR { if ($0 ~ /"darkmode_enable"[ \t]*:/) has_dm = 1; next }
                arr_depth > 0 {
                    end_pos = scan_arr_end($0, 1)
                    if (end_pos > 0) {
                        rem = "[]" substr($0, end_pos + 1)
                        apply_line_edits(rem)
                    }
                    next
                }
                {
                    apply_line_edits($0)
                }
            ' "$VRRCFG" "$VRRCFG"
        else
            sed -e 's/"version": *[0-9]*/"version": 20991231/' "$VRRCFG"
        fi
    } | {
        if [ "$VRR_SR_CAP" = 1 ]; then
            sed 's/"virtual:com\.oplus\.screenrecorder": *[0-9]*/"virtual:com.oplus.screenrecorder": 2/'
        else
            cat
        fi
    } > "$VRRDATA"
    if awk '
        BEGIN { top = 0; in_str = 0; esc = 0; seen = 0; done = 0; bad = 0; prev = "" }
        {
            n = length($0)
            for (i = 1; i <= n; i++) {
                c = substr($0, i, 1)
                if (in_str) {
                    if (esc) { esc = 0 }
                    else if (c == "\\") { esc = 1 }
                    else if (c == "\"") { in_str = 0; prev = "\"" }
                } else if (c !~ /[ \t\r\n]/) {
                    if (done || (!seen && c != "{" && c != "[")) { bad = 1; exit }
                    if (c == "\"") { in_str = 1 }
                    else if (c == "{" || c == "[") { seen = 1; top++; st[top] = c; prev = c }
                    else if (c == "}" || c == "]") {
                        if (prev == ",") { bad = 1; exit }
                        if (top <= 0) { bad = 1; exit }
                        if ((c == "}" && st[top] != "{") || (c == "]" && st[top] != "[")) { bad = 1; exit }
                        top--; prev = c
                        if (top == 0) done = 1
                    } else {
                        prev = c
                    }
                }
            }
        }
        END {
            if (bad || in_str || top != 0 || !seen) exit 1
            exit 0
        }
    ' "$VRRDATA" 2>/dev/null && grep -q '"version": 20991231' "$VRRDATA" && { [ "$VRR_OTI_OFF" = 0 ] || grep -q '"touch_idle": false' "$VRRDATA"; }; then
        chown 1000:1000 "$VRRDATA" 2>/dev/null || true
        chmod 644 "$VRRDATA" 2>/dev/null || true
        ${BB:-busybox} chcon u:object_r:system_data_file:s0 "$VRRDATA" 2>/dev/null || true
        if [ "$VRR_OTI_OFF" = 1 ]; then
            echo "Guest VRR config: touch idle (OTI) off"
        elif [ "$VRR_OTI_AUTO" = 1 ]; then
            echo "Guest VRR config: touch idle (OTI) on (discrete <=120 Hz panel, 120->60 Hz on idle, dark mode allowed)"
        fi
        if [ "$VRR_SR_CAP" = 1 ] && grep -q '"virtual:com\.oplus\.screenrecorder": 2' "$VRRDATA"; then
            echo "Guest VRR config: screen recorder dynamic FPS capped to 60 Hz (non-QTI GPU VirtualDisplay)"
        fi
    else
        rm -f "$VRRDATA"; echo "WARNING: guest VRR config not staged (unexpected oplus_vrr_config.json)"
    fi
fi
# Discrete 60/120 Hz panel Auto-select fix (e.g. Samsung S24 FE: 60 and 120 Hz only, no 90 Hz):
# ColorOS /my_product/etc/refresh_rate_config.xml defaults Auto-select (mode_auto, pos 0)
# to rateId=1 (90 Hz) in defaultRateId="1-1-2-3" and ~1,220 app entries, plus 49 entries
# at 144 Hz (rateId=4). On panels without 90 Hz, OplusRefreshRateCore.getDisplayModeId(90)
# returns modeId=0 so Auto-select never switches cleanly between 60 and 120 Hz.
# OplusRefreshRateConfigs loads /data/system/refresh_rate_config.xml when version > image.
# ONEOS_GUEST_REFRESH_CONFIG_REMAP=0 keeps the image table.
RRDATA="$STAGE/data/system/refresh_rate_config.xml"
rm -f "$RRDATA"
RRCFG="$ROOTFS/my_product/etc/refresh_rate_config.xml"
if [ "${ONEOS_GUEST_REFRESH_CONFIG_REMAP:-1}" = 1 ] &&
   [ -f "$RRCFG" ] && [ ! -L "$RRCFG" ] &&
   [ -f "$STAGE/display_host.txt" ] && [ ! -L "$STAGE/display_host.txt" ]; then
    RR_RATES=$(awk '
        function scan_fps(seg,    num) {
            while (match(seg, /fps=[0-9]+(\.[0-9]+)?/)) {
                num = substr(seg, RSTART + 4, RLENGTH - 4) + 0
                if (num >= 59 && num <= 61) has60 = 1
                else if (num >= 89 && num <= 91) has90 = 1
                else if (num >= 119 && num <= 121) has120 = 1
                else if (num > 121) hasgt120 = 1
                seg = substr(seg, RSTART + RLENGTH)
            }
        }
        {
            if ($0 ~ /DisplayModeRecord/) scan_fps($0)
            line = $0
            while (length(line) > 0) {
                if (!in_sm) {
                    if (!match(line, /supportedModes[ \t=]*\[/)) break
                    in_sm = 1
                    depth = 0
                    seg = ""
                    line = substr(line, RSTART + RLENGTH - 1)
                }
                i = 1
                n = length(line)
                while (i <= n) {
                    c = substr(line, i, 1)
                    seg = seg c
                    if (c == "[") depth++
                    else if (c == "]") {
                        depth--
                        if (depth == 0) {
                            scan_fps(seg)
                            in_sm = 0
                            seg = ""
                            line = substr(line, i + 1)
                            break
                        }
                    }
                    i++
                }
                if (i > n) line = ""
            }
        }
        END {
            if (in_sm && length(seg) > 0) scan_fps(seg)
            printf "%d %d %d %d\n", has60 + 0, has90 + 0, has120 + 0, hasgt120 + 0
        }
    ' "$STAGE/display_host.txt" 2>/dev/null || true)
    set -- $RR_RATES
    RR_HAS60=${1:-0}; RR_HAS90=${2:-0}; RR_HAS120=${3:-0}; RR_HASGT120=${4:-0}
    if [ "$RR_HAS60" = 1 ] && [ "$RR_HAS120" = 1 ] && [ "$RR_HAS90" = 0 ]; then
        RR_CAP144=1
        [ "$RR_HASGT120" = 1 ] && RR_CAP144=0
        awk -v cap144="$RR_CAP144" '
            function map_id(v) {
                if (v == "1") return "3"
                if (cap144 == 1 && v == "4") return "3"
                return v
            }
            function remap_quad(q,    n, p) {
                n = split(q, p, "-")
                if (n != 4) return q
                return map_id(p[1]) "-" p[2] "-" p[3] "-" map_id(p[4])
            }
            function remap_attr(line, attr, is_quad,    pat, pre, hit, rest, q1, val) {
                pat = "(^|[ \t])" attr "=\"[^\"]*\""
                if (!match(line, pat)) return line
                pre = substr(line, 1, RSTART - 1)
                hit = substr(line, RSTART, RLENGTH)
                rest = substr(line, RSTART + RLENGTH)
                q1 = index(hit, "\"")
                pre = pre substr(hit, 1, q1)
                val = substr(hit, q1 + 1, length(hit) - q1 - 1)
                if (is_quad) val = remap_quad(val)
                else val = map_id(val)
                return pre val "\"" rest
            }
            {
                line = $0
                if (line ~ /<refresh_rate_config/) {
                    sub(/version="[0-9]+"/, "version=\"20991231\"", line)
                }
                line = remap_attr(line, "defaultRateId", 1)
                line = remap_attr(line, "rateId", 1)
                line = remap_attr(line, "floatWinRateId", 0)
                print line
            }
        ' "$RRCFG" > "$RRDATA" 2>/dev/null || rm -f "$RRDATA"
        if grep -q 'version="20991231"' "$RRDATA" 2>/dev/null && grep -q 'defaultRateId=' "$RRDATA" 2>/dev/null; then
            chown 1000:1000 "$RRDATA" 2>/dev/null || true
            chmod 644 "$RRDATA" 2>/dev/null || true
            ${BB:-busybox} chcon u:object_r:system_data_file:s0 "$RRDATA" 2>/dev/null || true
            echo "Guest refresh rate config: remapped 90Hz->120Hz for Auto-select on discrete 60/120 Hz panel (cap144=$RR_CAP144)"
        else
            rm -f "$RRDATA"
            echo "WARNING: guest refresh_rate_config.xml not staged (unexpected format)"
        fi
    fi
fi

echo "=== 5.4 $(date +%T) VRR config ==="
# ColorOS's ringtones, notification and UI sounds (run 31: "system ringtones
# are not there"; run 30: Settings_RingtoneUtils "getInternalRingtoneUri
# ringtone_001.ogg null", ModernMediaScanner "Failed to visit
# /data/oplus/multimedia/ringtones: AccessDeniedException"). The Find N6 has no
# plain ringtone folder: its sounds exist only as haptic-channel sets, one per
# motor frequency, in my_product/res/audio/haptic_ringtone/output<Hz>HZ. On the
# phone OplusAtlasService (RingCopyHelper) copies the set for its motor into
# /data/oplus/multimedia, which MediaProvider scans as internal media. It only
# does that with oplus.software.audio.haptic_channel_support, a my_product
# feature the guest does not load (run 30: "ringtone haptic is support:
# false"), and it reads the motor from OPPO's misc HAL, which a Samsung phone
# does not have, so it would take lra_level_middle. Stage that set here, into
# the guest's own /data only, system 0775 like ColorOS's init.rc. AudioFlinger
# drops the haptic channel on an output without one.
# ONEOS_GUEST_RINGTONES=0 leaves /data/oplus/multimedia alone.
if [ "${ONEOS_GUEST_RINGTONES:-1}" = 1 ]; then
    MM="$STAGE/data/oplus/multimedia"
    HR="$ROOTFS/my_product/res/audio/haptic_ringtone"
    LRA=$(sed -n 's/^ro\.oplus\.haptic\.lra_level_middle=//p' "$ROOTFS/my_product/build.prop" 2>/dev/null | head -n 1)
    RSRC="$HR/output${LRA:-166}HZ"
    [ -d "$RSRC/ringtones" ] || RSRC=$(ls -d "$HR"/output*HZ 2>/dev/null | head -n 1)
    if [ -n "$RSRC" ] && [ -d "$RSRC/ringtones" ]; then
        if [ "$(cat "$STAGE/guest_ringtones.src" 2>/dev/null)" != "$RSRC" ] || [ ! -d "$MM/ringtones" ]; then
            rm -f "$STAGE/guest_ringtones.src"
            mkdir -p "$MM"
            ok=1
            for k in ringtones notifications ui; do
                rm -rf "$MM/$k"
                if [ -d "$RSRC/$k" ]; then cp -r "$RSRC/$k" "$MM/$k" || ok=0; else mkdir -p "$MM/$k"; fi
            done
            [ "$ok" = 1 ] && echo "$RSRC" > "$STAGE/guest_ringtones.src"
        fi
        for d in "$STAGE/data/oplus" "$MM" "$MM/ringtones" "$MM/notifications" "$MM/ui"; do
            mkdir -p "$d"
            $BB chown 1000:1000 "$d" 2>/dev/null || true
            $BB chmod 0775 "$d" 2>/dev/null || true
        done
        for k in ringtones notifications ui; do
            $BB chown -h -R 1000:1000 "$MM/$k" 2>/dev/null || true
            for f in "$MM/$k"/*; do [ -f "$f" ] && $BB chmod 0644 "$f"; done
        done
        $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/oplus" 2>/dev/null || true
        $BB chcon -h -R u:object_r:system_data_file:s0 "$MM" 2>/dev/null || true
        echo "Guest ringtones: $(ls "$MM/ringtones" | wc -l) ringtones, $(ls "$MM/notifications" | wc -l) notifications from ${RSRC#$ROOTFS}"
    else
        echo "WARNING: no ColorOS haptic ringtone set in my_product; guest ringtones not staged"
    fi
fi

echo "=== 5.5 $(date +%T) ringtones ==="
# vivo's theme and font folders. vivo's init.vivo.rc (image root, "on
# post-fs-data") makes /data/bbkcore (0777 root, the theme tree under it) and
# /data/vfonts (0777 system); One UI's init never reads it, so the seventh run
# had neither: i Theme's local cache, the default theme and the wallpaper
# thumbnails all failed ("/data/bbkcore/theme error!!", empty Themes and
# Wallpapers). Made in the guest's staged /data only, as the rc says, never
# through a link; quoted paths ("i Theme") kept whole. ONEOS_GUEST_THEME_DIRS=0
# leaves them alone.
if [ "${ONEOS_GUEST_THEME_DIRS:-1}" = 1 ] && [ -e "$ROOTFS/system/framework/vivo-services.jar" ] &&
   [ -f "$ROOTFS/init.vivo.rc" ] && [ ! -L "$ROOTFS/init.vivo.rc" ]; then
    made=0; listed=0
    awk '{ sub(/^[ \t]+/, "") }
     /^mkdir[ \t]+\/data\/(bbkcore|vfonts)([\/ \t"]|$)/ {
       s = $0; sub(/^mkdir[ \t]+/, "", s); p = ""; q = 0
       while (s != "") { c = substr(s, 1, 1); s = substr(s, 2)
         if (c == "\"") { q = !q; continue }
         if (!q && (c == " " || c == "\t")) break
         p = p c }
       sub(/^[ \t]+/, "", s); split(s, f, /[ \t]+/)
       m = (f[1] ~ /^[0-7]+$/) ? f[1] : "0755"; u = (f[2] == "system") ? 1000 : 0; g = (f[3] == "system") ? 1000 : 0
       sub(/\/+$/, "", p)
       if (p ~ /(^|\/)\.\.?(\/|$)/ || p ~ /\/\// || p ~ /[$|]/ || seen[p]++) next
       print m "|" u "|" g "|" p }' "$ROOTFS/init.vivo.rc" > "$STAGE/vivo_data_dirs.txt"
    while IFS='|' read -r mode u g p; do
        listed=$((listed + 1)); q="$STAGE/data"; ok=1; o=$IFS; IFS=/; set -f
        for part in ${p#/data/}; do q="$q/$part"; [ -L "$q" ] && { ok=0; break; }; done
        IFS=$o; set +f
        [ $ok = 1 ] || { echo "vivo /data folder $p: a link on the way, skipped"; continue; }
        d="$STAGE$p"; [ -d "$d" ] || { mkdir -p "$d" && made=$((made + 1)); }
        $BB chown "$u:$g" "$d" 2>/dev/null; $BB chmod "$mode" "$d" 2>/dev/null
        $BB chcon u:object_r:system_data_file:s0 "$d" 2>/dev/null || true
    done < "$STAGE/vivo_data_dirs.txt"
    echo "vivo theme and font /data folders from init.vivo.rc: $made made ($listed listed)"
    rm -f "$STAGE/vivo_data_dirs.txt"
    # The font list itself: vivo's /system/etc/fonts.xml is a link to
    # /data/vfonts/fonts.xml, which a vivo font service writes on a vivo phone and
    # nothing wrote in the guest. Android's own font code reads font_fallback.xml, but
    # Chromium (WebView) reads fonts.xml, found nothing and drew no text: the Google
    # sign-in fields white on white (F8U runs 18-19). The image's default list when
    # there is none (a theme font vivo writes later replaces it).
    if [ -L "$ROOTFS/system/etc/fonts.xml" ] && [ "$(readlink "$ROOTFS/system/etc/fonts.xml")" = /data/vfonts/fonts.xml ] &&
       [ -d "$STAGE/data/vfonts" ] && [ ! -L "$STAGE/data/vfonts" ] && [ ! -s "$STAGE/data/vfonts/fonts.xml" ]; then
        for src in fonts_default.xml fonts_org.xml; do
            [ -f "$ROOTFS/system/etc/$src" ] && [ ! -L "$ROOTFS/system/etc/$src" ] || continue
            rm -f "$STAGE/data/vfonts/fonts.xml"
            cp "$ROOTFS/system/etc/$src" "$STAGE/data/vfonts/fonts.xml" &&
                $BB chown 1000:1000 "$STAGE/data/vfonts/fonts.xml" && chmod 644 "$STAGE/data/vfonts/fonts.xml" &&
                { $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/vfonts/fonts.xml" 2>/dev/null || true; } &&
                echo "vivo font list: /data/vfonts/fonts.xml from the image's $src (fonts.xml links there)" && break
        done
    fi
fi
# ColorOS's theme and icon folders. Its init.oplus.rootdir.rc (system_ext)
# makes /data/theme, /data/oplus/uxicons, /data/oplus/uxres and
# /data/oplus/language 0777 system system "on post-fs-data"; One UI's init
# never reads it, and the apps that write there are not system and cannot make
# them under /data/oplus themselves. Applying the Custom icon style with icon
# colours that follow the wallpaper crashed Wallpapers & style (0.4.40
# b9110fc3, com.oplus.uxdesign: createNewFile ENOENT in common.u.i, which
# writes /data/oplus/uxres/uxcolor), chosen icons were not saved (UxFileUtils:
# /data/oplus/uxicons/choose/... ENOENT) and the launcher's morph icon list
# neither (0.4.55 4933a41d, RusUtils: /data/oplus/uxicons/
# morph_icons_whitelist.xml ENOENT). Made in the guest's own /data only, with
# the rc's mode and owners, never through a link the guest made.
# 0.4.85: and its font folder. ColorOS and OxygenOS keep the system font's
# file as a link in /data/format_unclear/font, which system_server makes at
# each boot; without the folder every guest boot logged "FontUtils: Could not
# update selinux policy check and correct flipfont: /data/format_unclear/font/
# OplusOSUI-Regular.ttf: symlink failed: ENOENT" (30 of 44 OxygenOS 16 and 41
# of 50 ColorOS 17 X9U reports among the latest 150 with logs). Not shown to
# be why web pages lose their text on OxygenOS 16 (S22 Ultra ab076b9a, A25
# 32a0830e: chromium remote_font_face_source.cc NOTREACHED in 4 of the 44,
# Google sign-in without text, blank pages in some apps): ColorOS 17 logs the
# same FontUtils line and shows web text. That cause is still open; diag
# webview.txt has a "fonts:" part for it (oneos_switch.sh).
# Both folders with the rc's mode and owners when an rc names them, else 0771
# system system. Not confirmed on a phone until the first 0.4.85 report: the
# FontUtils line gone.
# ONEOS_GUEST_THEME_DIRS=0 leaves them alone.
if [ "${ONEOS_GUEST_THEME_DIRS:-1}" = 1 ] && [ -e "$ROOTFS/system/framework/oplus-services.jar" ]; then
    made=0
    for f in "$ROOTFS"/system/etc/init/*.rc "$GUEST_SYSTEM_EXT"/etc/init/*.rc; do
        [ -f "$f" ] && [ ! -L "$f" ] && cat "$f"
    done | awk '$1 == "mkdir" && $2 ~ /^\/data\/(theme|format_unclear(\/font)?|oplus\/(uxicons|uxres|language))\/?$/ { sub(/\/$/, "", $2); print $2, ($3 ~ /^[0-7]+$/ ? $3 : "0771"), ($4 == "root" ? 0 : 1000), ($5 == "root" ? 0 : 1000) }' |
        sort -u -k1,1 > "$STAGE/coloros_data_dirs.txt"
    for p in /data/format_unclear /data/format_unclear/font; do
        grep -q "^$p " "$STAGE/coloros_data_dirs.txt" || echo "$p 0771 1000 1000" >> "$STAGE/coloros_data_dirs.txt"
    done
    while read -r p mode u g; do
        q="$STAGE/data"; ok=1
        for part in $(echo "${p#/data/}" | tr '/' ' '); do
            q="$q/$part"; [ -L "$q" ] && { ok=0; break; }
        done
        [ $ok = 1 ] || { echo "ColorOS /data folder $p: a link on the way, skipped"; continue; }
        d="$STAGE$p"
        if [ ! -d "$d" ]; then
            [ -d "$STAGE/data/oplus" ] || { mkdir -p "$STAGE/data/oplus" && $BB chown 1000:1000 "$STAGE/data/oplus" && $BB chmod 0775 "$STAGE/data/oplus" &&
                $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/oplus" 2>/dev/null; }
            mkdir -p "$d" && made=$((made + 1))
        fi
        $BB chown "$u:$g" "$d" 2>/dev/null; $BB chmod "$mode" "$d" 2>/dev/null
        $BB chcon u:object_r:system_data_file:s0 "$d" 2>/dev/null || true
    done < "$STAGE/coloros_data_dirs.txt"
    echo "ColorOS theme/icon /data folders from its init rc files: $made made ($(wc -l < "$STAGE/coloros_data_dirs.txt") listed)"
    rm -f "$STAGE/coloros_data_dirs.txt"
fi

echo "=== 5.6 $(date +%T) theme folders ==="
# Screen recording of the session (guest_start.sh) only when asked for.
if [ "${ONEOS_RECORD:-0}" = 1 ]; then touch "$STAGE/data/oneos_record"; else rm -f "$STAGE/data/oneos_record"; fi
echo "Screen recording: $([ -f "$STAGE/data/oneos_record" ] && echo on || echo off)"
# Hardware overlays for the guest's SurfaceFlinger (see guest_start.sh). On by
# default since run 44 for guests without oplus-services.jar: run 43's Pixel
# surfaceflinger has no Qualcomm composer client, and forcing GPU composition
# there cost about 2 missed frames a second. ColorOS, whose composer extension
# client got its frames rejected, stayed on GPU composition up to 0.4.75 though
# surfaceflinger_patched had ended the rejections. 0.4.76: on for ColorOS too.
# The owner's Fold in ColorOS 17 (11-10): every layer DEVOPTFORCECLIENT and
# 21006 GPU missed frames 40 minutes in; with the overlays switched on in that
# running session (transaction 1008 i32 0) every layer was composed by the
# panel's composer for the 5.5 minutes until the return, in use, without one
# rejected frame. guest_start.sh forces GPU composition again if the composer
# rejects frames in the first 30 s, and the switch's watcher later in the
# session. ONEOS_GUEST_HWC=0|1 overrides the default.
HWC_DEF=1
if [ "${ONEOS_GUEST_HWC:-$HWC_DEF}" = 1 ]; then touch "$STAGE/data/oneos_hwc"; else rm -f "$STAGE/data/oneos_hwc"; fi
rm -f "$STAGE/data/oneos_hwc_forced"
echo "Guest HW overlays: $([ -f "$STAGE/data/oneos_hwc" ] && echo 'on (GPU composition forced only if the composer rejects frames)' || echo 'off (GPU composition)')"

# ONEOS_GAP_FAST=0: guest_start.sh keeps its fixed 2 s sleeps after the
# composer restart and the SurfaceFlinger start (run 32 timing; see there).
if [ "${ONEOS_GAP_FAST:-1}" = 0 ]; then touch "$STAGE/data/oneos_gap_slow"; else rm -f "$STAGE/data/oneos_gap_slow"; fi


echo "=== 5.7 $(date +%T) flags ==="
# OPPO's own default runtime permission grants (patches/oplus_default_grants.py
# in oplus-services_patched.jar reads the my_product and my_stock grant lists
# while this flag exists). Its OplusRuntimePermGrantPolicyManager finds them
# only through CUST_LEVEL_LIST, which OPPO's init exports and the container
# never has. Run 34: "default xmls not found", so the network location
# provider com.oplus.location had no location or phone permission, WifiService
# refused all 27 of its scans ("UID 10163 has no location permission") and
# Weather never got a location; 108 grants of 35 OPPO apps were missing. OPPO
# grants on every boot, only to system apps, only what an app requests and
# never over a choice the user made. ONEOS_GUEST_OPLUS_GRANTS=0 leaves the
# lists out (grants already given stay in the guest's permission state).
if [ "${ONEOS_GUEST_OPLUS_GRANTS:-1}" = 1 ]; then touch "$STAGE/data/oneos_oplus_grants"; else rm -f "$STAGE/data/oneos_oplus_grants"; fi
echo "OPPO default grants: $([ -f "$STAGE/data/oneos_oplus_grants" ] && echo on || echo off)"

# The guest's /data/misc/adb always exists, keys or not. ColorOS's (Android
# 17) AdbDebuggingManager takes a missing directory as null key files and
# AdbService's constructor throws on them ("ADB data directory does not
# exist", "Failure starting AdbService"); the Lifecycle then calls
# systemReady() on the never-created service at boot phase 550 and
# system_server dies of the NullPointerException. Session f075d93a (S25U,
# fresh stage): One UI had USB debugging on but no adb_keys (no computer was
# ever allowed over USB), so the only mkdir, the copy below, never ran; the
# F8U's stage had the directory from its adb_keys. A real /data/misc/adb is
# system:shell 02750 (init.rc); 5b labels it with the rest of data/misc.
# What goes into it is unchanged: the host's adb_keys only with One UI's USB
# debugging on, and never One UI's adb_temp_keys.xml.
mkdir -p "$STAGE/data/misc/adb" || { echo "ERROR: could not create $STAGE/data/misc/adb; not starting the guest"; exit 3; }
chown 1000:2000 "$STAGE/data/misc/adb" 2>/dev/null || true
chmod 02750 "$STAGE/data/misc/adb" 2>/dev/null || true
if [ "$HOST_ADB" = 1 ] && [ -f /data/misc/adb/adb_keys ]; then
    rm -f "$STAGE/data/misc/adb/adb_keys"
    cp -f /data/misc/adb/adb_keys "$STAGE/data/misc/adb/adb_keys" 2>/dev/null && \
        chmod 640 "$STAGE/data/misc/adb/adb_keys" 2>/dev/null && \
        echo "Copied host adb_keys into the guest /data"
elif [ "$HOST_ADB" != 1 ]; then
    # The guest's own copy from an earlier session (stage only, not One UI's).
    rm -f "$STAGE/data/misc/adb/adb_keys"
fi
# WebView's shared RELRO directory, which init.rc makes (mkdir
# /data/misc/shared_relro 0771 shared_relro shared_relro) and the container,
# having no init, did not: WebView's RelroFileCreator failed on every session
# ("Failed to create temporary file /data/misc/shared_relro/...: No such file
# or directory", Nothing OS run 8). Stage only.
mkdir -p "$STAGE/data/misc/shared_relro" &&
    chown 1037:1037 "$STAGE/data/misc/shared_relro" 2>/dev/null &&
    chmod 0771 "$STAGE/data/misc/shared_relro" 2>/dev/null &&
    $BB chcon u:object_r:shared_relro_file:s0 "$STAGE/data/misc/shared_relro" 2>/dev/null || true
if [ -f "$STAGE/zygote_exec" ]; then
    rm -f "$STAGE/data/zygote_exec"
    cp -f "$STAGE/zygote_exec" "$STAGE/data/zygote_exec"
    chmod 755 "$STAGE/data/zygote_exec"
fi
# OneOS: the guest's own busybox, copied like zygote_exec. guest_start.sh uses
# it after the pivot, so nothing in the guest needs host /data/adb (bound
# read-only below).
# Named busybox in its own dir: a multi-call busybox reads its applet from
# argv[0] unless it is called busybox. Checked here with the applets
# guest_start.sh needs first.
rm -f "$STAGE/data/oneos_busybox"
mkdir -p "$STAGE/data/oneos_bin"
rm -f "$STAGE/data/oneos_bin/busybox"
if cp -f "$BB" "$STAGE/data/oneos_bin/busybox" && chmod 755 "$STAGE/data/oneos_bin/busybox" &&
    "$STAGE/data/oneos_bin/busybox" true && "$STAGE/data/oneos_bin/busybox" mount --help >/dev/null 2>&1; then
    echo "Guest busybox: $STAGE/data/oneos_bin/busybox (from $BB)"
else
    rm -f "$STAGE/data/oneos_bin/busybox"
    echo "WARNING: could not copy $BB into the guest /data; guest_start.sh keeps the host's path"
fi
mkdir -p "$STAGE/data/user/0" "$STAGE/data/user_de/0"
# App folders whose security label is another app id's (0.5.51, owner, A36 Nothing OS: Xgram brought over by Bring
# apps, then removed with its data kept and installed again under a new uid; installd found the old owner and left
# the folder as it was, it ended up owned by the new uid with the old uid's categories, and the app could not open
# its own files: "Unable to create working directory", EACCES). A folder labelled s0:cA,cB,c512,c768 (an app's own
# categories) with an owner whose categories are other ones gets its owner's, with all it holds. System apps
# (s0:c512,c768) are left alone. ONEOS_GUEST_APPDATA_RELABEL=0: off.
if [ "${ONEOS_GUEST_APPDATA_RELABEL:-1}" = 1 ]; then
    relab=0
    for d in "$STAGE"/data/user/0/* "$STAGE"/data/user_de/0/*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        set -- $($BB ls -ldnZ "$d" 2>/dev/null)
        u=$3; l=$5
        case "$u" in ''|*[!0-9]*) continue ;; esac
        [ "$u" -ge 10000 ] && [ "$u" -lt 20000 ] || continue
        case "$l" in u:object_r:*:s0:c[0-9]*,c[0-9]*,c512,c768) ;; *) continue ;; esac
        a=$((u - 10000)); want="c$((a & 255)),c$((256 + (a >> 8 & 255))),c512,c768"
        [ "${l##*:s0:}" = "$want" ] && continue
        new="${l%:s0:*}:s0:$want"
        if $BB chcon -R -h "$new" "$d" 2>/dev/null || chcon -R "$new" "$d" 2>/dev/null; then
            relab=$((relab + 1)); echo "App data relabelled: ${d#$STAGE/data/} (owner $u: ${l##*:s0:} -> $want)"
        fi
    done
    [ $relab = 0 ] || echo "App data: $relab folder(s) given their owner's security categories"
fi
mkdir -p "$STAGE/data/system/users/0" "$STAGE/data/system_de/0/spblob" "$STAGE/data/system_ce/0"
# The fingerprint framework sets its active user before vendor code can create
# this directory. Without it the sensor is registered but never opened.
mkdir -p "$STAGE/data/vendor_de/0/fpdata"
chown 1000:1000 "$STAGE/data/vendor_de/0/fpdata" 2>/dev/null || true
chmod 700 "$STAGE/data/vendor_de/0/fpdata" 2>/dev/null || true
$BB chcon u:object_r:fingerprint_vendor_data_file:s0 "$STAGE/data/vendor_de/0/fpdata" 2>/dev/null || true
# A guest lock state from before the weaver guard (patches/guest_no_weaver.py)
# holds protectors in the phone's weaver slots, which the guarded framework
# can no longer read, so the guest could not unlock its own user 0. Only the
# stage's copy: One UI's lock state is never touched. The guest sets up a
# fresh software protector on its next boot, as on a fresh stage; a lock set
# inside ColorOS is gone with it.
if ls "$STAGE/data/system_de/0/spblob"/*.weaver >/dev/null 2>&1; then
    rm -f "$STAGE/data/system_de/0/spblob"/* "$STAGE/data/system/locksettings.db" \
          "$STAGE/data/system/locksettings.db-journal" "$STAGE/data/system/locksettings.db-wal" \
          "$STAGE/data/system/locksettings.db-shm" "$STAGE/data/system"/gatekeeper.*.key 2>/dev/null
    echo "Guest lock state from before the weaver guard removed (stage only); ColorOS makes a new one"
fi
mkdir -p "$STAGE/data/misc/user/0" "$STAGE/data/misc_de/0" "$STAGE/data/misc_ce/0"
echo "=== 5.8 $(date +%T) adb, relro, busybox, locks ==="
# The guest has no vold_prepare_subdirs, so nothing creates the per-user APEX
# data dirs. WifiConfigStore only mkdir()s the last level (run 32: Could not
# create store directory /data/misc_ce/0/apexdata/com.android.wifi, Failed to
# create user store files): the user store (network suggestions, per-user
# networks) never loaded. Stage only; the chmod/chown pass below covers them.
mkdir -p "$STAGE/data/misc_ce/0/apexdata/com.android.wifi" "$STAGE/data/misc_de/0/apexdata/com.android.wifi"
# Nor apexd's /data/misc/apexdata/<module> (one per active APEX): a guest /data that
# never had them (the first CN run on a fresh /data) lost system_server at
# NetworkStatsService ("Cannot write into stats data directory:
# /data/misc/apexdata/com.android.tethering/netstats"); guest_start.sh's odrefresh
# step had made /data/misc/apexdata root's 755. Every module name, One UI's (the
# guest takes some of One UI's modules) and the image's own, in all three places,
# before the chmod/chown pass below.
for n in $(ls /apex 2>/dev/null | grep -v '@'; ls "$ROOTFS/system/apex" 2>/dev/null |
           sed -e 's/\.c\{0,1\}apex$//' -e 's/_tplus_compressed$//' -e 's/_compressed$//' -e 's/^com\.google\.android\./com.android./'); do
    case "$n" in *[!A-Za-z0-9._]*|.*|"") continue ;; esac
    mkdir -p "$STAGE/data/misc/apexdata/$n" "$STAGE/data/misc_ce/0/apexdata/$n" "$STAGE/data/misc_de/0/apexdata/$n"
done
# vivo's feature list for system_server (patches/vivo_guards.py framework reads
# /data/system/oneos_vivo_features; make-overlays.sh builds it from the vendor's
# vivo_config.ini without the hardware features): without vivo's config store HAL
# every vivo feature read as off. ONEOS_GUEST_VIVO_FEATURES=0 leaves them off.
if [ -f "$STAGE/oneos-vivo-features.txt" ] && [ "${ONEOS_GUEST_VIVO_FEATURES:-1}" = 1 ]; then
    mkdir -p "$STAGE/data/system" && cp -f "$STAGE/oneos-vivo-features.txt" "$STAGE/data/system/oneos_vivo_features" &&
        chmod 644 "$STAGE/data/system/oneos_vivo_features" &&
        echo "Guest vivo features: $(tr '&' '\n' < "$STAGE/data/system/oneos_vivo_features" | grep -c 'vivo-support$') from the vendor's vivo_config.ini"
    # vivo's SuperX (atomic) notifications: VivoSuperXNotificationManager turns its scene
    # support on only with vivo.opt.notification.superx, which the CN vendor's
    # vivo_config.ini does not list (only ...superx_state_changed_support_broadcast).
    # Without it getSceneStatus() said no to every app, so the recorder, clock and music
    # sent no island data and the dynamic island never showed (F8U runs 17-19, with
    # superx_notification_selector on). ONEOS_GUEST_VIVO_SUPERX=0 leaves it out.
    if [ -f "$STAGE/data/system/oneos_vivo_features" ] && [ "${ONEOS_GUEST_VIVO_SUPERX:-1}" = 1 ] &&
       ! tr '&' '\n' < "$STAGE/data/system/oneos_vivo_features" | grep -qxF 'vivo.opt.notification.superx$vivo-support'; then
        printf '&vivo.opt.notification.superx$vivo-support' >> "$STAGE/data/system/oneos_vivo_features" &&
            echo "Guest vivo features: vivo.opt.notification.superx added (SuperX notifications, dynamic island)"
    fi
    # vivo's camera hole (vivo.hardware.holescreen: the lens box's top left and radius,
    # vivo's own phone 590,45 r40 on its 1260 px panel): left out with the hardware
    # features, so SystemUI had isHoleScreen=false and its dynamic island never showed
    # (F8U run 17: music, timer, clock). This phone's lens from One UI (host_holes,
    # oneos_switch.sh): the cover's on a Fold, else the main panel's.
    # ONEOS_GUEST_VIVO_HOLE=0 leaves it out.
    if [ -f "$STAGE/data/system/oneos_vivo_features" ] && [ -s "$STAGE/host_holes" ] && [ "${ONEOS_GUEST_VIVO_HOLE:-1}" = 1 ] &&
       ! grep -q 'vivo\.hardware\.holescreen\$' "$STAGE/data/system/oneos_vivo_features"; then
        HL=$(grep '^cover ' "$STAGE/host_holes" | head -n 1); [ -n "$HL" ] || HL=$(grep '^main ' "$STAGE/host_holes" | head -n 1)
        LENS=$(printf '%s\n' "$HL" | awk '{ print $5 }' | cut -d'|' -f1)
        case "$LENS" in
            [0-9]*,[0-9]*:[0-9]*,[0-9]*)
                hx=${LENS%%,*}; r=${LENS#*,}; hy=${r%%:*}; r=${LENS#*:}; x2=${r%%,*}
                hr=$(( (x2 - hx) / 2 ))
                if [ "$hr" -gt 0 ] && [ "$hr" -lt 200 ]; then
                    printf '&vivo.hardware.holescreen$vivo-support&vivo.hardware.holescreen:hole_x$%s&vivo.hardware.holescreen:hole_y$%s&vivo.hardware.holescreen:hole_radius$%s&vivo.hardware.holescreen:hole_screen_stage$1' \
                        "$hx" "$hy" "$hr" >> "$STAGE/data/system/oneos_vivo_features" &&
                        echo "Guest vivo camera hole: x $hx, y $hy, radius $hr (${HL%% *} panel, from One UI)"
                fi ;;
            *) echo "Guest vivo camera hole: not set (One UI's lens '${LENS:-none}')" ;;
        esac
    fi
else
    rm -f "$STAGE/data/system/oneos_vivo_features"
fi
# init.rc's too (a fresh /data had none of them): Wi-Fi, SMS usage, text classifier.
mkdir -p "$STAGE/data/misc/wifi" "$STAGE/data/misc/sms" "$STAGE/data/misc/textclassifier"
mkdir -p "$STAGE/data/anr" "$STAGE/data/app" "$STAGE/data/rollback" "$STAGE/data/incremental"
# The guest's own shared storage. Never the phone's /data/media: in run 25 the
# guest's cleanup of a user it could not prepare deleted the photos in it.
mkdir -p "$STAGE/data/media/0" "$STAGE/data/media/obb" "$STAGE/data/vendor_de/0" "$STAGE/data/vendor_ce/0"

# OneOS: without OneLineage's LineageOS packages (Launcher3, LatinIME,
# LineageSettings; ColorOS has none of them) and with the OneOS app in place
# of the OneLineage switcher.
for pkg in com.android.providers.settings \
           com.android.providers.telephony \
           com.android.phone \
           com.android.systemui \
           com.android.settings \
           com.android.providers.media \
           com.android.providers.downloads \
           com.android.providers.contacts \
           com.android.providers.calendar \
           com.fahadali.oneos; do
    mkdir -p "$STAGE/data/user_de/0/$pkg/databases" \
             "$STAGE/data/user_de/0/$pkg/shared_prefs" \
             "$STAGE/data/user_de/0/$pkg/files/datastore/education" \
             "$STAGE/data/user/0/$pkg/databases" \
             "$STAGE/data/user/0/$pkg/shared_prefs" \
             "$STAGE/data/user/0/$pkg/files"
done

mkdir -p "$STAGE/data/resource-cache"
chmod 771 "$STAGE/data/resource-cache"
chown 1000:1000 "$STAGE/data/resource-cache"
# One UI's side of the resource-cache bridge (bridges.sh): One UI's idmap2
# writes One UI's idmaps here during the session, never over the guest's
# data/resource-cache, whose idmaps the guest's zygote has mapped. Made new
# each session: nothing a guest left in it (a link) is there for One UI's
# idmap2, which runs as root, to write through.
rm -rf "$STAGE/data/oneos_host_resource_cache" 2>/dev/null
mkdir -p "$STAGE/data/oneos_host_resource_cache"
chmod 771 "$STAGE/data/oneos_host_resource_cache"
chown 1000:1000 "$STAGE/data/oneos_host_resource_cache"
$BB chcon u:object_r:resourcecache_data_file:s0 "$STAGE/data/oneos_host_resource_cache" 2>/dev/null || true

rm -rf "$STAGE/data/data" 2>/dev/null || true
mkdir -p "$STAGE/data/data"

chmod -R 777 "$STAGE/data/misc" "$STAGE/data/misc_de" "$STAGE/data/misc_ce" "$STAGE/data/system" "$STAGE/data/system_de" "$STAGE/data/system_ce" "$STAGE/data/anr" "$STAGE/data/data" 2>/dev/null || true
chown -h -R 1000:1000 "$STAGE/data/system" "$STAGE/data/system_de" "$STAGE/data/system_ce" "$STAGE/data/misc" "$STAGE/data/misc_de" "$STAGE/data/misc_ce" 2>/dev/null || true
# /data/misc/adb is system:shell 02750 (as init.rc makes it), so the keys the guest writes when
# it pairs Wireless debugging stay readable by One UI's adbd, which runs as shell. The two -R
# lines above made it system:system 0777.
chown -R 1000:2000 "$STAGE/data/misc/adb" 2>/dev/null || true
chmod 02750 "$STAGE/data/misc/adb" 2>/dev/null || true
chmod 0640 "$STAGE/data/misc/adb/adb_keys" 2>/dev/null || true
$BB chcon -R u:object_r:adb_keys_file:s0 "$STAGE/data/misc/adb" 2>/dev/null || true
# One UI's adbd is the only adbd, and it checks Wireless debugging clients against its own
# /data/misc/adb/adb_keys. Show it the guest's: a copy of One UI's (above) plus the devices
# paired in the guest. Only with One UI's USB debugging on, like the copy. adbd lives in
# init's mount namespace; return_to_oneui.sh takes the bind off again.
if [ "$HOST_ADB" = 1 ]; then
    if [ "$(readlink /proc/self/ns/mnt)" = "$(readlink /proc/1/ns/mnt)" ]; then
        $BB mount --bind "$STAGE/data/misc/adb" /data/misc/adb
    else
        $BB nsenter -t 1 -m -- $BB mount --bind "$STAGE/data/misc/adb" /data/misc/adb
    fi && echo "Bound the guest's /data/misc/adb over One UI's for adbd"
fi
echo "=== 5.9 $(date +%T) perms ==="
# The package dirs pre-created above are root-owned until something sets an
# owner: give them system's, as before; the realign below corrects the ones the
# guest gave another uid.
for pkg in com.android.providers.settings com.android.providers.telephony com.android.phone \
           com.android.systemui com.android.settings \
           com.android.providers.media com.android.providers.downloads com.android.providers.contacts \
           com.android.providers.calendar com.fahadali.oneos; do
    chown -h -R 1000:1000 "$STAGE/data/user_de/0/$pkg" "$STAGE/data/user/0/$pkg" 2>/dev/null
    chmod -R 777 "$STAGE/data/user_de/0/$pkg" "$STAGE/data/user/0/$pkg" 2>/dev/null
    # Code an app saved there (vivo SystemUI's plugin APKs) read-only again: since Android 14
    # ART refuses to load a writable dex file, and the sweep above made the one vivo's
    # SystemUI kept from the session before writable (eighth OriginOS run: SystemUI died
    # 17 times, "Writable dex file ... MagazinePlugin.apk is not allowed").
    find "$STAGE/data/user_de/0/$pkg" "$STAGE/data/user/0/$pkg" -type f \( -name '*.apk' -o -name '*.dex' -o -name '*.jar' \) \
        -exec chmod a-w {} + 2>/dev/null
done
# OneOS: not the app data trees. Resetting every app dir to 1000:1000 on each
# switch made the host installd refuse to prepare 353 packages ("Expected path
# ... with owner NNNNN but found 1000:1000"). Only the top levels, then every
# package dir back to the uid the guest gave it.
chown system:system "$STAGE/data/user" "$STAGE/data/user_de" "$STAGE/data/user/0" "$STAGE/data/user_de/0" 2>/dev/null
chmod 0711 "$STAGE/data/user" "$STAGE/data/user_de" 2>/dev/null
chmod 0771 "$STAGE/data/user/0" "$STAGE/data/user_de/0" 2>/dev/null
realigned=0
if [ -f "$STAGE/data/system/packages.list" ]; then
    find "$STAGE/data/user/0" "$STAGE/data/user_de/0" -mindepth 1 -maxdepth 1 -type d \
        -exec stat -c '%u %n' {} + 2>/dev/null > "$STAGE/realign.now"
    awk 'NR == FNR { auid[$1] = $2; next }
         { n = $2; sub(/.*\//, "", n); if ((n in auid) && $1 != auid[n]) print auid[n], $2 }' \
        "$STAGE/data/system/packages.list" "$STAGE/realign.now" > "$STAGE/realign.fix"
    while read -r auid d; do
        chown -h -R "$auid:$auid" "$d" && chmod 0700 "$d" && realigned=$((realigned + 1))
    done < "$STAGE/realign.fix"
    rm -f "$STAGE/realign.now" "$STAGE/realign.fix"
fi
echo "App data dirs realigned to their package uids: $realigned"
# Profiles: installd recreates them with the owners it expects.
rm -rf "$STAGE/data/misc/profiles/cur/0/"* "$STAGE/data/misc/profiles/ref/"* 2>/dev/null
echo "=== 5.10 $(date +%T) realign ==="

# Create the bluetooth stack's storage before the guest ever starts. The GSI's
# GD stack asserts out of storage_module.cc if it cannot persist bt_config.conf,
# and the staged tree never had this directory, so com.android.bluetooth
# crash-looped every 4 s from early boot. uid 1002 = bluetooth.
mkdir -p "$STAGE/data/misc/bluedroid" "$STAGE/data/misc/bluetooth" 2>/dev/null
chown 1002:1002 "$STAGE/data/misc/bluedroid" "$STAGE/data/misc/bluetooth" 2>/dev/null || true
chmod 0770 "$STAGE/data/misc/bluedroid" "$STAGE/data/misc/bluetooth" 2>/dev/null || true
# 0.5.63 (A34 MediaTek Pixel 18 a4c78f34, 0.5.62): its logs folder too. A dumpsys bluetooth_manager (the session's
# own diagnostics at 20/40/90 s) makes the GD stack write its snooz log, and without the folder it aborts:
# "snoop_logger.cc:1242 DumpSnoozLogToFile: Unable to open snoop log at /data/misc/bluetooth/logs/btsnooz_hci.log,
# error: No such file or directory" (bt_main_thread SIGABRT 55 s in, "Bluetooth keeps stopping" on screen, every
# connected device dropped). Guest init would make it (bluetooth 0770, bluetooth_logs_data_file); the stage never did.
mkdir -p "$STAGE/data/misc/bluetooth/logs" 2>/dev/null
chown 1002:1002 "$STAGE/data/misc/bluetooth/logs" 2>/dev/null || true
chmod 0770 "$STAGE/data/misc/bluetooth/logs" 2>/dev/null || true
$BB chcon u:object_r:bluetooth_logs_data_file:s0 "$STAGE/data/misc/bluetooth/logs" 2>/dev/null || true

# Apps uninstalled in the guest (0.4.50; owner and testers: "apps I uninstalled come back in the
# next session", ColorOS Mod on the owner's Fold). The storage guard drops installd's rmPackageDir
# (patches/guest_storage_guards.py: One UI's installd would act on One UI's own /data/app), so an
# uninstall removed the package's record but left its code folder in the guest's data/app, and the
# next boot's scan installed it again: ColorOS installs whatever code folder it finds there
# (PackageManagerServiceExtImpl.allowUnknownWhenScanRequireKnownInAssertPackageIsValid is always
# true, logged as "assertPackageIsValid ignoring<package>"; stock Android only leaves the folder).
# Here, with the guest down, the code folders nothing uses go. Only the stage's own data/app; no
# list, nothing done.
# 0.4.83 (owner, 11-10: "whatever you uninstall in there like 3rd party app or debloat some system
# app, after updating or booting that OS next time those apps come back"; reports of 0.4.72 to
# 0.4.74: 25 apps installed again on 9 later boots). The 0.4.50 pass took the package from the
# folder's name up to its last "-", and the random part after the name has a "-" of its own in
# about one folder of three: those were skipped. It also never looked at
# - a preinstalled app's copy (data/app/<Name>, no package in the name: ColorOS copies its
#   /my_stock/del-app apps there), which brought a debloated app back the same way;
# - the folder an update or a reinstall left behind (the package is installed from another one);
# - install staging folders (vmdl*.tmp; the system drops an install session after three days).
# The first two of these only with the guest's package records at hand as whole text (ColorOS
# writes packages.xml so; Android's binary form, or a write that was cut off: uninstalled apps'
# folders and staging folders only), and never a folder a record names.
PL="$STAGE/data/system/packages.list"
PX="$STAGE/data/system/packages.xml"
if [ -s "$PL" ] && [ ! -L "$PL" ] && [ -d "$STAGE/data/app" ] && [ ! -L "$STAGE/data/app" ]; then
    # Each package record's code path. Not while a packages-backup.xml says the last write did
    # not finish, and only when every listed package has its record (the two files of one moment).
    CPS="$STAGE/guest_code_paths.txt"; rm -f "$CPS"; recs=0
    if [ -s "$PX" ] && [ ! -L "$PX" ] && [ ! -e "$STAGE/data/system/packages-backup.xml" ]; then
        pkg_tmp=""
        if [ "$(head -c 3 "$PX")" = ABX ]; then
            pkg_tmp=$($BB mktemp -d "$STAGE/.packages.XXXXXX") || pkg_tmp=""
            if [ -n "$pkg_tmp" ] && abx2xml "$PX" "$pkg_tmp/packages.xml" 2>/dev/null; then
                PX="$pkg_tmp/packages.xml"
            fi
        fi
        if [ "$(head -c 5 "$PX" 2>/dev/null)" = "<?xml" ] && tail -c 64 "$PX" 2>/dev/null | grep -q "</packages>"; then
            awk '/^[ \t]*<package / { n = ""; c = ""
                     if (match($0, / name="[^"]*"/)) n = substr($0, RSTART + 7, RLENGTH - 8)
                     if (match($0, / codePath="[^"]*"/)) c = substr($0, RSTART + 11, RLENGTH - 12)
                     if (n == "" || c == "") bad++; else print n " " c }
                 END { exit bad > 0 }' "$PX" > "$CPS" 2>/dev/null && recs=$(wc -l < "$CPS")
            [ "$recs" -ge "$(wc -l < "$PL")" ] || recs=0
            # Require every listed package, not just a matching count.
            awk 'NR==FNR { seen[$1]=1; next } !($1 in seen) { exit 1 }' "$CPS" "$PL" || recs=0
        fi
        if [ -n "$pkg_tmp" ]; then
            rm -f "$pkg_tmp/packages.xml"
            rmdir "$pkg_tmp"
        fi
        PX="$STAGE/data/system/packages.xml"
    fi
    in_use() { [ "$recs" -gt 0 ] && awk -v c="$1" '$2 == c { f = 1 } END { exit !f }' "$CPS"; }
    gone=""; old=0; pre=0; stg=0
    for d in "$STAGE"/data/app/~~*/* "$STAGE"/data/app/*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        n=${d##*/}; p=${d%/*}; g=${d#"$STAGE"}
        case "$n" in
            ~~*)
                # A parent folder: its code folder is looked at on its own; an empty one goes.
                [ "$p" = "$STAGE/data/app" ] && { rmdir "${d:?}" 2>/dev/null; continue; } ;;
            vmdl*.tmp)
                [ "$p" = "$STAGE/data/app" ] && [ -n "$(find "$d" -maxdepth 0 -mtime +3 2>/dev/null)" ] &&
                    rm -rf "${d:?}" && stg=$((stg + 1))
                continue ;;
        esac
        ls "$d"/*.apk >/dev/null 2>&1 || continue
        in_use "$g" && continue
        # <package>-<random>: a package name has a dot and no "-".
        pkg=""
        case "$n" in *-*) pkg=${n%%-*} ;; esac
        case "$pkg" in *[!A-Za-z0-9_.]*) pkg="" ;; *.*) ;; *) pkg="" ;; esac
        if [ -n "$pkg" ] && ! awk -v k="$pkg" '$1 == k { f = 1 } END { exit !f }' "$PL"; then
            rm -rf "${d:?}" && gone="$gone $pkg"
        elif [ "$recs" -gt 0 ] && [ -n "$pkg" ]; then
            # Installed, from another folder (or from the image): an older version's folder.
            cur=$(awk -v k="$pkg" '$1 == k { print $2; exit }' "$CPS")
            case "$cur" in
                "") continue ;;
                /data/app/*) [ -d "$STAGE$cur" ] && [ ! -L "$STAGE$cur" ] || continue ;;
            esac
            rm -rf "${d:?}" && old=$((old + 1))
        elif [ "$recs" -gt 0 ]; then
            # Preserve unregistered preload folders for recovery outside the scan path.
            [ "$p" = "$STAGE/data/app" ] || continue
            saved="$STAGE/app-quarantine"
            [ ! -L "$saved" ] && mkdir -p -m 700 "$saved" || continue
            [ ! -e "$saved/$n" ] && [ ! -L "$saved/$n" ] || continue
            mv "$d" "$saved/$n" && pre=$((pre + 1))
        else
            continue
        fi
        [ "$p" != "$STAGE/data/app" ] && rmdir "${p:?}" 2>/dev/null
    done
    rm -f "$CPS"
    [ -z "$gone" ] || echo "Uninstalled apps' code folders removed:$gone"
    [ "$old" = 0 ] || echo "Code folders of older versions of installed apps removed: $old"
    [ "$pre" = 0 ] || echo "Unused preload folders moved to app-quarantine: $pre"
    [ "$stg" = 0 ] || echo "Install staging folders older than three days removed: $stg"
fi

echo "=== 5.11 $(date +%T) bluetooth, apps, preapps ==="
# ColorOS's removable preinstalled apps (/my_stock/del-app) load their native
# libraries from /data/preapps-lib/<app>/lib/arm64, which the guest's
# PackageManager fills. The guest's init.rc makes the top directory 0771 system
# system; the container has no init, so PackageManager created it 0700 and no
# app could look inside. Run 32: Weather crashed on open (all.log:872820,
# UnsatisfiedLinkError: "libprivate-constants-v3.so" not found) although the
# file is in the stage's preapps-lib/OppoWeather2/lib/arm64, and the theme
# store could not load KeKeThemeSpace's libmmkv.so (all.log:1222929). Only
# the mode of the guest's own directory changes; made here if missing so
# PackageManager never creates it with 0700 again.
mkdir -p "$STAGE/data/preapps-lib" 2>/dev/null
chown 1000:1000 "$STAGE/data/preapps-lib" 2>/dev/null || true
chmod 0771 "$STAGE/data/preapps-lib" 2>/dev/null || true

# 0.5.31: HyperOS's status bar in light apps. With the Dynamic Island on (persist.sys.feature.island=1) and a
# phone at or above Xiaomi's layered-bars level, WindowManager sends an app's bar colours to a per-app status
# bar (BarFollowAnimationImpl.getDisplayIdWithStatusIdBit: display id | 1 << 24), and the screen's own bar kept
# the launcher's light icons: white on white in Settings (owner's A36, HyperOS 4 Global, 11-20: Settings'
# LIGHT_STATUS_BARS logged for display 16777216 only). debug.layered.strategy.phone is Xiaomi's own threshold
# (BarFollowAnimationUtils.MULTIS_STATUSBAR_ENABLED: the phone's computility level must reach it; the A36 is
# 4); 99 keeps every phone below it, so the bar colours go to the screen's bar as on any Android. The island
# stays. The guest reads One UI's property area; return_to_oneui.sh clears it. ONEOS_HYPER_APP_BARS=1 keeps
# Xiaomi's per-app bars.
if [ -e "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ] && [ "${ONEOS_HYPER_APP_BARS:-0}" != 1 ]; then
    setprop debug.layered.strategy.phone 99 && echo "HyperOS status bar: app colours to the screen's bar (debug.layered.strategy.phone=99)"
fi

echo "=== 5.12 $(date +%T) HyperOS folders ==="
# HyperOS's own /data folders. Its init rc files (system, system_ext, product)
# make /data/system/theme, theme_magic and fonts (owner system_theme, 6101 in
# the image's passwd), mcd, whetstone, miuilog and more at boot; One UI's init
# never reads them, and nothing else creates them in the guest's /data. Theme
# Store could not create them itself (seventh HyperOS run: "mkdirs failed",
# chmod ENOENT), and icons, fonts, lock styles and wallpapers could not be
# applied. Missing ones under /data/system and /data/miuilog are made in the
# guest's own /data with the rc's mode and owners; names the guest's
# passwd/group files lack fall back to system.
# GUEST_SYSTEM_EXT and GUEST_PRODUCT, never system/system_ext or system/product:
# HyperOS has both at its root and system/ links to them with absolute links,
# which here on the host are One UI's folders (r7 checked those, found no
# miui-services.jar and made nothing: eighth HyperOS run, "mkdirs failed" again).
if [ -e "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ]; then
    aid() { # <name> <passwd or group file>: the id
        case "$1" in
            root) echo 0 ;; system) echo 1000 ;; radio) echo 1001 ;; bluetooth) echo 1002 ;;
            graphics) echo 1003 ;; input) echo 1004 ;; audio) echo 1005 ;; camera) echo 1006 ;;
            log) echo 1007 ;; wifi) echo 1010 ;; media) echo 1013 ;; media_rw) echo 1023 ;;
            audioserver) echo 1041 ;; cameraserver) echo 1047 ;; shell) echo 2000 ;; cache) echo 2001 ;;
            *) i=$(awk -F: -v n="$1" '$1 == n {print $3; exit}' "$2" 2>/dev/null)
               case "$i" in ''|*[!0-9]*) echo 1000 ;; *) echo "$i" ;; esac ;;
        esac
    }
    made=0
    for f in "$ROOTFS"/system/etc/init/*.rc "$GUEST_SYSTEM_EXT"/etc/init/*.rc "$GUEST_PRODUCT"/etc/init/*.rc; do
        [ -f "$f" ] && [ ! -L "$f" ] && cat "$f"
    done | awk '$1 == "mkdir" && $2 ~ /^\/data\/(system|miuilog)(\/|$)/ && $2 !~ /[$.][.]|[$]/ { sub(/\/$/, "", $2); print $2, ($3 ~ /^[0-7]+$/ ? $3 : "0771"), ($4 == "" ? "root" : $4), ($5 == "" ? ($4 == "" ? "root" : $4) : $5) }' |
        sort -u -k1,1 > "$STAGE/miui_data_dirs.txt"
    while read -r p mode u g; do
        d="$STAGE$p"
        [ -e "$d" ] || [ -L "$d" ] && continue
        # Root runs this on the host: never through a link the guest made.
        q="$STAGE/data"; ok=1
        for part in $(echo "${p#/data/}" | tr '/' ' '); do
            q="$q/$part"; [ -L "$q" ] && { ok=0; break; }
        done
        [ $ok = 1 ] || { echo "HyperOS /data folder $p: a link on the way, skipped"; continue; }
        mkdir -p "$d" && chmod "$mode" "$d" && chown "$(aid "$u" "$ROOTFS/system/etc/passwd"):$(aid "$g" "$ROOTFS/system/etc/group")" "$d" &&
            made=$((made + 1))
    done < "$STAGE/miui_data_dirs.txt"
    echo "HyperOS /data folders from its init rc files: $made made ($(wc -l < "$STAGE/miui_data_dirs.txt") listed)"
    rm -f "$STAGE/miui_data_dirs.txt"
fi

# Device states for the guest. Its DeviceStateProviderImpl reads /odm (the
# container has none), then /data/system/devicestate, then the host's
# /vendor/etc/devicestate (run 30: 0 CLOSE and 3 OPEN on the lid switch).
# ONEOS_GUEST_DEVICE_STATES=oneos keeps those ids and lid conditions and adds
# the properties the guest framework uses with device_state_property_migration
# (on, read-only, in the guest's aconfig_flags.pb): WindowManager counts
# OUTER_PRIMARY as folded and INNER_PRIMARY as open, TRIGGER_WAKE on 3 wakes the
# screen on unfold. State 0 has no TRIGGER_SLEEP, so folding moves ColorOS to
# the cover instead of sleeping (ColorOS itself only sleeps on fold with
# continue_using_apps_when_folded=2). vendor (default for now) = run 30.
DSDIR="$STAGE/data/system/devicestate"
DS_DEFAULT=vendor
FOLD8_HINGE=0
FOLD8_HINGE_MIN=15
FOLD8_HINGE_MAX=165
# 0.4.38: the Z Fold8 runs the Find N6 global image with n6-f8u too (n6-f8's UI
# patches were the CN build's); its hinge stays.
# The Z Fold8 Ultra (n6-f8u) has the same lid states (0 CLOSE, 3 OPEN) and the
# same sensor ("Folding Angle  Non-wakeup", 65686, read on SM-F976B 2026-10-26).
if grep -q '^  "image": "coloros17-findn6",$' "$STAGE/.oneos_stage" &&
        { { [ "${ONEOS_PROFILE:-}" = f8 ] && grep -q -e '^  "set": "n6-f8",$' -e '^  "set": "n6-f8u",$' -e '^  "set": "n6-global-f8",$' "$STAGE/.oneos_stage"; } ||
          { [ "${ONEOS_PROFILE:-}" = f8u ] && grep -q '^  "set": "n6-f8u",$' "$STAGE/.oneos_stage"; }; }; then
    DS_DEFAULT=fold8-hinge
    FOLD8_HINGE=1
elif case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac && [ "$FORM" = fold ] &&
        grep -q -e '^  "set": "oneui95",$' -e '^  "set": "oneui95-f8",$' "$STAGE/.oneos_stage" &&
        grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' "$ROOTFS/system/build.prop" 2>/dev/null; then
    # The 9.5 donor uses Android's DeviceStateProviderImpl. Read the Fold8's
    # continuous sensor directly and keep the lid switch authoritative for
    # closed. Use the Flex Restore module's entry range for tabletop.
    DS_DEFAULT=fold8-hinge
    FOLD8_HINGE=1
    FOLD8_HINGE_MIN=50
    FOLD8_HINGE_MAX=135
fi
# vivo OriginOS on a Fold (ro.vivo.device.type=foldable, guest_props.sh): vivo's
# framework, SystemUI and launcher count 1 as OPEN and 0 as CLOSE (Samsung's 3
# reads as folded in vivo's launcher), so its own file has those ids on the lid
# switch. No TRIGGER_SLEEP: folding moves to the cover (patches/vivo_guards.py
# drops vivo's sleep on leaving OPEN). ONEOS_GUEST_DEVICE_STATES=vendor keeps 0/3.
if [ -f "$ROOTFS/system/framework/vivo-services.jar" ] && [ "$FORM" = fold ] && [ "${ONEOS_GUEST_VIVO_FOLD:-1}" = 1 ]; then
    DS_DEFAULT=vivo
fi
if [ "$FOLD8_HINGE" = 1 ] && [ "${ONEOS_GUEST_DEVICE_STATES:-$DS_DEFAULT}" = fold8-hinge ]; then
    mkdir -p "$DSDIR"
    cat > "$DSDIR/device_state_configuration.xml" <<F8DSX
<?xml version="1.0" encoding="utf-8"?>
<!-- Fold8 hinge. Lid switch owns closed/open panels. -->
<device-state-config>
    <device-state>
        <identifier>0</identifier><name>CLOSE</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_CLOSED</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_OUTER_PRIMARY</property>
        </properties>
        <conditions><lid-switch><open>false</open></lid-switch></conditions>
    </device-state>
    <device-state>
        <identifier>1</identifier><name>TENT</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_CLOSED</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_OUTER_PRIMARY</property>
        </properties>
        <conditions><lid-switch><open>false</open></lid-switch></conditions>
    </device-state>
    <device-state>
        <identifier>2</identifier><name>HALF_OPENED</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_HALF_OPEN</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY</property>
        </properties>
        <conditions>
            <lid-switch><open>true</open></lid-switch>
            <sensor>
                <type>com.samsung.sensor.folding_angle</type>
                <name>Folding Angle  Non-wakeup</name>
                <value><min-inclusive>$FOLD8_HINGE_MIN</min-inclusive><max-inclusive>$FOLD8_HINGE_MAX</max-inclusive></value>
            </sensor>
        </conditions>
    </device-state>
    <device-state>
        <identifier>3</identifier><name>OPEN</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_OPEN</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY</property>
        </properties>
        <conditions><lid-switch><open>true</open></lid-switch></conditions>
    </device-state>
</device-state-config>
F8DSX
    chown 1000:1000 "$DSDIR" "$DSDIR/device_state_configuration.xml"
    chmod 644 "$DSDIR/device_state_configuration.xml"
    echo "Guest device states: fold hinge (0 closed, 2 half-open $FOLD8_HINGE_MIN..$FOLD8_HINGE_MAX degrees, 3 open)"
elif [ "${ONEOS_GUEST_DEVICE_STATES:-$DS_DEFAULT}" = oneos ]; then
    mkdir -p "$DSDIR"
    cat > "$DSDIR/device_state_configuration.xml" <<'DSX'
<?xml version="1.0" encoding="utf-8"?>
<!-- OneOS (guest_prepare.sh): Samsung's lid-switch states with OPPO/AOSP fold properties. -->
<device-state-config>
    <device-state>
        <identifier>0</identifier>
        <name>CLOSE</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_CLOSED</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_OUTER_PRIMARY</property>
        </properties>
        <conditions>
            <lid-switch>
                <open>false</open>
            </lid-switch>
        </conditions>
    </device-state>
    <device-state>
        <identifier>3</identifier>
        <name>OPEN</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_OPEN</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY</property>
            <property>com.android.server.policy.PROPERTY_POWER_CONFIGURATION_TRIGGER_WAKE</property>
        </properties>
        <conditions>
            <lid-switch>
                <open>true</open>
            </lid-switch>
        </conditions>
    </device-state>
</device-state-config>
DSX
    chown 1000:1000 "$DSDIR" "$DSDIR/device_state_configuration.xml"
    chmod 644 "$DSDIR/device_state_configuration.xml"
    echo "Guest device states: OneOS file (0 CLOSE = lid closed, 3 OPEN = lid open)"
elif [ "${ONEOS_GUEST_DEVICE_STATES:-$DS_DEFAULT}" = vivo ]; then
    mkdir -p "$DSDIR"
    cat > "$DSDIR/device_state_configuration.xml" <<'VDSX'
<?xml version="1.0" encoding="utf-8"?>
<!-- OneOS (guest_prepare.sh): Samsung's lid switch with vivo's ids (0 CLOSE, 1 OPEN). -->
<device-state-config>
    <device-state>
        <identifier>0</identifier>
        <name>CLOSE</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_CLOSED</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_OUTER_PRIMARY</property>
        </properties>
        <conditions>
            <lid-switch>
                <open>false</open>
            </lid-switch>
        </conditions>
    </device-state>
    <device-state>
        <identifier>1</identifier>
        <name>OPEN</name>
        <properties>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_HARDWARE_CONFIGURATION_FOLD_IN_OPEN</property>
            <property>com.android.server.policy.PROPERTY_FOLDABLE_DISPLAY_CONFIGURATION_INNER_PRIMARY</property>
        </properties>
        <conditions>
            <lid-switch>
                <open>true</open>
            </lid-switch>
        </conditions>
    </device-state>
</device-state-config>
VDSX
    chown 1000:1000 "$DSDIR" "$DSDIR/device_state_configuration.xml"
    chmod 644 "$DSDIR/device_state_configuration.xml"
    echo "Guest device states: vivo (0 CLOSE = lid closed, 1 OPEN = lid open)"
else
    # The staged /data persists between sessions: never leave an old file behind.
    rm -f "$DSDIR/device_state_configuration.xml"
fi

echo "=== 5.13 $(date +%T) device states ==="
# HyperOS's device states. Its DeviceStateProviderImpl (Xiaomi's change) reads
# product/etc/devicestate/device_state_configuration.xml, whose states all wait
# on Xiaomi's hinge sensor (xiaomi.sensor.fold_status). This phone has none:
# "No declared device states match any of the required conditions", no state
# was ever committed, DisplayManager stayed on the inner panel's default layout
# and the cover screen never came on (seventh HyperOS run). A copy with
# Xiaomi's ids, names and properties is bound over it in the guest's view:
# 0 (CLOSED) on the lid switch closed and 3 (OPENED) on it open, like
# Samsung's own 0 and 3; the other states that waited on the sensor (TENT,
# HALF_OPENED) can only be requested (PROPERTY_EMULATED_ONLY). guest_start.sh
# writes the matching display layout.
# The guest's own product (r7 looked under system/product, One UI's /product
# from here, and bound nothing: no device state was ever committed in the
# eighth run either, "Failed to find Sensor with type: xiaomi.sensor.fold_status").
HDSC="$GUEST_PRODUCT/etc/devicestate/device_state_configuration.xml"
if [ -e "$GUEST_SYSTEM_EXT/framework/miui-services.jar" ] && [ -f "$HDSC" ] && [ ! -L "$HDSC" ] &&
   grep -q 'xiaomi.sensor.fold_status' "$HDSC" && [ "${ONEOS_GUEST_FORM:-fold}" = fold ]; then
    awk '
        function flush(   i, out) {
            if (n == 0) return
            for (i = 1; i <= n; i++) {
                if (skip[i]) continue
                out = buf[i]
                if (emul && buf[i] ~ /<\/properties>/)
                    print "            <property>com.android.server.policy.PROPERTY_EMULATED_ONLY</property>"
                print out
                if (lid != "" && buf[i] ~ /<\/properties>/) {
                    print "        <conditions>"
                    print "            <lid-switch>"
                    print "                <open>" lid "</open>"
                    print "            </lid-switch>"
                    print "        </conditions>"
                }
            }
            n = 0
        }
        /<device-state>/ { flush(); inst = 1; id = ""; cond = 0; n = 0; emul = 0; lid = "" }
        !inst { print; next }
        {
            buf[++n] = $0; skip[n] = 0
            if ($0 ~ /<identifier>/) { id = $0; gsub(/[^0-9]/, "", id) }
            if ($0 ~ /<conditions>/) cond = 1
            if (cond) skip[n] = 1
            if ($0 ~ /<\/conditions>/) {
                cond = 0
                if (id == "0") lid = "false"; else if (id == "3") lid = "true"; else emul = 1
            }
            if ($0 ~ /<\/device-state>/) { flush(); inst = 0 }
        }
        END { flush() }' "$HDSC" > "$STAGE/hyperos_device_state.xml"
    if grep -q '<lid-switch>' "$STAGE/hyperos_device_state.xml" && ! grep -q 'xiaomi.sensor' "$STAGE/hyperos_device_state.xml"; then
        chmod 644 "$STAGE/hyperos_device_state.xml"
        $BB mount --bind "$STAGE/hyperos_device_state.xml" "$HDSC" &&
            echo "Guest device states: HyperOS's file on the lid switch (0 CLOSED closed, 3 OPENED open; $(grep -c 'PROPERTY_EMULATED_ONLY' "$STAGE/hyperos_device_state.xml") request-only)"
    else
        echo "!!! HyperOS device states: the copy did not come out as expected, the image's file is left (no cover screen)"
    fi
fi

# SELinux labels matter just as much as modes here. Every directory below lives
# under /data/local/tmp, so it is created as u:object_r:shell_data_file:s0. The
# guest's system_server runs in u:r:system_server:s0 (Samsung policy) and is
# denied both read and write on shell_data_file: chmod 777 does not help, because
# the denial is MAC, not DAC. That broke UserManagerService (users/0.xml EACCES),
# EntropyMixer/BatteryStats/PackageWatchdog ("Failed to create directory for
# *.new") and finally the settings provider:
#   SQLiteCantOpenDatabaseException: /data/user_de/0/com.android.providers.settings/databases/settings.db
# Relabel the staged tree the way a real /data is labeled. The host bind mounts
# that live inside this tree (/data/apex, /data/adb) are deliberately excluded
# so host data never gets relabeled.
# OneOS: every recursive relabel below is -h (no-dereference). busybox chcon
# follows a symlink to its target unless -h is given, so an absolute symlink a
# guest app left in its own data dir (e.g. ~/storage -> /storage/emulated/0, or
# a Termux alternatives link into /data/data/com.termux) would otherwise get its
# HOST target relabelled, and One UI's copy would lose access on return. The
# chown of /data/media is -h for the same reason.
echo "=== 5b. $(date +%T) Relabeling staged /data for guest SELinux ==="
$BB chcon u:object_r:system_data_file:s0 "$STAGE/data" 2>/dev/null || true
for d in data/system data/system_de data/system_ce \
         data/misc data/misc_de data/misc_ce data/anr data/dalvik-cache \
         data/local data/resource-cache data/app data/rollback data/incremental; do
    [ -e "$STAGE/$d" ] && $BB chcon -h -R u:object_r:system_data_file:s0 "$STAGE/$d" 2>/dev/null || true
done
# data/user and data/user_de are handled by app_data_labels below: resetting them
# recursively here would wipe the guest labels that pass is about to keep. Only
# the user dirs other than 0 need the blanket system_data_file label.
for d in data/user data/user_de; do
    [ -e "$STAGE/$d" ] || continue
    $BB chcon u:object_r:system_data_file:s0 "$STAGE/$d" 2>/dev/null || true
    for u in "$STAGE/$d"/*; do
        [ -e "$u" ] || continue
        case "${u##*/}" in
            0) ;;
            *) $BB chcon -h -R u:object_r:system_data_file:s0 "$u" 2>/dev/null || true ;;
        esac
    done
done
# OneOS (0.4.44): an app folder keeps the label the guest gave it. Until 0.4.43 every app
# folder went back to a bare "app_data_file:s0" here on each switch, and the guest's installd
# gave the categories back at boot only to the apps it prepared: the Theme Store on the Find N6
# global ColorOS kept the bare label, was refused its own databases (SQLITE_CANTOPEN, EACCES)
# and closed on Agree. A folder with a label the guest set (an *_data_file type, other than
# shell_data_file, system_data_file or a bare app/privapp_data_file) keeps it, files included,
# so files written here (the launcher grid, folders made above) get the app's label too. A
# bare or staged folder of an installed app gets the level seapp_contexts gives it: its own
# categories and the user's for an app targeting SDK 28+, the user's (c512,c768) for a
# privileged, platform or older app. Anything else is labelled as before.
# 0.4.86: the rule first took effect here. Until then data/user and data/user_de were
# reset to system_data_file as a whole just above, so no folder ever had a label to keep
# (0 kept in every one of 224 log lines of 39 reports). An installed app's folder with
# app_data_file and another uid's categories (its uid changed since) gets its own again.
app_data_labels() {
    ls -dZ "$1"/* 2>/dev/null | awk -v pl="$STAGE/data/system/packages.list" '
        BEGIN {
            while ((getline line < pl) > 0) {
                n = split(line, f, " ")
                if (n < 5 || f[2] !~ /^[0-9]+$/ || f[2] + 0 < 10000 || f[2] + 0 >= 20000) continue
                if (f[5] !~ /^(default|platform)(:privapp)?:targetSdkVersion=[0-9]+/) continue
                sdk = f[5]; sub(/.*targetSdkVersion=/, "", sdk); sub(/[^0-9].*/, "", sdk)
                a = f[2] - 10000
                if (f[5] ~ /^default:targetSdkVersion=/ && sdk + 0 >= 28)
                    lvl[f[1]] = "s0:c" (a % 256) ",c" (256 + int(a / 256) % 256) ",c512,c768"
                else
                    lvl[f[1]] = "s0:c512,c768"
            }
        }
        NF >= 2 {
            l = $1; p = $0; sub(/^[^ ]+ +/, "", p); pkg = p; sub(/.*\//, "", pkg)
            t = l; sub(/^u:object_r:/, "", t); sub(/:.*/, "", t)
            if (l ~ /^u:object_r:[a-z0-9_]+_data_file:s0(:c[0-9]+(,c[0-9]+)*)?$/ && t != "shell_data_file" &&
                t != "system_data_file" && l !~ /^u:object_r:(priv)?app_data_file:s0$/ &&
                !(t == "app_data_file" && (pkg in lvl) && l != "u:object_r:app_data_file:" lvl[pkg])) { w = l; kept++ }
            else if (pkg in lvl) { w = "u:object_r:app_data_file:" lvl[pkg]; given++ }
            else w = "u:object_r:app_data_file:s0"
            if (p ~ /^[A-Za-z0-9_.\/-]+$/) group[w] = group[w] " " p
            else print "1 " w " " p
        }
        END {
            for (w in group) print "n " w group[w]
            print "# " kept + 0 " " given + 0
        }'
}
p=$($BB nproc 2>/dev/null || nproc 2>/dev/null || echo 2)
case "$p" in ''|*[!0-9]*) p=2 ;; esac
[ "$p" -gt 8 ] && p=8
[ "$p" -lt 2 ] && p=2
for d in "$STAGE/data/user/0" "$STAGE/data/user_de/0"; do
    if [ -d "$d" ]; then
        $BB chcon u:object_r:system_data_file:s0 "$d" 2>/dev/null || true
        if ls -dZ "$d" >/dev/null 2>&1; then
            app_data_labels "$d" | {
                jobs=0
                kept=
                given=
                while read -r kind w rest; do
                    case "$kind" in
                        1) $BB chcon -h -R "$w" "$rest" 2>/dev/null &
                           jobs=$((jobs + 1)) ;;
                        n) $BB chcon -h -R "$w" $rest 2>/dev/null &
                           jobs=$((jobs + 1)) ;;
                        '#') kept=$w; given=$rest ;;
                    esac
                    if [ "$jobs" -ge "$p" ]; then
                        wait
                        jobs=0
                    fi
                done
                wait
                [ -z "$kept" ] || echo "App data labels in ${d#$STAGE/data/}: $kept kept as the guest set them, $given given their categories"
            }
        else
            $BB chcon -h -R u:object_r:app_data_file:s0 "$d"/* 2>/dev/null || true
        fi
    fi
done
$BB chown -h -R 1023:1023 "$STAGE/data/media" 2>/dev/null || true
$BB chmod 0770 "$STAGE/data/media" "$STAGE/data/media/0" 2>/dev/null || true
$BB chcon -h -R u:object_r:media_rw_data_file:s0 "$STAGE/data/media" 2>/dev/null || true
# data/apex (host /data/apex) and data/adb (host /data/adb) are left alone: they
# are the host's own directories bind-mounted in, already labeled correctly, and
# chcon-ing a bind mount would relabel the host's copy.

echo "=== 5c. $(date +%T) Fixing staged /data ownership and modes ==="
# The stage tree is created by root under /data/local/tmp, so its top-level
# directories come out root:root 0755. A real /data is system:system 0771, and
# system_server (uid 1000) has to be able to create /data/app/vmdl*.tmp:
#   Failed to prepare session dir: /data/app/vmdl10992519.tmp
# With 0755 root:root that mkdir gets EACCES and *every* install fails, which is
# what "non-system apps / downloads crash" looked like from the outside.
$BB chown system:system "$STAGE/data" 2>/dev/null || true
$BB chmod 0771 "$STAGE/data" 2>/dev/null || true
for d in app app-staging anr dalvik-cache incremental property resource-cache rollback ss system; do
    [ -e "$STAGE/data/$d" ] || mkdir -p "$STAGE/data/$d" 2>/dev/null || continue
    $BB chown system:system "$STAGE/data/$d" 2>/dev/null || true
    $BB chmod 0771 "$STAGE/data/$d" 2>/dev/null || true
done
mkdir -p "$STAGE/data/misc/profiles/cur/0" "$STAGE/data/misc/profiles/ref/0" 2>/dev/null || true
$BB chown system:system "$STAGE/data/misc" "$STAGE/data/misc/profiles" 2>/dev/null || true
for d in "$STAGE/data/misc/profiles/cur" "$STAGE/data/misc/profiles/ref" \
         "$STAGE/data/misc/profiles/cur/0" "$STAGE/data/misc/profiles/ref/0"; do
    [ -d "$d" ] && $BB chown system:system "$d" 2>/dev/null || true
done
if [ -d "$STAGE/data/misc/adb" ]; then
    $BB chown -h -R 1000:2000 "$STAGE/data/misc/adb" 2>/dev/null || true
    $BB chmod 02755 "$STAGE/data/misc/adb" 2>/dev/null || true
    $BB chcon -h -R u:object_r:adb_keys_file:s0 "$STAGE/data/misc/adb" 2>/dev/null || true
    if [ -f "$STAGE/data/misc/adb/adb_keys" ]; then
        $BB chmod 0644 "$STAGE/data/misc/adb/adb_keys" 2>/dev/null || true
    fi
fi

# Pixel guest only (an image with oplus-services.jar is ColorOS, unchanged).
# After 5b and 5c, which relabel and re-own the staged trees every session.
GUEST_OPLUS=0
{ [ -e "$ROOTFS/system/framework/oplus-services.jar" ] || [ -L "$ROOTFS/system/framework/oplus-services.jar" ]; } && GUEST_OPLUS=1
[ "$GUEST_OPLUS" = 1 ] || echo "=== 5c2. One UI's preferred APNs and Bluetooth pairings for the guest ==="
# Preferred (attach) APN per SIM, from One UI: oneos_switch.sh recorded
# host_pref_apn ("slot mcc mnc apn") while One UI's telephony provider ran.
# Runs 41 and 42: with no preferred APN for SIM 2 (a fresh stage) Pixel's
# DataProfileManager took the carrier's first APN, web1, as the LTE attach APN;
# SIM 2 left LTE a second later and stayed on 3G for the session. One UI and
# ColorOS attach with web2. Picking it in Settings once the session runs is too
# late (the modem has given up on LTE by then), and that pick stays in the stage.
# So before every boot the guest's TelephonyProvider (com.android.providers.
# telephony, user_de/0, uid radio) gets One UI's APN in its preferred-full-apn
# prefs: apn<sub>, mcc<sub> and mnc<sub> as strings, every other <field><sub>
# removed; and apn_id<sub> / explicit_set_called<sub> are dropped from
# preferred-apn. With no saved id, getPreferredApnId looks the APN up by the
# fields present (getString(field + sub)) and keeps it when exactly one APN
# matches (web2: one, row 8 in run 42); no match leaves the guest's own
# choice, as before. Guest sub = slot + 1 (runs 41 and 42; the UI activator logs
# the guest's mapping). Android's SharedPreferences text XML; a .bak left by an
# interrupted write is what Android would load, so it is taken first. Never
# through a link. ONEOS_GUEST_APN=0 keeps the guest's own APNs.
TP_DIR="$STAGE/data/user_de/0/com.android.providers.telephony"
TP_PREFS="$TP_DIR/shared_prefs"
# <prefs file> <sub> ids|fields [<apn> <mcc> <mnc>]: one SharedPreferences file
# rewritten without apn_id<sub> / explicit_set_called<sub> (ids) or without any
# <field><sub> and with the three strings (fields). 0 done, 1 left as it was.
apn_prefs() {
    p_f=$1; p_s=$2; p_mode=$3; p_a=$4; p_c=$5; p_n=$6
    p_new="$p_f.oneos-new"
    rm -f "$p_new"
    if [ -f "$p_f.bak" ] && [ ! -L "$p_f.bak" ]; then mv -f "$p_f.bak" "$p_f"; else rm -f "$p_f.bak"; fi
    [ -L "$p_f" ] && rm -f "$p_f"
    p_src=/dev/null
    if [ -f "$p_f" ]; then
        [ "$(head -c 5 "$p_f")" = "<?xml" ] || return 1
        p_src=$p_f
    elif [ "$p_mode" = ids ]; then
        return 0
    fi
    # Field names end in a letter or _, so the trailing digits are the sub id
    # (apn12 is sub 12's, never sub 2's).
    awk -v s="$p_s" -v mode="$p_mode" -v a="$p_a" -v c="$p_c" -v n="$p_n" \
        -v hdr="<?xml version='1.0' encoding='utf-8' standalone='yes' ?>" '
        function drop(nm,   p) {
            if (mode == "ids") return nm == "apn_id" s || nm == "explicit_set_called" s
            if (length(nm) <= length(s) || substr(nm, length(nm) - length(s) + 1) != s) return 0
            p = substr(nm, 1, length(nm) - length(s))
            return p ~ /^[a-z_]([a-z0-9_]*[a-z_])?$/
        }
        function add() {
            if (mode != "fields") return
            print "    <string name=\"apn" s "\">" a "</string>"
            print "    <string name=\"mcc" s "\">" c "</string>"
            print "    <string name=\"mnc" s "\">" n "</string>"
        }
        skip { if (index($0, "</string>")) skip = 0; next }
        match($0, / name="[^"]*"/) && drop(substr($0, RSTART + 7, RLENGTH - 8)) {
            if ($0 ~ /<string / && !index($0, "</string>") && $0 !~ /\/>[ \t]*$/) skip = 1
            next
        }
        /<map[ \t]*\/>/ { print "<map>"; add(); print "</map>"; next }
        /<\/map>/ { add(); print; next }
        { print }
        END { if (NR == 0) { print hdr; print "<map>"; add(); print "</map>" } }' "$p_src" > "$p_new" &&
        grep -q '</map>' "$p_new" || { rm -f "$p_new"; return 1; }
    if [ "$p_mode" = fields ]; then
        for p_kv in "apn$p_s>$p_a" "mcc$p_s>$p_c" "mnc$p_s>$p_n"; do
            [ "$(grep -c -F " name=\"${p_kv%%>*}\"" "$p_new")" = 1 ] &&
                [ "$(grep -c -F "<string name=\"${p_kv%%>*}\">${p_kv#*>}</string>" "$p_new")" = 1 ] || { rm -f "$p_new"; return 1; }
        done
    elif grep -q -F -e " name=\"apn_id$p_s\"" -e " name=\"explicit_set_called$p_s\"" "$p_new"; then
        rm -f "$p_new"; return 1
    fi
    chown 1001:1001 "$p_new" && chmod 0660 "$p_new" && mv -f "$p_new" "$p_f" || { rm -f "$p_new"; return 1; }
    $BB chcon u:object_r:radio_data_file:s0 "$p_f" 2>/dev/null || $BB chcon u:object_r:app_data_file:s0 "$p_f" 2>/dev/null || true
    return 0
}
if [ "$GUEST_OPLUS" = 1 ]; then
    :
elif [ "${ONEOS_GUEST_APN:-1}" != 1 ]; then
    echo "Guest attach APN: the guest's own (ONEOS_GUEST_APN=0)"
elif [ ! -s "$STAGE/host_pref_apn" ] || [ -L "$STAGE/host_pref_apn" ]; then
    echo "Guest attach APN: the guest's own (no preferred APN read from One UI)"
elif [ -L "$TP_DIR" ] || [ -L "$TP_PREFS" ]; then
    echo "WARNING: ${TP_PREFS#$STAGE/} or its folder is a symlink; guest attach APN not seeded"
else
    if [ ! -d "$TP_PREFS" ]; then
        mkdir -p "$TP_PREFS" && chown 1001:1001 "$TP_DIR" "$TP_PREFS" && chmod 0771 "$TP_PREFS"
        $BB chcon u:object_r:radio_data_file:s0 "$TP_DIR" "$TP_PREFS" 2>/dev/null || true
    fi
    while read -r slot mcc mnc apn rest; do
        case "$slot:$mcc:$mnc" in
            [0-7]:[0-9][0-9][0-9]:[0-9][0-9]|[0-7]:[0-9][0-9][0-9]:[0-9][0-9][0-9]) ;;
            *) echo "Guest attach APN: host_pref_apn line '$slot $mcc $mnc' not used"; continue ;;
        esac
        case "$apn" in
            ''|*[!A-Za-z0-9._-]*) echo "Guest attach APN: slot $slot APN name not used (unexpected characters)"; continue ;;
        esac
        [ -z "$rest" ] && [ ${#apn} -le 100 ] || { echo "Guest attach APN: host_pref_apn line for slot $slot not used"; continue; }
        sub=$((slot + 1))
        if apn_prefs "$TP_PREFS/preferred-full-apn.xml" "$sub" fields "$apn" "$mcc" "$mnc" &&
           apn_prefs "$TP_PREFS/preferred-apn.xml" "$sub" ids; then
            echo "Guest attach APN: slot $slot (sub $sub) -> $apn ($mcc $mnc, from One UI)"
        else
            echo "WARNING: Guest attach APN: slot $slot (sub $sub) not seeded (unexpected prefs file in ${TP_PREFS#$STAGE/}); the guest's own stays"
        fi
    done < "$STAGE/host_pref_apn"
fi
# Bluetooth pairings (run 42): the guest's stack starts from its own
# bt_config.conf, so none of One UI's paired devices were there, and pairing
# one of them again in the guest replaces that device's key for this phone (both
# systems have the phone's one Bluetooth address): One UI's pairing would stop
# working. So One UI's /data/misc/bluedroid/bt_config.conf (paired devices and
# their keys) is copied one way into the guest's stage copy at every switch:
# only a regular file, never through a link; only the stage's file is replaced,
# nothing is ever copied back, and a guest-only pairing lasts until the next
# switch. bluetooth 1002:1002 0660, bluetooth_data_file; a bt_config.bak from
# the guest's last session (the stack falls back to it) is deleted.
# ONEOS_GUEST_BT_IMPORT=0 keeps the guest's file (through the LE check below).
# Run 43, the first run with the import: One UI's LE keys are not in the layout
# the Pixel stack reads (LE_KEY_PID = 16-byte IRK, address type 00 or 01, the
# identity address). Every device's PID decoded to type 149, 181 or 13 and a
# made-up identity address (earbuds xx:xx -> yy:yy), and the stack used it anyway:
# Java and native sent A2DP, HFP and the pairing record itself to that address,
# so A2DP had no active peer (no Bluetooth audio session, PAL -19 on every
# write), HFP never got its service-level connection and SCO was refused. So
# the stage file is now One UI's through BT_SAN_AWK: if any device's LE_KEY_PID
# is not that layout with its own address, the file's LE layout is not the
# guest's (a car kit's LE_KEY_PENC was refused too), so every device loses its
# LE records (LE_*, Le*, AddrType, ServiceLe, GATT caching, LE Audio, CSIP,
# hearing aid, VCP), LE-only devices (DevType 2) are dropped and dual-mode ones
# become BR/EDR (DevType 3 -> 1); BR/EDR link keys stay. An AOSP-layout file
# passes unchanged. If the filter or the check after it fails, the guest starts
# with no pairings (the stage's bt_config.conf and .bak deleted): never an
# unchecked copy, and never run 43's stage file (One UI's bad PID data plus the
# guest's own key for the earbuds). ONEOS_GUEST_BT_LE_SANITIZE=0 skips the LE part (since
# run 44 the link key check below still runs). diag_bt/ gets the shape of One
# UI's file and of the guest's previous one (BT_SHAPE_AWK: key names, value
# lengths, hex or not, small type values, where the device's own address sits
# in LE_KEY_PID), never a key value or a full address. Run 43 also had the
# imported link key rejected (HCI_ERR_AUTH_FAILURE at the earbuds' first
# connection); the earbuds then asked to pair again and the guest's stack
# auto-accepted it, which replaced their key for this phone and broke One UI's
# pairing. Never pair One UI's devices in the guest (docs/pixel-guest.md).
# Run 44: One UI's link keys are not AOSP's. diag_bt/shape_oneui.txt has
# LinkKey len=64 hex (32 bytes) for both BR/EDR devices, and One UI's LE keys
# are 64 hex too; the Pixel stack's own (shape_guest_prev.txt) is 32 hex (16
# bytes). The stack found no usable key: HCI_ERR_AUTH_FAILURE, "Bond loss
# detected ... KEY_MISSING", autonomous re-pairing, three pairing dialogs, and
# a CsipSetCoordinatorService.bondStateChanged NPE that took the Bluetooth
# process down (17:32:08 to 17:35:21); the earbuds now hold a guest key and
# need pairing again in One UI. So the import is off by default
# (ONEOS_GUEST_BT_IMPORT=1 turns it on), and BT_SAN_AWK drops every device
# whose LinkKey is not exactly 32 hex chars, whichever file it reads: the
# stage's own file kept One UI's imported records with their 64-hex keys
# across the guest's own saves (run 43's, shape_guest_prev.txt device 1), and
# such a record goes through the same KEY_MISSING and re-pairing as soon as
# that device connects. A key the Pixel stack wrote is always 32 hex, so the
# guest's own pairings stay as they are.
BTC=/data/misc/bluedroid/bt_config.conf
BTD="$STAGE/data/misc/bluedroid"
BTDIAG="$STAGE/diag_bt"
# Every guest: the stage's folder and file are never One UI's own (a hard link
# of the file, or the folder reached another way than the checks at the top
# refuse). Nothing below, and no guest stack, may write to them.
if [ "$BTD" -ef /data/misc/bluedroid ] || { [ -e "$BTC" ] && [ "$BTD/bt_config.conf" -ef "$BTC" ]; }; then
    echo "ERROR: ${BTD#$STAGE/} or its bt_config.conf is One UI's own Bluetooth config; not starting the guest"
    exit 3
fi
rm -rf "$BTDIAG"
# Shared by both filters. A device section is [xx:xx:xx:xx:xx:xx] (written out:
# mawk and older busybox awk have no {n}).
BT_AWK_FN='function hex(s) { s = tolower(s); gsub(/[^0-9a-f]/, "", s); return s }
function isdev(s) { return s ~ /^\[[0-9A-Fa-f][0-9A-Fa-f]:[0-9A-Fa-f][0-9A-Fa-f]:[0-9A-Fa-f][0-9A-Fa-f]:[0-9A-Fa-f][0-9A-Fa-f]:[0-9A-Fa-f][0-9A-Fa-f]:[0-9A-Fa-f][0-9A-Fa-f]\]$/ }
function key(s) { sub(/[ \t]*=.*$/, "", s); return s }
function val(s) { sub(/^[^=]*=[ \t]*/, "", s); sub(/[ \t\r]+$/, "", s); return s }
'
# Names, lengths and layout facts only: a section or key name that is not a
# plain word is not shown, value= only for small numbers, and a device is its
# number plus the last two bytes of its address (as logcat masks it). For
# LE_KEY_PID: byte 16 (the AOSP address type) and the byte offset of the
# device's own address, as written and reversed (17 and - in AOSP's layout).
BT_SHAPE_AWK='function rev(a,   r, i) { r = ""; for (i = length(a) - 1; i >= 1; i -= 2) r = r substr(a, i, 2); return r }
function pos(h, a,   i) { for (i = 1; i + 11 <= length(h); i += 2) if (substr(h, i, 12) == a) return (i - 1) / 2; return "-" }
function name(k) { return (k ~ /^[A-Za-z_][A-Za-z0-9_]*$/ && length(k) <= 48 && !(length(k) >= 8 && k ~ /^[0-9A-Fa-f]+$/)) ? k : "(name not shown, " length(k) " chars)" }
/^\[/ { dev = isdev($0); a = hex($0)
    if (dev) print "[device " ++nd " xx:xx:xx:xx:" substr($0, 14); else print "[" name(substr($0, 2, length($0) - 2)) "]"
    next }
/=/ { k = key($0); v = val($0); x = (v ~ /^[0-9A-Fa-f]+$/) ? "hex" : "txt"; e = ""
    if (dev && x == "hex" && k == "LE_KEY_PID") { h = tolower(v); e = " byte16=" substr(h, 33, 2) " self_at=" pos(h, a) " self_rev_at=" pos(h, rev(a)) }
    if ((k == "DevType" || k == "AddrType" || k == "LinkKeyType" || k ~ /PairingAlgorithm$/) && v ~ /^[0-9]+$/ && length(v) <= 3) e = " value=" v
    printf "  %s len=%d %s%s\n", name(k), length(v), x, e
    next }
/[^ \t\r]/ { print "  (line without =, " length($0) " chars)" }'
# One UI's file is read once and kept in memory. A device whose LinkKey is not
# 32 hex chars (16 bytes, AOSP's form; One UI writes 64) is dropped whole (run
# 44), always. bad = devices whose LE_KEY_PID is not 23 bytes (IRK, type
# 00/01, the device's own address); with any, every device loses its LE
# records, LE-only devices are dropped and dual-mode ones become BR/EDR. A
# device dropped for its link key does not count: in the stage's own file
# those are One UI's leftovers (run 43's device 1 had a bad PID too), and they
# must not strip the LE keys of the pairings the guest made itself. LE=0
# (ONEOS_GUEST_BT_LE_SANITIZE=0) skips the LE part. The summary line goes to SUM.
BT_SAN_AWK='{ L[NR] = $0 }
/^\[/ { sec = $0; dev = isdev(sec); if (dev) ndev++; next }
dev && LE == 1 && /^LE_KEY_PID[ \t]*=/ { p = tolower(val($0)); t = substr(p, 33, 2)
    if (length(p) != 46 || p ~ /[^0-9a-f]/ || (t != "00" && t != "01") || substr(p, 35, 12) != hex(sec)) badpid[sec] = 1 }
dev && /^DevType[ \t]*=/ && val($0) == "2" { leonly[sec] = 1 }
dev && /^LinkKey[ \t]*=/ { lk = val($0); if (length(lk) != 32 || lk ~ /[^0-9A-Fa-f]/) badkey[sec] = 1 }
END { bad = 0; for (s in badpid) if (!(s in badkey)) bad++
    sec = ""; dev = 0; drop = 0
    for (i = 1; i <= NR; i++) { l = L[i]
        if (l ~ /^\[/) { sec = l; dev = isdev(sec); drop = 0
            if (dev && (sec in badkey)) { drop = 1; keygone++ }
            else if (bad && dev && (sec in leonly)) { drop = 1; gone++ } }
        if (drop) continue
        if (bad && dev && l !~ /^\[/) {
            k = key(l)
            if (k ~ /^(LE_|Le[A-Z]|AddrType$|Services?Le$|Gatt|Csis|HearingAid|Sink|Source|VolumeControl|Bass)/) { cut[sec] = 1; continue }
            if (k == "DevType" && val(l) == "3") { print "DevType = 1"; continue }
        }
        print l }
    n = 0; for (s in cut) n++
    printf "%d devices, %d with a LinkKey not in AOSP form (32 hex) dropped, ", ndev, keygone > SUM
    if (LE == 1) printf "%d LE_KEY_PID not in the guest layout: LE records removed from %d, %d LE-only dropped\n", bad, n, gone > SUM
    else printf "LE check off (ONEOS_GUEST_BT_LE_SANITIZE=0)\n" > SUM }'
# The stage's bt_config.conf from $1 (One UI's file, or the stage's own) through
# BT_SAN_AWK, via a temp file: the link key check always, the LE check unless
# ONEOS_GUEST_BT_LE_SANITIZE=0. A failure, or no [Adapter] in the result,
# deletes the stage's file and .bak: no pairings, never an unchecked file. Only
# the stage's folder is written; $1 is only read.
bt_stage_conf() {
    rm -f "$BTD/bt_config.conf.oneos-new" "$BTD/bt_config.bak"
    bt_le=1; [ "${ONEOS_GUEST_BT_LE_SANITIZE:-1}" = 0 ] && bt_le=0
    if $BB awk -v SUM="$BTDIAG/sanitize.txt" -v LE="$bt_le" "$BT_AWK_FN$BT_SAN_AWK" "$1" > "$BTD/bt_config.conf.oneos-new" &&
       grep -q '^\[Adapter\]' "$BTD/bt_config.conf.oneos-new" &&
       chown 1002:1002 "$BTD/bt_config.conf.oneos-new" && chmod 0660 "$BTD/bt_config.conf.oneos-new" &&
       mv -f "$BTD/bt_config.conf.oneos-new" "$BTD/bt_config.conf"; then
        $BB chcon u:object_r:bluetooth_data_file:s0 "$BTD/bt_config.conf" 2>/dev/null || true
        return 0
    fi
    rm -f "$BTD/bt_config.conf.oneos-new" "$BTD/bt_config.conf" "$BTD/bt_config.bak"
    return 1
}
# Run 44: no import unless ONEOS_GUEST_BT_IMPORT=1 (see above).
# One UI guests (One UI 9.5): Samsung's stack writes its link keys as 64 hex, the same form as One UI's, so the
# AOSP key check above dropped every device the guest itself had paired, at every switch (F8U owner 12-03:
# "bluetooth kept getting removed"). Their own file stays as the guest saved it; no import.
GUEST_ONEUI_BT=0
grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && GUEST_ONEUI_BT=1
bt_own=0
if [ "$GUEST_OPLUS" = 1 ]; then
    :
elif [ "$GUEST_ONEUI_BT" = 1 ]; then
    echo "Guest Bluetooth pairings: the One UI guest's own, unchanged (Samsung's stack, its own key form; no AOSP key check, no import)"
elif [ "${ONEOS_GUEST_BT_IMPORT:-0}" != 1 ]; then
    echo "Guest Bluetooth pairings: the guest's own; One UI's are not imported (its link keys are not in AOSP form; ONEOS_GUEST_BT_IMPORT=1 imports them)"
    bt_own=1
elif [ -L /data/misc/bluedroid ] || [ -L "$BTC" ] || [ ! -f "$BTC" ]; then
    echo "Guest Bluetooth pairings: One UI's bt_config.conf is missing or not a regular file; the guest's own stays"
    bt_own=1
elif [ -L "$BTD" ] || [ ! -d "$BTD" ]; then
    echo "WARNING: ${BTD#$STAGE/} is missing or a symlink; One UI's Bluetooth pairings not copied"
else
    mkdir -p "$BTDIAG"
    if [ -f "$BTD/bt_config.conf" ] && [ ! -L "$BTD/bt_config.conf" ]; then
        $BB awk "$BT_AWK_FN$BT_SHAPE_AWK" "$BTD/bt_config.conf" > "$BTDIAG/shape_guest_prev.txt" 2>&1
    fi
    $BB awk "$BT_AWK_FN$BT_SHAPE_AWK" "$BTC" > "$BTDIAG/shape_oneui.txt" 2>&1
    if bt_stage_conf "$BTC"; then
        echo "Guest Bluetooth pairings: One UI's imported (ONEOS_GUEST_BT_IMPORT=1), never copied back; $(cat "$BTDIAG/sanitize.txt" 2>/dev/null)"
    else
        echo "WARNING: One UI's Bluetooth pairings not imported (the checks failed, or no [Adapter]); the guest starts with no pairings"
    fi
fi
# The guest's own file gets the same checks (run 44 review): the stage's file
# from runs 43 and 44 still holds One UI's records, LE ones with the bad PIDs
# and BR/EDR ones with 64-hex link keys (the guest's stack saved what it had
# loaded), so with no import, or no file in One UI, they would come back. A
# file the Pixel stack wrote from its own pairings passes unchanged.
if [ $bt_own = 1 ] && [ ! -L "$BTD" ] && [ -d "$BTD" ] &&
   [ -f "$BTD/bt_config.conf" ] && [ ! -L "$BTD/bt_config.conf" ]; then
    mkdir -p "$BTDIAG"
    $BB awk "$BT_AWK_FN$BT_SHAPE_AWK" "$BTD/bt_config.conf" > "$BTDIAG/shape_guest_prev.txt" 2>&1
    if bt_stage_conf "$BTD/bt_config.conf"; then
        echo "Guest Bluetooth pairings: the guest's own after the checks; $(cat "$BTDIAG/sanitize.txt" 2>/dev/null)"
    else
        echo "WARNING: the guest's own Bluetooth pairings failed the checks (or have no [Adapter]); the guest starts with no pairings"
    fi
fi
# Which of the guest's own devices One UI has paired too (run 45). A device
# keeps one key for the phone's one Bluetooth address, so once One UI has
# paired it again (as asked after run 44), the guest's key for it is out of
# date: at its first connection in the guest it fails authentication and the
# stack asks to pair again (run 44's bond loss and pairing dialogs), and
# accepting unpairs it in One UI. Counted, with the last two address bytes as
# logcat shows them, and One UI's file's shape in diag_bt/shape_oneui.txt (no
# key value, no full address). One UI's file is only read, as for the import.
if [ $bt_own = 1 ] && [ ! -L /data/misc/bluedroid ] && [ ! -L "$BTC" ] && [ -f "$BTC" ] &&
   [ ! -L "$BTD" ] && [ -f "$BTD/bt_config.conf" ] && [ ! -L "$BTD/bt_config.conf" ]; then
    mkdir -p "$BTDIAG"
    $BB awk "$BT_AWK_FN$BT_SHAPE_AWK" "$BTC" > "$BTDIAG/shape_oneui.txt" 2>&1
    both=$($BB awk "$BT_AWK_FN"'FILENAME == ARGV[1] { if (isdev($0)) one[tolower($0)] = 1; next }
        isdev($0) { n++; if (tolower($0) in one) { b++; s = s ", xx:xx:xx:xx:" substr($0, 14, 5) } }
        END { printf "%d of the %d devices paired in the guest%s", b, n, (b ? " (" substr(s, 3) ")" : "") }' "$BTC" "$BTD/bt_config.conf" 2>/dev/null)
    echo "Guest Bluetooth pairings: ${both:-not compared}: also paired in One UI (if One UI paired one again after the guest did, the guest's key is out of date: a pairing request at its first connection in the guest, and accepting it unpairs it in One UI)"
fi

echo "=== 5d. $(date +%T) Bridging host /data app and storage trees into the staged /data ==="
# installd and artd are HOST daemons (started by Samsung init, they cannot be
# moved into the container namespace). Left alone they create every app data
# dir, dalvik-cache entry and dexopt profile in the real /data, which the guest
# can never see - so every app process the guest zygote forks dies with:
#   Failed to mount /data_mirror/data_de/null/0/<pkg> to /data/user_de/0/<pkg>:
#   No such file or directory
# ("Failed to attach" / "start timeout" in ActivityManager.) Bind the staged
# equivalents over those host paths for the duration of the session, so those
# daemons write into the guest's data. One UI is not running meanwhile and
# return_to_oneui.sh removes the binds again.
# One UI Home stores independent main and cover grids in Preferences DataStore.
# Copy only the stock layout preferences. Workspace pages, icons and unrelated
# guest settings stay in their existing storage.
f8_merge_home_prefs() {
    for f8_file in "$1" "$2"; do
        [ -f "$f8_file" ] && [ ! -L "$f8_file" ] &&
            [ "$(stat -c %s "$f8_file")" -le 262144 ] || return 1
    done
    od -An -v -tu1 "$1" > "$4/host" && od -An -v -tu1 "$2" > "$4/guest" || return 1
    LC_ALL=C awk -v kind="$3" '
        function varint(    v,m,b) {
            v=0; m=1
            do {
                if (p>limit || m>268435456) exit 1
                b=a[p++]; v+=b%128*m; m*=128
            } while (b>=128)
            return v
        }
        function wanted(key) {
            if (kind=="common")
                return key=="pref_cover_main_sync" || key=="pref_cover_main_sync_port_optimize" ||
                    key=="pref_item_size_level_key"
            return key ~ /^(front_)?(Workspace[.]Cell[XY]|Apps[.]Cell[XY]|Workspace[.]Hotseat[.]Count|Folder[.]Grid|Freegrid[.]Cell[XY])$/
        }
        function emit(first,last,    i) {
            for (i=first;i<last;i++) printf "%c",a[i]
        }
        function process(first,last,stock,    start,span,finish,len,key,i) {
            p=first; limit=last
            while (p<=limit) {
                start=p
                if (a[p++]!=10) exit 1
                span=varint(); finish=p+span
                if (finish>limit+1 || a[p++]!=10) exit 1
                len=varint()
                if (p+len>=finish || a[p+len]!=18) exit 1
                key=""
                for (i=0;i<len;i++) key=key sprintf("%c",a[p+i])
                if (stock && wanted(key)) {
                    if (key in host_start) exit 1
                    host_start[key]=start; host_end[key]=finish
                    stock_order[++count]=key
                } else if (!stock) {
                    if (key in host_start) {
                        if (seen[key]++) exit 1
                        emit(host_start[key],host_end[key])
                    } else emit(start,finish)
                }
                p=finish
            }
        }
        {
            for (i=1;i<=NF;i++) a[++n]=$i
            if (FILENAME==ARGV[1]) host_end_at=n
        }
        END {
            if (!host_end_at || host_end_at==n) exit 1
            process(1,host_end_at,1)
            if (!count) exit 1
            process(host_end_at+1,n,0)
            for (i=1;i<=count;i++)
                if (!(stock_order[i] in seen)) emit(host_start[stock_order[i]],host_end[stock_order[i]])
        }' "$4/host" "$4/guest"
}

f8_migrate_home_layout() (
    host_dir=/proc/1/root/data/data/com.sec.android.app.launcher/files/datastore
    guest_dir="$STAGE/data/user/0/com.sec.android.app.launcher/files/datastore"
    [ "$(readlink -f "$guest_dir")" = "$guest_dir" ] && [ -d "$guest_dir" ] || return 1
    scratch=$(mktemp -d "$guest_dir/.oneos-layout.XXXXXX") || return 1
    trap 'rm -f "$scratch"/host "$scratch"/guest "$scratch"/common "$scratch"/grid; rmdir "$scratch"' EXIT
    for kind in common grid; do
        case "$kind" in
            common) name=com.sec.android.app.launcher.common.prefs.preferences_pb ;;
            grid) name=com.sec.android.app.launcher.prefs.preferences_pb ;;
        esac
        target="$guest_dir/$name"
        f8_merge_home_prefs "$host_dir/$name" "$target" "$kind" "$scratch" > "$scratch/$kind" || return 1
        owner=$(stat -c '%u:%g' "$target") &&
            mode=$(stat -c %a "$target") &&
            context=$(ls -dZ "$target" | awk '{print $1}') || return 1
        case "$context" in u:object_r:*) ;; *) return 1 ;; esac
        chown "$owner" "$scratch/$kind" && chmod "$mode" "$scratch/$kind" &&
            "$BB" chcon "$context" "$scratch/$kind" || return 1
    done
    mv -f "$scratch/common" "$guest_dir/com.sec.android.app.launcher.common.prefs.preferences_pb" &&
        mv -f "$scratch/grid" "$guest_dir/com.sec.android.app.launcher.prefs.preferences_pb"
)
if [ "$ONEUI95_FOLD8" = 1 ] && [ ! -e "$STAGE/data/.oneui95-fold8-home-layout" ] &&
   [ ! -L "$STAGE/data/.oneui95-fold8-home-layout" ] && f8_migrate_home_layout; then
    : > "$STAGE/data/.oneui95-fold8-home-layout"
    echo "One UI 9.5: applied the stock Fold8 inner and cover Home grid preferences"
fi

# OneOS: /data/data and /data/media as well. For user 0, installd's CE app data
# path is /data/data, not /data/user/0, and in run 25 the guest's
# destroyUserData(0) went through the host installd into One UI's real
# /data/data and /data/media. Host path:stage path.
# $BRIDGES comes from bridges.sh (sourced at the top).
rm -f "$STAGE/share_holder.pid"
# 0.5.31: One UI's own app, data and user_de folders, read only, for Bring apps while the session runs: the
# bridges below cover them in One UI's namespace, so the root script's bring-add read the guest's folders and
# refused every One UI app ("not an installed user app"; owner's A36, HyperOS, com.fahadali.xgram). Root's
# alone (0700), outside /data, never in the guest's namespace (guest_start.sh drops it there), gone at the
# return (return_to_oneui.sh). ONEOS_BRING_LIVE_VIEW=0 leaves it out (Bring apps then works with the guest down only).
OUV=/mnt/oneos_oneui
for d in app data user_de; do umount -l "$OUV/$d" 2>/dev/null; done
if [ "${ONEOS_BRING_LIVE_VIEW:-1}" = 1 ] && mkdir -p "$OUV" && chmod 700 "$OUV"; then
    for d in app data user_de; do
        [ -d "/data/$d" ] && ! awk -v p="/data/$d" '$5 == p' /proc/self/mountinfo | grep -q . || continue
        # Private before the bridges: a bind of /data/$d joins /data's peer group, so the bridge below
        # propagated onto the view too and Bring apps read the guest's apps again (owner's A36, 11-20,
        # 0.5.31 test: xgram "not an installed user app", mountinfo showed the bridge stacked on the view).
        # busybox remounts a bind only with the path twice (one path: "can't find ... in /proc/mounts",
        # and the view stayed writable).
        mkdir -p "$OUV/$d" && $BB mount --bind "/data/$d" "$OUV/$d" || continue
        if ! $BB mount --make-private "$OUV/$d"; then
            umount -l "$OUV/$d" 2>/dev/null; echo "WARNING: could not make $OUV/$d private; left out (Bring apps works with the guest down only)"; continue
        fi
        if $BB mount -o remount,bind,ro,nosuid,nodev "$OUV/$d" "$OUV/$d"; then
            echo "One UI's /data/$d read only at $OUV/$d (Bring apps)"
        else
            umount -l "$OUV/$d" 2>/dev/null; echo "WARNING: could not make $OUV/$d read only; left out (Bring apps works with the guest down only)"
        fi
    done
fi
for pair in $BRIDGES; do
    h=${pair%%:*}; s=${pair#*:}
    mkdir -p "$STAGE/data/$s" 2>/dev/null || true
    if [ -d "/data/$h" ] && ! mount | grep -q " /data/$h "; then
        $BB mount --bind "$STAGE/data/$s" "/data/$h" 2>/dev/null && echo "Bridged /data/$h -> $STAGE/data/$s"
    fi
done
# Every one of them must now be the staged copy, or the guest is not started.
unbridged=""
for pair in $BRIDGES; do
    h=${pair%%:*}; s=${pair#*:}
    [ -e "/data/$h" ] || continue
    [ "$(stat -c %d:%i "/data/$h" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/data/$s" 2>/dev/null)" ] || unbridged="$unbridged /data/$h"
done
if [ -n "$unbridged" ]; then
    echo "ERROR: not bridged to the staged copy:$unbridged; not starting the guest"
    exit 3
fi
echo "All host data trees bridged to the staged copies ($BRIDGES)"

mount | grep -q "$ROOTFS/data " || $BB mount --bind "$STAGE/data" "$ROOTFS/data"
# OneOS: private before anything is mounted beneath it. $STAGE/data lives on
# the host's shared /data, so this bind joins /data's peer group and the binds
# below propagated back into the host as /data/local/tmp/oneos/data/apex
# etc.: One UI's live /data/apex (its decompressed APEXes) showed up inside the
# stage tree, and One UI's APEXes read back with I/O errors afterwards.
$BB mount --make-private "$ROOTFS/data"
mount | grep -q "$ROOTFS/data/adb " || $BB mount --bind /data/adb "$ROOTFS/data/adb"
mount | grep -q "$ROOTFS/data/apex " || $BB mount --bind /data/apex "$ROOTFS/data/apex"
# OneOS: both read-only for the guest. /data/adb is the root manager's own
# (ksud, modules, allowlist); nothing the container runs has to write it now
# that guest_start.sh uses data/oneos_bin/busybox (takeover.log has both binds'
# options and the guest's su -c id). Only host apexd writes /data/apex, from
# One UI's namespace, which this bind does not change. remount,bind changes
# this one bind, never the /data filesystem; checked below: host /data must
# still be read-write. ONEOS_GUEST_DATA_ADB_RW=1 / ONEOS_GUEST_DATA_APEX_RW=1
# keep a bind writable (not with ONEOS_APP).
for d in adb apex; do
    case "$d" in
        adb) knob=ONEOS_GUEST_DATA_ADB_RW; keep=${ONEOS_GUEST_DATA_ADB_RW:-0} ;;
        *) knob=ONEOS_GUEST_DATA_APEX_RW; keep=${ONEOS_GUEST_DATA_APEX_RW:-0} ;;
    esac
    [ "$keep" = 1 ] && [ "${ONEOS_APP:-0}" != 1 ] && { echo "Host /data/$d stays writable in the guest ($knob=1)"; continue; }
    # With the source given: busybox looks a lone target up in /proc/mounts and
    # gives up ('can't find ... in /proc/mounts', run 36a). nosuid,nodev,noatime
    # again, or the remount drops them. Never toybox mount here: it answered
    # EBUSY, a superblock remount of /data, not of this bind.
    r=$($BB mount -o remount,bind,ro,nosuid,nodev,noatime "/data/$d" "$ROOTFS/data/$d" 2>&1) ||
        echo "remount of the /data/$d bind failed: $r"
    opts=$(awk -v p="$ROOTFS/data/$d" '$5 == p {print $6}' /proc/self/mountinfo | tail -n 1)
    case ",$opts," in
        *,ro,*) echo "Host /data/$d read-only in the guest" ;;
        *) echo "WARNING: host /data/$d stays writable in the guest (bind options: ${opts:-none})"
           # The root manager's data must not be writable from the guest.
           [ "$d" = adb ] && [ "${ONEOS_APP:-0}" = 1 ] && { echo "ERROR: not starting the guest with host /data/adb writable"; exit 3; } ;;
    esac
done
# The remounts must not have touched host /data itself (its own bind options
# and the filesystem's), or One UI's /data would be read-only.
DATA_MNT=$(awk '$5 == "/data" {print $6}' /proc/self/mountinfo | tail -n 1)
DATA_SB=$(awk '$5 == "/data" {print $NF}' /proc/self/mountinfo | tail -n 1)
DATA_BAD=""
case ",$DATA_MNT," in *,rw,*) ;; *) DATA_BAD=1 ;; esac
case ",$DATA_SB," in *,rw,*) ;; *) DATA_BAD=1 ;; esac
if [ -n "$DATA_BAD" ]; then
    echo "ERROR: host /data is not read-write any more ($DATA_MNT / $DATA_SB); not starting the guest (the return reboots)"
    exit 3
fi
# $ROOTFS/data/media is the staged $STAGE/data/media (section 5), not the
# phone's: the guest never gets the real shared storage.

# KernelSU inside the guest (0.4.39). The guest's KernelSU manager (oneos_switch.sh
# installs One UI's) runs ksud as root; from here its init-level commands reach
# the phone's own init, One UI's: soft-reboot stops every service (One UI's HALs
# with the guest's), resets sys.boot_completed and runs the module stages, and
# post-fs-data, services, boot-completed, late-load, unload, uninstall and the
# boot-image commands are One UI's boot. And One UI's modules are One UI's: a
# guest system keeps its own (owner: separate per system).
# So in this namespace /data/adb is a tmpfs: One UI's entries bound read-only,
# except modules and modules_update, which are this system's own folders in its
# data (data/oneos_ksu; guest_modules.sh applies them to this system's tree), and
# ksud, which is a wrapper: a soft reboot becomes a request to oneos_switch.sh's
# watcher (oneos.guest.powerctl; guest_softreboot.sh restarts this system only),
# those commands are refused, the rest is the real ksud (bound read-only at
# /data/oneos_ksu/ksud.real; the manager's own bundled copy is replaced with the
# same wrapper by the UI activator). su is not affected: KernelSU's su runs
# /system/bin/sh, and the guest's /system/xbin/su is its own copy (section 6).
# Every mount here is under the guest's private tree and made private itself;
# init's mount table is checked afterwards, and all of it undone if anything
# reached One UI's /data/adb.
if [ -f /data/adb/ksud ] && [ "${ONEOS_GUEST_KSUD_WRAP:-1}" = 1 ]; then
    KW="$STAGE/data/oneos_ksu"
    GA="$ROOTFS/data/adb"
    mkdir -p "$KW/modules" "$KW/modules_update" && chmod 755 "$KW" && chmod 755 "$KW/modules" "$KW/modules_update"
    cat > "$KW/ksud" <<'KSUDWRAP'
#!/system/bin/sh
# OneOS: KernelSU's ksud inside a guest system. Commands that drive init would
# act on the phone's own init (One UI's), so they never run from here.
case "$1" in
    soft-reboot)
        setprop oneos.guest.powerctl "ksud:soft-reboot"
        echo "OneOS: soft reboot of this system requested"
        exit 0 ;;
    post-fs-data|services|boot-completed|late-load|unload|uninstall|install|insmod|boot-patch|boot-patch-v2|boot-restore)
        echo "OneOS: 'ksud $1' acts on One UI's boot; not run inside this system" >&2
        exit 1 ;;
    debug)
        # The manager's root shell asks for the global mount namespace, which is
        # One UI's (init's): module lists and installs there would be One UI's.
        # This system's own namespace instead (its /data/adb view, its modules).
        if [ "$2" = su ]; then
            shift 2
            n=$#
            for a in "$@"; do case "$a" in -g|--global-mnt) ;; *) set -- "$@" "$a" ;; esac; done
            shift $n
            set -- debug su "$@"
        fi ;;
esac
exec /data/oneos_ksu/ksud.real "$@"
KSUDWRAP
    chmod 755 "$KW/ksud"
    : > "$KW/ksud.real" 2>/dev/null
    # ksud's module commands (list, install, uninstall, enable, disable, action)
    # first enter the mount namespace of pid 1, as format!("/proc/{}/ns/mnt", 1):
    # from a guest that is One UI's init, whatever namespace they were run in. In
    # 0.4.39 test4 two modules installed in ColorOS landed in One UI's
    # /data/adb/modules_update. This kernel has no pid namespaces, and a mount
    # namespace file cannot be bound into a newer namespace, so the guest's ksud is
    # a copy whose format string reads /data/ instead of /proc/: pid 1's becomes
    # /data/1/ns/mnt, which in this system's data links to /proc/self/ns/mnt, its
    # own namespace. The template is checked byte by byte before and after; any
    # other ksud build leaves KernelSU out of this session.
    KG="$KW/ksud.guest"
    rm -f "$KG" "$KG.tmp"
    KT=''
    if cp /data/adb/ksud "$KG.tmp"; then
        KO=$(toybox grep -obaF /ns/mnt "$KG.tmp" 2>/dev/null | cut -d: -f1)
        if [ "$(echo "$KO" | grep -c .)" = 1 ] &&
           [ "$($BB dd if="$KG.tmp" bs=1 skip=$((KO - 9)) count=9 2>/dev/null | $BB od -An -tx1 | tr -d ' \n')" = 062f70726f632fc007 ]; then
            printf /data/ | $BB dd of="$KG.tmp" bs=1 seek=$((KO - 8)) conv=notrunc 2>/dev/null
            [ "$($BB dd if="$KG.tmp" bs=1 skip=$((KO - 9)) count=9 2>/dev/null | $BB od -An -tx1 | tr -d ' \n')" = 062f646174612fc007 ] &&
                chmod 755 "$KG.tmp" && mv "$KG.tmp" "$KG" && KT=1
        fi
    fi
    rm -f "$KG.tmp"
    mkdir -p "$STAGE/data/1/ns" && ln -sfn /proc/self/ns/mnt "$STAGE/data/1/ns/mnt"
    [ "$(readlink "$STAGE/data/1/ns/mnt")" = /proc/self/ns/mnt ] || KT=''
    ADB_HOST_MNT=$(grep -c ' /data/adb' /proc/1/mounts)
    awk '$2 ~ "^/data/adb" { print $2 }' /proc/1/mounts > "$STAGE/tmp/adb_mounts.before"
    ok=1
    [ "$KT" = 1 ] || { ok=0; echo "KernelSU in the guest: this ksud's module namespace switch was not found as expected; not patched"; }
    if [ $ok = 1 ] && $BB mount --make-private "$GA" && $BB mount -t tmpfs -o mode=0700,nosuid,nodev tmpfs "$GA" &&
       $BB mount --make-private "$GA"; then
        for e in $(ls -A /data/adb 2>/dev/null); do
            case "$e" in modules|modules_update) continue ;; esac
            if [ "$e" = ksud ]; then
                : > "$GA/ksud" && $BB mount --bind "$KW/ksud" "$GA/ksud" && $BB mount --make-private "$GA/ksud" || ok=0
            elif [ -L "/data/adb/$e" ]; then
                $BB cp -P "/data/adb/$e" "$GA/$e" 2>/dev/null
            elif [ -d "/data/adb/$e" ]; then
                mkdir "$GA/$e" && $BB mount --bind "/data/adb/$e" "$GA/$e" && $BB mount --make-private "$GA/$e" &&
                    $BB mount -o remount,bind,ro "/data/adb/$e" "$GA/$e" || ok=0
            elif [ -f "/data/adb/$e" ]; then
                : > "$GA/$e" && $BB mount --bind "/data/adb/$e" "$GA/$e" && $BB mount --make-private "$GA/$e" &&
                    $BB mount -o remount,bind,ro "/data/adb/$e" "$GA/$e" || ok=0
            fi
        done
        for d in modules modules_update; do
            mkdir "$GA/$d" && $BB mount --bind "$KW/$d" "$GA/$d" && $BB mount --make-private "$GA/$d" || ok=0
        done
        $BB mount --bind "$KG" "$ROOTFS/data/oneos_ksu/ksud.real" &&
            $BB mount -o remount,bind,ro "$KG" "$ROOTFS/data/oneos_ksu/ksud.real" || ok=0
    else
        ok=0
    fi
    [ "$(grep -c ' /data/adb' /proc/1/mounts)" = "$ADB_HOST_MNT" ] || ok=0
    if [ $ok = 1 ]; then
        echo "KernelSU in the guest: /data/adb is this system's view (One UI's entries read-only, its own modules in data/oneos_ksu, ksud the OneOS wrapper)"
    else
        # Undo all of it, One UI's side first if anything got there.
        for m in $(awk '$2 ~ "^/data/adb" { print $2 }' /proc/1/mounts | sort -r); do
            grep -qx "$m" "$STAGE/tmp/adb_mounts.before" || { $BB umount -l "$m" && echo "!!! KernelSU in the guest: $m had reached One UI's namespace; unmounted"; }
        done
        $BB umount -l "$ROOTFS/data/oneos_ksu/ksud.real" 2>/dev/null
        $BB umount -l "$GA" 2>/dev/null
        echo "KernelSU in the guest: view not set up; the guest's /data/adb stays One UI's, read-only (its KernelSU app is not installed this session)"
        rm -f "$KW/manager"
    fi
fi

echo "=== 5e. $(date +%T) Writing per-package data-dir helper ==="
# Apps installed before the /data bridge existed have no CE/DE data dirs in the
# guest tree, and the guest zygote refuses to fork them:
#   Failed to mount /data_mirror/data_de/null/0/<pkg> to /data/user_de/0/<pkg>
# This helper recreates the dirs for every package the guest knows about, with
# the uid PMS reports. oneos_switch.sh runs it once the container is up.
mkdir -p "$STAGE/data/local/tmp" 2>/dev/null || true
cat > "$STAGE/data/local/tmp/fix_app_dirs.sh" <<'FIXAPPDIRS'
#!/system/bin/sh
# Create missing CE/DE data dirs (and dexopt profile dirs) for every installed
# package, using the uid PMS reports. Idempotent.
created=0
profile_dirs=0
pkg=""
for tok in $(pm list packages -U 2>/dev/null); do
    case "$tok" in
        package:*) pkg="${tok#package:}"; uid="" ;;
        uid:*)     uid="${tok#uid:}" ;;
        *)         continue ;;
    esac
    [ -n "$pkg" ] && [ -n "$uid" ] || continue
    for d in "/data/user/0/$pkg" "/data/user_de/0/$pkg"; do
        [ -d "$d" ] && continue
        if mkdir -p "$d" 2>/dev/null; then
            chown "$uid:$uid" "$d" 2>/dev/null
            chmod 0700 "$d" 2>/dev/null
            created=$((created + 1))
        fi
    done
    for d in "/data/misc/profiles/cur/0/$pkg" "/data/misc/profiles/ref/0/$pkg"; do
        [ -d "$d" ] && continue
        if mkdir -p "$d" 2>/dev/null; then
            chown "$uid:$uid" "$d" 2>/dev/null
            chmod 0771 "$d" 2>/dev/null
            profile_dirs=$((profile_dirs + 1))
        fi
    done
    pkg=""; uid=""
done
echo "[fix_app_dirs] created $created data dirs, $profile_dirs profile dirs"

# Realign ownership of pre-existing data dirs with the uid PMS assigned.
# The staged /data tree was restored from a backup, so some app dirs are still
# owned by system:system with 0777 perms. ART then refuses to load any dex from
# them ("Writable dex file ... is not allowed"), and GMS/SQLite cannot chmod its
# own files ("FileUtils.setPermissions" warnings) and the app dies. Only dirs
# whose top-level owner is wrong are touched, so later boots stay cheap.
realigned=0
if [ -f /data/system/packages.list ]; then
    while read -r pkg auid rest; do
        case "$auid" in ''|*[!0-9]*) continue ;; esac
        for base in /data/user/0 /data/user_de/0; do
            d="$base/$pkg"
            [ -d "$d" ] || continue
            cur=$(stat -c %u "$d" 2>/dev/null)
            [ "$cur" = "$auid" ] && continue
            chown -h -R "$auid:$auid" "$d" 2>/dev/null
            chmod -R go-w "$d" 2>/dev/null
            realigned=$((realigned + 1))
        done
    done < /data/system/packages.list
fi
echo "[fix_app_dirs] realigned $realigned data dirs to their app uid"

# Navigation mode: ColorOS's SystemUI owns it (secure hide_navigationbar_enable,
# see the UI activator). Forcing the gestural overlay here kept ColorOS in
# 3-button mode with no buttons drawn (run 28). Only record the state.
echo "[fix_app_dirs] navigation: hide_navigationbar_enable=$(settings get secure hide_navigationbar_enable) navigation_mode=$(settings get secure navigation_mode)"

# OneOS: no SMS role write. OneLineage made LineageOS's com.android.messaging
# the default SMS app here on every boot; ColorOS has no such package (its own
# is com.android.mms) and keeps the user's choice.

# Bluetooth's GD stack asserts out of `storage_module.cc SaveImmediately` when
# it cannot persist its own config, and com.android.bluetooth then restarts
# every ~4 seconds for the rest of the session (1880 tombstones in one boot).
# The staged tree had no /data/misc/bluedroid at all; create it with the
# bluetooth uid (1002) so the stack can save bt_config.conf.
if [ ! -d /data/misc/bluedroid ]; then
    mkdir -p /data/misc/bluedroid /data/misc/bluetooth 2>/dev/null
    chown 1002:1002 /data/misc/bluedroid /data/misc/bluetooth 2>/dev/null
    chmod 0770 /data/misc/bluedroid /data/misc/bluetooth 2>/dev/null
    echo "[fix_app_dirs] created /data/misc/bluedroid for the bluetooth stack"
fi

# Code files must not be writable by the app that loads them. ART rejects any
# dex/apk/jar the calling uid could modify ("Writable dex file ... is not
# allowed"), which crash-looped GMS: its Dynamite modules in
# /data/user_de/0/.../app_chimera were installed 0755. The ownership pass above
# only touches dirs whose *top-level* owner is wrong, so GMS was skipped even
# though its files were wrong. Do this on both storages, cheaply.
code_files=0
for root in /data/user/0 /data/user_de/0; do
    [ -d "$root" ] || continue
    for f in $(find "$root" -type f \( -name '*.apk' -o -name '*.jar' -o -name '*.dex' \) -perm -0200 2>/dev/null); do
        chmod a-w "$f" 2>/dev/null && code_files=$((code_files + 1))
    done
done
echo "[fix_app_dirs] made $code_files code files read-only"

# The guest's Settings.Global.ADB_ENABLED defaults to null (treated as 0), and
# the guest's UsbDeviceManager drops the adb function from the USB gadget as
# soon as it starts. That is what kills the host adbd we rely on: adb dies
# seconds after the guest boots and macOS stops seeing the phone at all. Turn it
# on so the gadget keeps adb, and read back what actually happened.
# OneOS: only when One UI has USB debugging on (guest_prepare.sh leaves
# /data/oneos_host_adb then).
if [ -f /data/oneos_host_adb ]; then
    adb_before=$(getprop sys.usb.state)
    settings put global adb_enabled 1 2>/dev/null
    sleep 2
    echo "[fix_app_dirs] adb_enabled=1 (usb.state was '$adb_before', now '$(getprop sys.usb.state)')"
fi

# Record system services that failed to start (e.g. AdbService: "Failure
# starting ..."), so a problem behind a later crash can be traced without
# guessing from a fresh boot.
# SystemServer reports a service that threw during startup as
# "BOOT FAILURE starting X" (reportWtf) or "Failure starting X": catch both,
# plus anything mentioning AdbService, since that is the one we care about.
{
    logcat -d -b system 2>/dev/null | grep -a -E "BOOT FAILURE|Failure starting" | head -40
    echo "--- AdbService mentions ---"
    logcat -d -b system 2>/dev/null | grep -a -i "AdbService" | tail -10
} > /data/boot_failures.log 2>/dev/null || true
FIXAPPDIRS
chmod 755 "$STAGE/data/local/tmp/fix_app_dirs.sh" 2>/dev/null || true

# The guest has no installd, so nothing creates an app's data directories when
# it is installed. PMS records the package, then zygote aborts the first launch
# with "Failed to mount /data_mirror/data_de/null/0/<pkg> to
# /data/user_de/0/<pkg>: No such file or directory". Every app installed from
# inside the guest -- Play Store, Aurora, adb -- used to crash on launch this way.
# Create the scaffolding installd would; /data_mirror is a bind of these trees.
cat > "$STAGE/data/local/tmp/ensure_app_storage.sh" <<'ENSUREAPP'
#!/system/bin/sh
created=0
[ -f /data/system/packages.list ] || exit 0
realigned=0
while read -r pkg auid rest; do
    case "$auid" in ''|*[!0-9]*) continue ;; esac
    for d in "/data/user/0/$pkg:0771" "/data/user_de/0/$pkg:0700"; do
        p=${d%:*}; mode=${d##*:}
        if [ -d "$p" ]; then
            # Reinstalling a package can assign a NEW uid while the old data
            # dirs survive (uninstall has no installd to delete them), and the
            # app then fails with "SQLiteCantOpenDatabaseException: unable to
            # open database file" because it cannot write its own directory.
            cur=$(stat -c %u "$p" 2>/dev/null)
            if [ -n "$cur" ] && [ "$cur" != "$auid" ]; then
                chown -h -R "$auid:$auid" "$p" 2>/dev/null && realigned=$((realigned + 1))
            fi
            continue
        fi
        mkdir -p "$p" 2>/dev/null || continue
        chown "$auid:$auid" "$p" 2>/dev/null
        chmod "$mode" "$p" 2>/dev/null
        created=$((created + 1))
    done
    # External storage: owner is the app, group is ext_data_rw (1078).
    for kind in data media obb; do
        p="/data/media/0/Android/$kind/$pkg"
        if [ -d "$p" ]; then
            cur=$(stat -c %u "$p" 2>/dev/null)
            if [ -n "$cur" ] && [ "$cur" != "$auid" ]; then
                chown -h -R "$auid:1078" "$p" 2>/dev/null && realigned=$((realigned + 1))
            fi
            continue
        fi
        mkdir -p "$p" 2>/dev/null || continue
        chown "$auid:1078" "$p" 2>/dev/null
        chmod 0770 "$p" 2>/dev/null
        created=$((created + 1))
    done
done < /data/system/packages.list

# Shared storage skeleton. Without it MediaProvider cannot create
# /storage/emulated/0/Pictures/Screenshots and taking a screenshot crashes
# SystemUI ("Failed to create directory: .../.pending-NNN"), and every save
# dialog has nowhere to put its file.
for d in Pictures Pictures/Screenshots DCIM DCIM/Camera Movies Music Documents \
         Alarms Notifications Podcasts Ringtones Download; do
    p="/data/media/0/$d"
    [ -d "$p" ] && continue
    mkdir -p "$p" 2>/dev/null || continue
    chown 1023:1023 "$p" 2>/dev/null
    chmod 0775 "$p" 2>/dev/null
    created=$((created + 1))
done

if [ "$created" -gt 0 ] || [ "$realigned" -gt 0 ]; then
    echo "[ensure_app_storage] created $created dirs, realigned $realigned to new uids"
fi
exit 0
ENSUREAPP
chmod 755 "$STAGE/data/local/tmp/ensure_app_storage.sh" 2>/dev/null || true

# A new install only becomes launchable once the dirs above exist, so sweep
# while the guest is running instead of at boot only. Started by guest_start.
cat > "$STAGE/data/local/tmp/net_fix.sh" <<'NETFIX'
#!/system/bin/sh
# The guest's ConnectivityService cannot install its routes into the host's
# netd: every addRoute fails with "No such file or directory", so the final
# catch-all ip rule keeps pointing at a table from a previous network and all
# traffic ends in the "unreachable" rule. Symptom: the modem reports
# MOBILE[LTE] CONNECTED / VALIDATED, yet every app (Aurora, Play Store) says
# "check your internet connection" and even ping to the gateway fails.
# Keep a private table (4242) in sync with the live interface - wifi first,
# else mobile/CLAT - and point a catch-all rule at it. Idempotent.
# (Since guest_start.sh restarts netd, the guest's routes do reach netd's own
# tables; 0.4.58 limits the rule to what the phone itself sends, iif lo, so the
# hotspot's forwarded traffic keeps netd's tethering rules.)
# Usable = an IPv4 address AND a carrier. After One UI stops, wlan0 keeps One
# UI's DHCP address with the link down (run 28: 192.168.x.y on a "linkdown"
# wlan0 all session); picking it sent all traffic to a dead link.
# 0.5.56: both the host's watcher and the guest's app loop run this every 10 s,
# screen off too, about 40 programs a pass (A35 battery report: the loops' CPU
# plus Samsung's per-program FIVE check in kworkers). Links, addresses, rules
# and routes are summed first; when they are as this script last left them
# there is nothing to repair and it stops there. The sum is written when the
# script ends (after its own changes); the switch removes it at every start.
# ONEOS_NETFIX_FULL=1 always runs it.
NFS="${0%/*}/.net_fix.sum"
# Brief forms and IPv4 routes only: the address lifetimes and IPv6 route
# expiries count down every second (A36: no pass ever matched with them).
nf_sum() { { ip -br link show; ip -4 -br addr show; ip rule show; ip -4 route show table all; } 2>/dev/null | md5sum; }
NFNOW=$(nf_sum)
if [ "${ONEOS_NETFIX_FULL:-0}" != 1 ] && [ -n "$NFNOW" ]; then
    NFOLD=""; [ -f "$NFS" ] && read -r NFOLD < "$NFS"
    [ "$NFOLD" = "$NFNOW" ] && exit 0
fi
trap 'nf_sum > "$NFS" 2>/dev/null' EXIT
usable() {
    [ "$(cat "/sys/class/net/$1/carrier" 2>/dev/null)" = 1 ] &&
        ip -4 addr show "$1" 2>/dev/null | grep -q "inet "
}
# Without Wi-Fi: the mobile interface netd made the default network (its rule
# "fwmark 0x0/0xffff iif lo lookup <if>"), then the first usable rmnet_data.
# The first one alone could be the IMS PDN (0.4.60 reports 5278f632, 4cc84045:
# 4242 on the IMS rmnet_data for a while, the phone's internet into the IMS APN).
# 0.5.57: a rule's table as its interface. The host's ip names netd's tables ("lookup rmnet_data8"), the guest's
# prints their numbers ("lookup 1219", no rt_tables names in its namespace). Both copies of this script (the
# host watcher and the guest's app loop) run on the same rules, and the guest copy found no default-network
# rule, fell back to the first usable rmnet_data (the IMS PDN) and dropped every 14998 rule, which the host
# copy put back: the two undid each other all session, mobile data broken (S25 Ultra PixelOS 6d195291).
tdev() {
    case "$1" in
        ''|*[!0-9]*) echo "$1" ;;
        *) { ip route show table "$1"; ip -6 route show table "$1"; } 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "dev") { d = $(i + 1); if (d != "lo") { print d; f = 1; exit }; if (!fb) fb = d }} END { if (!f && fb) print fb }' ;;
    esac
}
iface=""
if usable wlan0; then
    iface=wlan0
else
    d=$(tdev "$(ip rule show 2>/dev/null | awk '/fwmark 0x0\/0xffff iif lo lookup / {print $NF; exit}')")
    case "$d" in rmnet_data*) usable "$d" && iface=$d ;; esac
    [ -n "$iface" ] || for d in $(ip -o link show 2>/dev/null | awk -F': ' '{print $2}' | sed 's/@.*//' | grep '^rmnet_data'); do
        if usable "$d"; then iface=$d; break; fi
    done
fi
[ -z "$iface" ] && exit 0
subnet=$(ip route show table all 2>/dev/null | awk -v d="$iface" \
    '$2=="dev" && $3==d && $0 ~ /scope link/ && $1 ~ /^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\// {print $1; exit}')
[ -z "$subnet" ] && exit 0
gw=$(ip route show table all 2>/dev/null | awk -v d="$iface" \
    '$1=="default" && $2=="via" && $4=="dev" && $5==d && $3 ~ /^[0-9]+\./ {print $3; exit}')
case "$iface" in
    # Raw-IP link, no ARP: a device route is enough. Carriers hand out small
    # subnets (run 27: a /30), where a guessed ".1" gateway is not even inside.
    rmnet_data*) via="dev $iface" ;;
    # no IPv4 default anywhere (netd never installed one): assume the first host
    *) [ -z "$gw" ] && gw="${subnet%.*}.1"; via="via $gw dev $iface" ;;
esac
cur_if=$(ip route show table 4242 2>/dev/null | awk '$1=="default"{for(i=1;i<NF;i++) if($i=="dev"){print $(i+1); exit}}')
if [ "$cur_if" != "$iface" ]; then
    ip route flush table 4242 2>/dev/null
    echo "net route: table 4242 now uses $iface ($via), was ${cur_if:-none}"
fi
ip route replace "$subnet" dev "$iface" table 4242 2>/dev/null
ip route replace default $via table 4242 2>/dev/null
# The phone's other IPv4 subnets (the hotspot's swlan0, USB and Bluetooth
# tethering, Wi-Fi Direct) are not reached through the upstream: throw them out
# of 4242, so the lookup falls through to netd's own tables as on One UI.
# Without this, every reply the phone itself sends to a hotspot client (DNS
# from dnsmasq, ICMP) took 4242's default back out of the upstream (S25 Ultra
# ColorOS sessions 30124d7e and 516ef4ce: clients connected, no internet).
# Prefixes shorter than /8 are left alone (a VPN's 0.0.0.0/1 split routes).
want=$(ip route show table all 2>/dev/null | awk -v d="$iface" \
    '$2=="dev" && $3!=d && $0 ~ / scope link/ && $1 ~ /^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+\/([89]|[12][0-9]|3[0-2])$/ {print $1}' | sort -u)
have=$(ip route show table 4242 2>/dev/null | awk '$1=="throw"{print $2}')
for p in $have; do
    case " $(echo $want) " in *" $p "*) ;; *) ip route del throw "$p" table 4242 2>/dev/null ;; esac
done
for p in $want; do
    case " $(echo $have) " in
        *" $p "*) ;;
        *) ip route replace throw "$p" table 4242 2>/dev/null && echo "net route: $p stays on netd's routes (not $iface)" ;;
    esac
done
# Priority must beat the per-uid rules netd already installed for previous
# networks (15040/29040/29998): app sockets carry an fwmark, so a catch-all
# placed after those still sends them into a dead table even though root's
# unmarked pings work.
# Only what the phone itself sends (iif lo). Forwarded packets keep netd's
# rules: the tethering module's "iif swlan0 lookup <upstream>" and the route
# back to the client's subnet. "from all lookup 4242" sent every reply from
# the internet to a hotspot client back out of the upstream, where the FORWARD
# chain dropped it.
cur=$(ip rule show 2>/dev/null | awk '/^14999:/{print; exit}')
case "$cur" in
    *"iif lo lookup 4242"*) ;;
    *)
        for n in 1 2 3; do ip rule del priority 14999 2>/dev/null || break; done
        ip rule add iif lo lookup 4242 priority 14999 2>/dev/null
        ip rule del priority 31999 2>/dev/null
        echo "net route repaired: $iface $subnet gw $gw"
        ;;
esac
# Sockets bound to a mobile network on purpose (Samsung IMS's SIP to the
# P-CSCF, MMS) carry that network's netId in their fwmark; netd routes them
# with its explicit-network rules (priority 16000, "fwmark 0x1<netId>/0x1ffff
# iif lo lookup rmnet_dataN"), which come after 14999. 0.4.60 S918B Viettel
# (65e30c5c): every REGISTER to 10.204.64.81 left through table 4242's
# rmnet_data0 and ended in TimerF; the one REGISTER sent while 4242 happened to
# use the IMS interface got its 401 at once. VPN apps (VpnService tun*) also
# rely on netd's explicit (16000) and bypassable-VPN (24000) rules, which sit
# after 14999 and would otherwise leak straight out of table 4242 (Issue #495).
# Mirror those rules at 14998 so they win over 4242; protected sockets (fwmark
# with 0x10000/0x20000) and excluded UIDs skip the tun* rules and fall through
# to 14999 as before. Kept in step with netd's whenever netd has live rules.
want_14998() {
    printf '%s\n' "$1" | awk '
        ($1 == "16000:" && / iif lo / && / fwmark /) || ($1 == "24000:" && / lookup /) {
            p = $1; tbl = ""
            for (i = 2; i < NF; i++) if ($i == "lookup") { tbl = $(i + 1); break }
            $1 = ""; sub(/^ +/, "")
            if (tbl != "") print p, tbl, $0
        }' | while read -r p tbl r; do
            d=$(tdev "$tbl")
            case "$p$d" in
                16000:rmnet_data*|16000:tun*|24000:tun*) printf '%s\n' "$r" ;;
            esac
        done
}
rules=$(ip rule show 2>/dev/null)
if printf '%s\n' "$rules" | awk '($1 == "16000:" && / iif lo / && / fwmark /) || ($1 == "24000:" && / lookup /) { f = 1; exit } END { exit !f }'; then
    want=$(want_14998 "$rules")
    have=$(printf '%s\n' "$rules" | awk '$1 == "14998:" { $1 = ""; sub(/^ +/, ""); print }')
    printf '%s\n' "$have" | while read -r r; do
        [ -n "$r" ] || continue
        printf '%s\n' "$want" | grep -qxF "$r" || { ip rule del $r priority 14998 2>/dev/null && echo "net route: dropped 14998: $r"; }
    done
    printf '%s\n' "$want" | while read -r r; do
        [ -n "$r" ] || continue
        printf '%s\n' "$have" | grep -qxF "$r" || { ip rule add $r priority 14998 2>/dev/null && echo "net route: 14998: $r (bound sockets keep their network)"; }
    done
fi
exit 0
NETFIX
chmod 755 "$STAGE/data/local/tmp/net_fix.sh" 2>/dev/null || true
rm -f "$STAGE/data/local/tmp/.net_fix.sum"

cat > "$STAGE/data/local/tmp/app_storage_loop.sh" <<'APPLOOP'
#!/system/bin/sh
# Watches for installs/removals, gives the new package its data dirs, and makes
# the launcher re-query so the app actually shows up.
last=""
up=0
while true; do
    sleep 10
    case "$(getprop sys.boot_completed)" in 1) ;; *) continue ;; esac
    # 0.5.18 (owner, A36: Nothing OS sluggish, "on Nothing Phone 3a it's smooth"): 217 of 242 guest apps ran
    # uncompiled (dexopt status verify): a guest's apps are compiled by the background dexopt job, which waits for
    # an idle phone on its charger, rare in a session, and compiles only apps with a usage profile (22 of 242);
    # the images' own precompiled code does not hold with OneOS's patched framework. Owner: "It should compile apps
    # fully for all OS'es and all devices": once per framework (a set update changes it), two minutes after boot,
    # every app is compiled fully (speed), in the background so the network fix below keeps its pace.
    up=$((up + 1))
    # 0.5.22 (owner, 11-18: "I dont need OneOS optimization step"; it slowed the phone down with no gain
    # he could see): off by default for every system. A guest file /data/oneos_dexopt.enable (the stage's
    # data/oneos_dexopt.enable) turns it back on.
    if [ $up -eq 12 ] && [ -f /data/oneos_dexopt.enable ]; then
        # Keyed on the boot class path's framework.jar only: the apps' compiled code depends on it, never on
        # services.jar (0.5.20: a services-only set update, the ColorOS fingerprint fix, started all 486 again).
        # An app whose code is still up to date is skipped by compile itself.
        key=$(cat /system/framework/framework.jar 2>/dev/null | md5sum | cut -d' ' -f1)
        # The 0.5.18-0.5.19 key (framework.jar and services.jar together) of a finished run counts as this one.
        okey=$(cat /system/framework/framework.jar /system/framework/services.jar 2>/dev/null | md5sum | cut -d' ' -f1)
        [ -n "$key" ] && [ "$(cat /data/oneos_dexopt.done 2>/dev/null)" = "$okey" ] && echo "$key" > /data/oneos_dexopt.done
        if [ -n "$key" ] && [ "$(cat /data/oneos_dexopt.done 2>/dev/null)" != "$key" ]; then
            # App by app, with its progress in a notification (owner: show that it is optimizing); the last one
            # says it is done and is swiped away (a shell notification cannot be withdrawn).
            # As the shell user: a notification root posts names the package "root" and the notification
            # service drops it ("Cannot fix notification ... NameNotFoundException: root"; A36 ColorOS and
            # Nothing OS, 0.5.19: the progress never showed).
            ( note() { if [ -x /data/oneos_bin/busybox ]; then /data/oneos_bin/busybox setuidgid 2000 cmd notification post -S bigtext -t "$1" oneos_dexopt "$2"; else cmd notification post -S bigtext -t "$1" oneos_dexopt "$2"; fi > /dev/null 2>&1; }
              pkgs=$(pm list packages 2>/dev/null | sed -n 's/^package://p')
              total=$(printf '%s\n' "$pkgs" | grep -c .)
              echo "$(date) dexopt: compiling all $total apps fully for this framework" >> /data/app_storage.log
              note "Optimizing apps for this system" "0 / $total · the phone may be warm and slower until it is done"
              i=0; : > /data/oneos_dexopt.log
              for p in $pkgs; do
                  i=$((i + 1))
                  cmd package compile -m speed "$p" >> /data/oneos_dexopt.log 2>&1
                  [ $((i % 5)) -eq 0 ] && note "Optimizing apps for this system" "$i / $total · the phone may be warm and slower until it is done"
              done
              echo "$key" > /data/oneos_dexopt.done
              note "Apps optimized ✓" "All $total apps are compiled for this system."
              echo "$(date) dexopt: done" >> /data/app_storage.log ) < /dev/null > /dev/null 2>&1 &
        fi
    fi
    # 0.5.63 (owner, A36 ColorOS 12-07: "now it's usable"): ColorOS's UI apps compiled, nothing else. 375 of the
    # guest's apps ran status=verify (no compiled code: the image's own odex does not hold with OneOS's patched
    # framework.jar), the launcher among them; "cmd package compile -m speed -f com.android.launcher" (43 s) made
    # home "about 50 % better". Not the full compile above (owner 11-18: off): only the apps of these folders and
    # the keyboard in use, once per framework.jar, a minute after boot. A guest file /data/oneos_dexopt_ui.disable
    # turns it off. 0.5.66 (owner: ColorOS's smoothness for Pixel 18 and the other AOSP systems): every guest, with
    # the AOSP UI apps' folders too (A36 PixelOS 17 12-10: the Pixel launcher and Settings ran status=verify; "cmd
    # package compile -m speed" made both speed).
    # 0.5.79 (owner, A36 One UI 9.5 beta 3 12-16: "laggy", "9.0 runs so smoothly on the other side"): One UI's own UI
    # apps were never in the list (453 of 470 apps status=verify, One UI Home among them; SystemUI only matched by its
    # folder name): One UI Home, Settings, AOD, Edge panel, the lock screen and the biometrics screens added, and the
    # mark is "ui3" so every phone compiles once more.
    # 0.5.77 (OriginOS on the A36, owner 12-14): OriginOS kept the panel at 60 Hz with its own setting at 120
    # (DisplayModeDirector's PRIORITY_DEFAULT_REFRESH_RATE vote 0-60 over OneOSDefaultRefresh.apk); the user's minimum
    # at the peak holds it there, as ColorOS's Auto-select at 120 does (PR #456). Not when the user picked 60 Hz in
    # OriginOS (vivo_screen_refresh_rate_mode 60). A guest file /data/oneos_refresh_min.disable turns it off.
    if [ $up -eq 6 ] && [ -f /system/framework/vivo-services.jar ] && [ ! -f /data/oneos_refresh_min.disable ]; then
        pk=$(settings get system peak_refresh_rate 2>/dev/null); vm=$(settings get global vivo_screen_refresh_rate_mode 2>/dev/null)
        case "$pk" in ''|null|60*|*[!0-9.]*) ;; *)
            [ "$vm" = 60 ] || { settings put system min_refresh_rate "$pk" 2>/dev/null &&
                echo "$(date) refresh: OriginOS held at $pk Hz (min_refresh_rate)" >> /data/app_storage.log; } ;;
        esac
    fi
    if [ $up -eq 6 ] && [ ! -f /data/oneos_dexopt_ui.disable ] &&
        [ ! -f /data/oneos_dexopt.enable ]; then
        # 0.5.76: the mark is "<framework.jar md5> ui2". 0.5.75 (S23 FE ColorOS, Zeydush R3361 14:05:18; F55
        # Harsh 12-12 18:46:53): the package manager had not answered yet, the list was empty, and the old mark
        # (md5 only) was written anyway, so the UI apps ran uncompiled for that framework ("laggy again, back
        # to how it was"). The new mark makes every phone marked that way compile once more; the list is asked
        # for up to 5 minutes, and the mark is written only after a run that compiled something.
        # 0.5.80 (owner, A36 One UI 9.5 test 5 12-17: "still stutters a bit"): an app's compiled code is made for one
        # boot image and dropped when it changes; after guest_start.sh's new boot image SystemUI, One UI Home and the
        # keyboard ran status=verify again with the framework.jar mark still current. The boot image (size and time
        # of boot.oat) is part of the mark now.
        uikey=$(cat /system/framework/framework.jar 2>/dev/null | md5sum | cut -d' ' -f1)
        [ -n "$uikey" ] && uikey="$uikey-$(ls -lnL /data/misc/apexdata/com.android.art/dalvik-cache/arm64/boot.oat 2>/dev/null | awk '{ print $5 "-" $6 $7 $8 }')"
        if [ -n "$uikey" ] && [ "$(cat /data/oneos_dexopt_ui.done 2>/dev/null)" != "$uikey ui3" ]; then
            ( n=0; uipkgs=""
              while [ $n -lt 30 ]; do
                  uipkgs=$(pm list packages -f 2>/dev/null | grep -E '/(OplusLauncher|SystemUI|ColorPanoramicSystemUI|Settings|WirelessSettings|OplusGestureUI|Aod|AssistantScreen|SmartSideBar|VariUIEngine|OplusSecurityKeyboard|KeKeThemeSpace|Wallpapers|SystemUIGoogle|SettingsGoogle|NexusLauncherRelease|Launcher3QuickStep|Launcher3|TrebuchetQuickStep|Trebuchet|Lawnchair|ParanoidLauncher|WallpaperPickerGoogleRelease|ThemePicker|BBKLauncher2|UpSlide|GlobalAnimation|VivoSmartMultiWindow|SystemUIPlugin|TouchWizHome_2017|SecSettings|SettingsMoto|AODService_v80|TaskEdgePanel_v3.2|DynamicLockscreen|BiometricSetting)/[^/=]*\.apk=' | sed 's/.*=//')
                  [ -n "$uipkgs" ] && break
                  n=$((n + 1)); sleep 10
              done
              ime=$(settings get secure default_input_method 2>/dev/null | cut -d/ -f1)
              if [ -z "$uipkgs" ]; then
                  echo "$(date) dexopt-ui: the package manager gave no UI apps in 5 minutes, next start tries again" >> /data/app_storage.log
              else
                  case "$ime" in ''|null) ;; *) uipkgs="$uipkgs $ime" ;; esac
                  echo "$(date) dexopt-ui: compiling the UI apps:" $uipkgs >> /data/app_storage.log
                  ok=0
                  # 0.5.77 (OriginOS on the A36, owner 12-14): the list came before ART Service did ("ART Service
                  # is not ready. Please try again later" for both apps, 0 compiled): each app is tried again for up
                  # to 5 minutes while ART says that. OriginOS's launcher and UI folders are in the list above too.
                  for p in $uipkgs; do
                      t=0
                      while :; do
                          r=$(cmd package compile -m speed "$p" 2>&1); echo "$p: $r" >> /data/oneos_dexopt_ui.log
                          case "$r" in *"ART Service is not ready"*) [ $t -lt 30 ] || break; t=$((t + 1)); sleep 10 ;; *) break ;; esac
                      done
                      case "$r" in *Success*) ok=$((ok + 1)) ;; esac
                  done
                  # A running app keeps the code it opened at its start: SystemUI, the home app and the keyboard in
                  # use, always running, are restarted once after their compile (a blink of the status bar), else they
                  # run uncompiled until the next start (A36 One UI 9.5 12-17: status=speed after "cmd package
                  # compile", the restart made the difference).
                  if [ $ok -gt 0 ]; then
                      home=$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1 | cut -d/ -f1)
                      for p in $ime $home com.android.systemui; do
                          case " $(echo $uipkgs) " in *" $p "*) ;; *) continue ;; esac
                          grep -q -s "^$p: Success" /data/oneos_dexopt_ui.log || continue
                          for pid in $(pidof "$p"); do
                              kill "$pid" 2>/dev/null && echo "$(date) dexopt-ui: restarted $p ($pid) to load its compiled code" >> /data/app_storage.log
                          done
                      done
                  fi
                  [ $ok -gt 0 ] && echo "$uikey ui3" > /data/oneos_dexopt_ui.done
                  echo "$(date) dexopt-ui: done ($ok compiled)" >> /data/app_storage.log
              fi ) < /dev/null > /dev/null 2>&1 &
        fi
    fi
    netout=$(/system/bin/sh /data/local/tmp/net_fix.sh 2>/dev/null)
    [ -n "$netout" ] && echo "$(date) $netout" >> /data/app_storage.log
    cur=$(md5sum /data/system/packages.list 2>/dev/null | cut -d' ' -f1)
    # 0.5.18: the sweep (a few processes per package) only when the package list changed, and every 5 minutes;
    # every 10 s it was about 6 % of a core all session (owner, A36: Nothing OS sluggish).
    # 0.5.56: every 30 minutes besides a change (owner, A36 Evolution X "laggy sometimes": a sweep forks about
    # 1,200 stat calls for 240 apps; the reinstall it repairs always changes the package list).
    sweeps=$(( ${sweeps:-0} + 1 )); out=''
    if [ "$cur" != "$last" ] || [ $sweeps -ge 180 ]; then
        sweeps=0
        out=$(/system/bin/sh /data/local/tmp/ensure_app_storage.sh 2>/dev/null)
    fi
    if [ -n "$last" ] && { [ "$cur" != "$last" ] || [ -n "$out" ]; }; then
        # A package appeared or went away. LauncherApps caches the app list, so
        # something installed from Aurora or Play Store is missing from both the
        # drawer and app search until the launcher re-queries. Restarting the
        # launcher forces that and does not touch whatever app is in front.
        am force-stop com.android.launcher3 2>/dev/null
        echo "$(date) package list changed -> launcher refreshed ${out:+($out)}" >> /data/app_storage.log
    elif [ -n "$out" ]; then
        echo "$(date) $out" >> /data/app_storage.log
    fi
    last=$cur
done
APPLOOP
chmod 755 "$STAGE/data/local/tmp/app_storage_loop.sh" 2>/dev/null || true

echo "=== 6. $(date +%T) Setting up /system/xbin/su (KernelSU Bridge) ==="
if ! mount | grep -q "$ROOTFS/system/xbin "; then
    if [ -f "$STAGE/data/oneos_root/enabled" ]; then
        $BB mount -t tmpfs tmpfs "$ROOTFS/system/xbin" || exit 3
    else
        $BB mount -t tmpfs tmpfs "$ROOTFS/system/xbin"
    fi
    # The guest's ksud copy (section 5d) when there is one: as su, its -M
    # (mount master) enters pid 1's namespace too, One UI's with the plain copy.
    if [ -f "$STAGE/data/oneos_root/enabled" ]; then
        # The isolated broker is the guest's su. A host provider can expose su
        # virtually through its kernel, leaving no regular host file to copy.
        SU_SRC="$STAGE/guest_root"
    else
        SU_SRC="$STAGE/data/oneos_ksu/ksud.guest"
        [ -f "$SU_SRC" ] || SU_SRC="/data/adb/ksud"
        [ -f "$SU_SRC" ] || SU_SRC=$(which su 2>/dev/null)
        [ -f "$SU_SRC" ] || SU_SRC=$(find /data/adb /system/bin -name su 2>/dev/null | head -n 1)
    fi
    if [ -f "$STAGE/data/oneos_root/enabled" ]; then
        cp "$SU_SRC" "$ROOTFS/system/xbin/su" && chmod 755 "$ROOTFS/system/xbin/su" || exit 3
        [ -x "$ROOTFS/system/xbin/su" ] || exit 3
    else
        [ -f "$SU_SRC" ] && cp "$SU_SRC" "$ROOTFS/system/xbin/su" && chmod 755 "$ROOTFS/system/xbin/su"
    fi
fi

# Bring apps from inside the guest (0.5.07, owner: "bring apps inside the OneOS
# guest app ... see our OneUi's app list"). The OneOS app on One UI leaves a
# catalog of One UI's user apps (root verb bring-catalog: names and icons only);
# the guest's OneOS app shows it and asks for one by creating an empty file named
# after the package in /data/oneos_bring_requests, a folder only that app can
# write to (its uid, once the guest's package list names it). This watcher, on
# One UI's side and as root, takes each request: the root verb bring-add copies
# the app and its One UI data exactly as bring-collect does before a switch, then
# the guest's restore script installs it (as the UI Activator runs it), and
# <pkg>.status says copying, installing, done or failed: <reason>. One UI's data
# is only read. It ends itself when the guest's root filesystem is unmounted (the
# return). ONEOS_GUEST_BRING_REQUESTS=0 leaves it off.
BRQ="$STAGE/data/oneos_bring_requests"
if [ "${ONEOS_GUEST_BRING_REQUESTS:-1}" = 1 ] && [ -f "$STAGE/data/oneos_bring_catalog/catalog.tsv" ] && [ -f "$STAGE/bin/oneos_root.sh" ]; then
    if [ -L "$BRQ" ] || { [ -e "$BRQ" ] && [ ! -d "$BRQ" ]; }; then
        echo "!!! Bring apps from the guest: $BRQ is not a folder; off"
    else
        mkdir -p "$BRQ" && chown 0:0 "$BRQ" && chmod 0700 "$BRQ"
        rm -f "$BRQ"/*.status "$BRQ"/.watch.pid
        cat > "$STAGE/bring_watch.sh" <<'BWEOF'
#!/system/bin/sh
# OneOS: Bring apps requests from the guest (guest_prepare.sh writes and starts this).
STAGE=$1; BB=$2
BRQ="$STAGE/data/oneos_bring_requests"; LOG="$STAGE/bring_watch.log"
GAPP=com.fahadali.oneos.guest
echo $$ > "$BRQ/.watch.pid"
say() { echo "$(date +%T) $*" >> "$LOG"; }
alive() { grep -q " $STAGE/rootfs " /proc/mounts; }
is_package() {
    case "$1" in ''|.*|*.|*[!A-Za-z0-9._]*|*..*) return 1 ;; esac
    case "$1" in *.*) return 0 ;; *) return 1 ;; esac
}
status() { echo "$2" > "$BRQ/.$1.status.new" && chmod 0644 "$BRQ/.$1.status.new" && mv -f "$BRQ/.$1.status.new" "$BRQ/$1.status"; }
owned=""
say "watching $BRQ"
while alive; do
    # The folder becomes the guest app's once its uid is known (the guest's package list).
    if [ -z "$owned" ]; then
        uid=$(awk -v p="$GAPP" '$1 == p { print $2 }' "$STAGE/data/system/packages.list" 2>/dev/null)
        case "$uid" in ''|*[!0-9]*) ;; *)
            [ "$uid" -ge 10000 ] && chown "$uid:$uid" "$BRQ" && chmod 0700 "$BRQ" && owned=$uid && say "requests folder: the guest app's (uid $uid)" ;;
        esac
    fi
    for f in "$BRQ"/*; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        pkg=${f##*/}
        case "$pkg" in *.status) continue ;; esac
        rm -f "$f"
        is_package "$pkg" || { say "ignored request '$pkg'"; continue; }
        say "$pkg: requested in the guest"
        status "$pkg" copying
        out=$(/system/bin/sh "$STAGE/bin/oneos_root.sh" bring-add "$pkg" 2>&1); rc=$?
        echo "$out" | tail -n 5 | sed "s/^/  $pkg: /" >> "$LOG"
        if [ $rc != 0 ]; then
            why=$(echo "$out" | grep -E 'REFUSED|ERROR|refuse' | tail -n 1 | sed 's/^@@[A-Z]* //' | cut -c1-160)
            status "$pkg" "failed: ${why:-the copy did not finish}"
            continue
        fi
        status "$pkg" installing
        SPID=$(pidof system_server | tr ' ' '\n' | while read -r p; do [ -f "/proc/$p/root/data/oneos_genv.sh" ] && { echo "$p"; break; }; done)
        if [ -z "$SPID" ]; then status "$pkg" "failed: the system is not running"; continue; fi
        "$BB" nsenter -t "$SPID" -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_bring_restore.sh </dev/null >/dev/null 2>&1
        stamp=$(head -n 1 "$STAGE/data/oneos_bring/$pkg/stamp" 2>/dev/null)
        if [ -n "$stamp" ] && [ "$(head -n 1 "$STAGE/data/oneos_bring/$pkg/applied" 2>/dev/null)" = "$stamp" ]; then
            status "$pkg" done; say "$pkg: ready in the guest"
        else
            why=$(head -n 1 "$STAGE/data/oneos_bring/$pkg/failed" 2>/dev/null | cut -d' ' -f2- | cut -c1-160)
            status "$pkg" "failed: ${why:-not installed (oneos_bring.log in the guest)}"
        fi
    done
    sleep 2
done
say "the system closed; done"
rm -f "$BRQ/.watch.pid"
BWEOF
        chmod 0700 "$STAGE/bring_watch.sh"
        ( setsid /system/bin/sh "$STAGE/bring_watch.sh" "$STAGE" "$BB" </dev/null >/dev/null 2>&1 & )
        echo "Bring apps from the guest: requests watched in /data/oneos_bring_requests (bring_watch.log)"
    fi
fi

# Share logs from inside the guest (12-20, docs/guest-live-spec.md): guest_agent.sh, a staged script (checked
# with the others at every start, so a OneOS fix can change it), started here like the Bring apps watcher: as
# root in init's mount namespace, so it outlives the guest's soft restarts and holds none of its mounts, and it
# ends itself at the return. Its folders, all root's now: /data/oneos_guest_agent for the guest OneOS app's
# requests (0700; the agent gives it to that app once the guest's package list names its uid),
# /data/oneos_bootui/agent for its answers (0755) and /data/oneos_live (0700) for live fixes later. Its work
# folder, where a zip is made and given to the app before it leaves, is the stage's tmp/guest_agent (0700),
# never in the guest's view: the guest's /data is system's 0771 with no sticky bit, so a guest system process
# could rename a folder there and put a link in its place while root works in it. oneos_switch.sh emptied them
# before this session. ONEOS_GUEST_AGENT=0 leaves it off.
GA_Q="$STAGE/data/oneos_guest_agent"; GA_S="$STAGE/data/oneos_bootui/agent"; GA_L="$STAGE/data/oneos_live"
GA_T="$STAGE/tmp/guest_agent"
if [ "${ONEOS_GUEST_AGENT:-1}" = 1 ] && [ "${ONEOS_GUEST_APP:-1}" = 1 ] && [ -f "$STAGE/guest_agent.sh" ] && [ ! -L "$STAGE/guest_agent.sh" ]; then
    GA_BAD=""
    for d in "$GA_Q" "$STAGE/data/oneos_bootui" "$GA_S" "$GA_L" "$GA_T"; do
        if [ -L "$d" ] || { [ -e "$d" ] && [ ! -d "$d" ]; }; then GA_BAD="$GA_BAD ${d#"$STAGE"/}"; fi
    done
    if [ -n "$GA_BAD" ]; then
        echo "!!! In-guest agent: not folders:$GA_BAD; off"
    elif mkdir -p "$GA_Q" "$GA_S" "$GA_L" "$GA_T" && chown 0:0 "$GA_Q" "$GA_S" "$GA_L" "$GA_T" &&
         chmod 0700 "$GA_Q" "$GA_L" "$GA_T" && chmod 0755 "$GA_S"; then
        ( setsid /system/bin/sh "$STAGE/guest_agent.sh" "$STAGE" "$BB" </dev/null >/dev/null 2>&1 & )
        echo "In-guest agent: Share logs requests watched in /data/oneos_guest_agent (guest_agent.log)"
    else
        echo "!!! In-guest agent: could not make its folders; off"
    fi
fi

echo "=== 7. $(date +%T) Setting up Fresh APEX tmpfs ==="
# Clean any stale submounts and ensure a clean, writable tmpfs
for m in $(cat /proc/mounts 2>/dev/null | grep "$ROOTFS/apex" | awk '{print $2}' | sort -r); do
    $BB umount -l "$m" 2>/dev/null || true
done
$BB umount -l "$ROOTFS/apex" 2>/dev/null || true
$BB mount -t tmpfs tmpfs "$ROOTFS/apex"

# NOTE: the list is only a hint; apexd (host daemon) owns the preinstalled set
# and PMS parses the paths it reports. That is why the host's apex directories
# are bound into this rootfs (see the /system_ext/apex and /system/apex binds):
# every path in this list must resolve after the pivot.
if [ -f "$STAGE/clean_apex_info_list.xml" ]; then
    cp "$STAGE/clean_apex_info_list.xml" "$ROOTFS/apex/apex-info-list.xml"
else
    cp -a /apex/apex-info-list.xml "$ROOTFS/apex/" 2>/dev/null || true
fi
chmod 644 "$ROOTFS/apex/apex-info-list.xml" 2>/dev/null || true

echo "=== 8. $(date +%T) Direct Mounting Extracted APEX Payloads ==="
rm -f "$STAGE/payload_loops"
mount_payload() {
    NAME="$1"
    TARGET="$2"
    IMG="$STAGE/${NAME}_payload.img"
    DEST="$ROOTFS/apex/$TARGET"
    # OneOS: from the app, only the payloads it staged and files.sha256 lists.
    # Extracting one here would leave an unlisted *_payload.img that the next
    # preflight refuses (and nothing checks what it extracted).
    # The module under OPPO's (AOSP) file names or Google's mainline ones
    # (global and Pixel images; same com.android.<name> inside), as in
    # scripts/make-overlays.sh. The compressed layouts carry original_apex.
    SRC=""
    for f in com.android.${NAME}.apex com.android.${NAME}.capex com.google.android.${NAME}.apex \
             com.google.android.${NAME}_compressed.apex com.google.android.${NAME}_tplus_compressed.apex; do
        [ -f "$ROOTFS/system/apex/$f" ] && { SRC="$ROOTFS/system/apex/$f"; break; }
    done
    # The cell broadcast service shares android.uid.networkstack with
    # tethering (always One UI's Google-signed module, see the list below) and
    # NetworkStack (One UI's NetworkStackGoogle, after section 9). A module built from source
    # (com.android.cellbroadcast.*: Infinity-X) is signed with the build's own
    # networkstack key, so system_server died in its first package scan (S25
    # Ultra session 26ea59af: "Signature mismatch on system package
    # com.android.cellbroadcastservice for shared user android.uid.networkstack").
    # The guest keeps One UI's module then, staged or not; Google's own (Pixel,
    # the X9U IN) is mounted as before.
    if [ "$NAME" = cellbroadcast ]; then
        case "$SRC" in
            */com.android.cellbroadcast.apex|*/com.android.cellbroadcast.capex)
                echo "cellbroadcast: the image's ${SRC##*/} is built from source, not Google's; One UI's module stays (android.uid.networkstack has one signer)"
                return 0 ;;
        esac
    fi
    if [ ! -f "$IMG" ] && [ "${ONEOS_APP:-0}" = 1 ]; then
        if [ -n "$SRC" ]; then
            echo "ERROR: the image has ${SRC##*/} but no ${NAME}_payload.img was staged; not starting the guest"
            exit 3
        fi
        return 0
    fi
    if [ ! -f "$IMG" ] && [ -n "$SRC" ]; then
        if $BB unzip -l "$SRC" 2>/dev/null | grep -q ' original_apex$'; then
            $BB unzip -p "$SRC" original_apex > "$STAGE/temp_${NAME}.apex" 2>/dev/null
            $BB unzip -p "$STAGE/temp_${NAME}.apex" apex_payload.img > "$IMG" 2>/dev/null
            rm -f "$STAGE/temp_${NAME}.apex"
        else
            $BB unzip -p "$SRC" apex_payload.img > "$IMG" 2>/dev/null
        fi
    fi
    [ -f "$IMG" ] || return 0
    if mount | grep "$DEST " | grep -q "/dev/block/dm-"; then
        $BB umount -l "$DEST" 2>/dev/null || true
        for vdir in "$ROOTFS/apex/${TARGET}"@*; do
       [ -d "$vdir" ] && $BB umount -l "$vdir" 2>/dev/null || true
        done
    fi
    if mount | grep "$DEST " | grep -q "/dev/block/loop"; then
        echo "$NAME already mounted on loop at $DEST"
        return 0
    fi
    mkdir -p "$DEST"
    $BB umount -l "$DEST" 2>/dev/null || true
    LOOP=$($BB losetup -f)
    # Read-only like system.raw: an ext4 payload mounted ro could still have
    # its journal replayed into the staged file (files.sha256).
    $BB losetup -r "$LOOP" "$IMG"
    # ColorOS ships erofs payloads; OneLineage assumed ext4.
    FSTYPE=ext4
    [ "$(od -An -tx4 -j1024 -N4 "$IMG" 2>/dev/null | tr -d ' ')" = "e0f5e1e2" ] && FSTYPE=erofs
    if ! $BB mount -t "$FSTYPE" -o ro "$LOOP" "$DEST"; then
        echo "!!! could not mount $NAME ($FSTYPE) from $IMG"
        $BB losetup -d "$LOOP" 2>/dev/null
        return 0
    fi
    echo "Direct mounted $NAME ($FSTYPE) on $LOOP -> $DEST"
    echo "$TARGET $LOOP $FSTYPE" >> "$STAGE/payload_loops"
    for vdir in "$ROOTFS/apex/${TARGET}"@*; do
        if [ -d "$vdir" ]; then
       $BB umount -l "$vdir" 2>/dev/null || true
       $BB mount -t "$FSTYPE" -o ro "$LOOP" "$vdir"
       echo "Direct mounted $NAME on $LOOP -> $vdir"
        fi
    done
}

mount_payload "art" "com.android.art"
mount_payload "i18n" "com.android.i18n"
mount_payload "runtime" "com.android.runtime"
mount_payload "sdkext" "com.android.sdkext"
mount_payload "nfcservices" "com.android.nfcservices"
# OneOS: tethering stays the HOST's module. Its BPF programs and maps were
# loaded at boot by the host's bpfloader for that module version; ColorOS's own
# connectivity module expects maps the host never pinned
# (map_netd_uid_permission_map and 7 more) and NetworkStatsService died on
# "Cannot open uid permission map". The rest of the networkstack shared-user
# group follows below.
mount_payload "crashrecovery" "com.android.crashrecovery"
mount_payload "cellbroadcast" "com.android.cellbroadcast"
mount_payload "extservices" "com.android.extservices"
mount_payload "permission" "com.android.permission"
mount_payload "wifi" "com.android.wifi"
mount_payload "appsearch" "com.android.appsearch"
mount_payload "mediaprovider" "com.android.mediaprovider"
mount_payload "adservices" "com.android.adservices"
mount_payload "rkpd" "com.android.rkpd"
mount_payload "healthfitness" "com.android.healthfitness"
mount_payload "ondevicepersonalization" "com.android.ondevicepersonalization"
mount_payload "configinfrastructure" "com.android.configinfrastructure"
mount_payload "bt" "com.android.bt"
mount_payload "btservices" "com.android.btservices"
# The image's own copies of modules One UI's build cannot serve it, only when
# make-overlays.sh staged them (Pixel: android.telecom lives in telephonycore;
# conscrypt and profiling match its ART and framework). Never extracted here.
# One UI 9.5 on One UI 9.0: npumanager and webapp, which One UI 9.0 has no module for (make-overlays.sh).
for m in telephonycore conscrypt profiling npumanager webapp; do
    [ -f "$STAGE/${m}_payload.img" ] && mount_payload "$m" "com.android.$m"
done
# Motorola's own modules (Hello UI: com.motorola.enterprise, com.motorola.motosecure), staged by make-overlays.sh as
# motorola.<name>_payload.img. Their framework-moto-*.jar are on Moto's boot class path, and Moto's framework registers
# their managers in SystemServiceRegistry (android.app.MotoServicesInitializer: MotoSecurityManager): without them the
# guest zygote died preloading it (A36 12-20, NoClassDefFoundError "Class not found using the boot class loader").
for p in "$STAGE"/motorola.*_payload.img; do
    [ -f "$p" ] || continue
    m=${p##*/}; m=${m%_payload.img}; m=${m#motorola.}
    case "$m" in *[!a-z0-9._]*|"") continue ;; esac
    mount_payload "motorola.$m" "com.motorola.$m" && echo "Motorola module: com.motorola.$m (the image's own)"
done
# Experimental One UI 9.5 on One UI 8 (A17_ON_A16, set oneui95-a16): One UI 8's modules are Android 16
# builds, and the image's Android 17 platform needs their newer APIs. The S22 (SM-S901B, 0827ba2a): the
# guest zygote died preloading libandroid.so ("cannot locate symbol AConnectivityNative_getNetworkBlockedReason",
# One UI 8's tethering). So the image's own, tethering among them against the rule above (its BPF maps are
# One UI's loader's: the experiment). oneui8test4 (bff57950): the zygote then died in SystemServiceRegistry's
# static block, the image's framework calling UprobestatsFrameworkInitializer, which only the image's
# uprobestats module puts on the boot class path (its statsd also needs that module's
# libuprobestats_client.so). So uprobestats too, and Samsung's own system modules of the image
# (samsung.<name>_payload.img on com.samsung.android.<name>): lifeguard and shell put One UI's jars on the
# boot and system server class paths, imagecodec, spqr and the media ones are native libraries built against
# the image's system. One UI's adbd, virt (its initializer runs on One UI 8's; no hypervisor) and VNDK stay.
# oneui8test5: tethering is One UI's again, by the rule above. With the image's, system_server died creating
# NetworkStatsService on both S22s (21540664, efae874f: "Cannot open ingress discard map", nativeBpfFdGet
# ValueSize): One UI 8's module loaded the BPF maps at boot and One UI's netd runs on them, and the image's
# Android 17 train reads another layout (its ingress discard value is one interface, not two). Only the image's
# libcom.android.tethering.connectivity_native.so goes over One UI's in the guest's view (the set's
# tethering_connectivity_native_a17.so): the image's libandroid.so needs AConnectivityNative_getNetworkBlockedReason,
# which One UI 8's library does not have (0827ba2a). Private first, as for the hidden apps below: these binds
# are still shared peers of One UI's /apex, and a file bound inside one would reach One UI's own module.
if [ "$A17_ON_A16" = 1 ]; then
    A16M=""
    for m in os.statsd media media.swcodec resolv ipsec uwb devicelock scheduling neuralnetworks tzdata uprobestats; do
        [ -f "$STAGE/${m}_payload.img" ] && mount_payload "$m" "com.android.$m" && A16M="$A16M $m"
    done
    for m in lifeguard shell media.imagecodec.system spqr media.extractor media.swcodec.system mediacontextanalyzer; do
        [ -f "$STAGE/samsung.${m}_payload.img" ] && mount_payload "samsung.$m" "com.samsung.android.$m" && A16M="$A16M samsung.$m"
    done
    echo "Experimental One UI 9.5 on One UI 8: the image's own modules:${A16M:- none staged} (and conscrypt, profiling above when staged)"
fi
# 0.5.73: HyperOS 4 Global's libutils.so (Looper::pollInnerNs) waits with epoll_pwait2, a Linux 5.11 call. On the
# S22s' 5.10 kernel it fails ENOSYS, so the guest's loopers never woke for input (R3104, S22 Ultra: the setup
# wizard froze, touch dead) and system_server's RenderThread aborted ("Looper POLL_ERROR!"). On a kernel older
# than 5.11 the call goes through a 72-byte shim to epoll_wait (timeout in ms, rounded up; negative = forever).
# The image's own file, hash-pinned before and after. ONEOS_GUEST_PWAIT2_SHIM=0: off.
LUJ="$ROOTFS/system/lib64/libutils.so"
LUJ_OLD=6bc35b75712c4fd262dd4fa2c297de532ad5f0ef0d7ecd3f5f3fa479abdbba57
LUJ_NEW=235ba1d67fc61d13968db77ae17f88025732b49c6091adfddee2dfcca82079d8
kv=$(uname -r | $BB awk -F. '{ printf "%d", $1 * 100 + $2 }')
if [ "${ONEOS_GUEST_PWAIT2_SHIM:-1}" = 1 ] && [ "${kv:-999}" -lt 511 ] && [ -f "$LUJ" ] && [ ! -L "$LUJ" ] &&
   [ "$($BB sha256sum "$LUJ" 2>/dev/null | $BB cut -c1-64)" = "$LUJ_OLD" ]; then
    LUP="$STAGE/libutils_pwait2_shim.so"
    if [ "$($BB sha256sum "$LUP" 2>/dev/null | $BB cut -c1-64)" != "$LUJ_NEW" ]; then
        cp -f "$LUJ" "$LUP.tmp" &&
            $BB printf '\230' | $BB dd of="$LUP.tmp" bs=1 seek=208 count=1 conv=notrunc 2>/dev/null &&
            $BB printf '\230' | $BB dd of="$LUP.tmp" bs=1 seek=216 count=1 conv=notrunc 2>/dev/null &&
            $BB printf '\333' | $BB dd of="$LUP.tmp" bs=1 seek=119012 count=1 conv=notrunc 2>/dev/null &&
            $BB printf '\151\050\100\251\351\001\370\267\013\175\200\322\051\175\013\233\353\107\210\322\353\001\240\362\112\001\013\213\013\110\210\322\353\001\240\362\112\011\313\232\051\001\012\213\353\173\100\262\077\001\013\353\051\321\213\232\343\003\011\052\103\377\377\027\003\000\200\022\101\377\377\027' |
                $BB dd of="$LUP.tmp" bs=1 seek=138320 count=72 conv=notrunc 2>/dev/null &&
            [ "$($BB sha256sum "$LUP.tmp" 2>/dev/null | $BB cut -c1-64)" = "$LUJ_NEW" ] && mv -f "$LUP.tmp" "$LUP" ||
            { rm -f "$LUP.tmp"; echo "!!! epoll_pwait2 shim: not made (hash after the change did not match); the image's libutils.so stays"; }
    fi
    if [ "$($BB sha256sum "$LUP" 2>/dev/null | $BB cut -c1-64)" = "$LUJ_NEW" ]; then
        chmod 644 "$LUP"
        $BB chcon u:object_r:system_lib_file:s0 "$LUP" 2>/dev/null || true
        $BB mount --bind "$LUP" "$LUJ" && echo "Bound libutils_pwait2_shim.so -> $LUJ (kernel $(uname -r | cut -d- -f1) has no epoll_pwait2: HyperOS's loopers wait with epoll_wait)"
    fi
fi
# A preview image (the Android 18 Developer Preview, codename DEV, SDK 37.2 on One UI 9's 37.0): its framework's
# statsd calls are newer than One UI's module (A36 third run 12-05: system_server died loading libstatshidl.so,
# "cannot locate symbol AStatsEvent_setTimestampNanos"), so the image's own statsd and uprobestats (statsd needs
# that module's libuprobestats_client.so), when the set stages them, as for One UI 9.5 on One UI 8 above.
PV_CODE=$(sed -n 's/^ro.build.version.codename=//p' "$ROOTFS/system/build.prop" 2>/dev/null | tail -n 1)
if [ "$A17_ON_A16" != 1 ] && [ -n "$PV_CODE" ] && [ "$PV_CODE" != REL ]; then
    PVM=""
    for m in os.statsd uprobestats; do
        [ -f "$STAGE/${m}_payload.img" ] && mount_payload "$m" "com.android.$m" && PVM="$PVM $m"
    done
    echo "Preview image ($PV_CODE): the image's own modules:${PVM:- none staged}"
fi
# A preview image's libnetd_client speaks a newer fwmark protocol than One UI's netd (FwmarkClient::send(int, CmdId,
# ...) against One UI's send(FwmarkCommand*, int, FwmarkConnectInfo*)): netd could not read its requests and every
# marked socket failed with EBADMSG (A36 12-05: DhcpClient "connect failed: EBADMSG" right after each ACK, Wi-Fi lost
# in a second, saved networks disabled as no internet). One UI's own, which only needs libc, libc++, libm and libdl,
# is bound over it. On One UI 8 too (A17_ON_A16, set pixel18-a16; 0.5.62-p18oneui8test4 on the S22s, 7c4f5125 and
# cf1c0681): the data call came up, but every connect and the network's probes failed with EBADMSG, and DNS answered
# ENONET (its ADDRCONFIG check marks a socket too). ONEOS_GUEST_HOST_NETD_CLIENT=0 keeps the image's.
if [ -n "$PV_CODE" ] && [ "$PV_CODE" != REL ] && [ "${ONEOS_GUEST_HOST_NETD_CLIENT:-1}" = 1 ]; then
    for lib in lib64 lib; do
        [ -f "/system/$lib/libnetd_client.so" ] && [ -f "$ROOTFS/system/$lib/libnetd_client.so" ] || continue
        $BB mount --bind "/system/$lib/libnetd_client.so" "$ROOTFS/system/$lib/libnetd_client.so" &&
            echo "Preview image: One UI's $lib/libnetd_client.so (its netd's fwmark protocol)"
    done
fi
# One UI 9.5 on One UI 9: Samsung's shell module of the image, when the set stages it. One UI 9's puts its
# service-samsung-shell.jar on the guest's system server class path, and beta 2 (S948BXXU6ZZKU) moved a call it
# makes: its preload controller called IActivityManager.preloadBoosterAppsFromIpm, which beta 2 only has on
# ActivityManagerInternal, and the guest's system_server died a minute in (F8U 12-02: NoSuchMethodError in
# com.android.server.ipm.auf.IpmAufPreloadController). Mounted before One UI's modules are bound, so the guest
# keeps it (APEX_MOUNTED below).
if [ "$A17_ON_A16" != 1 ] && [ "$ONEUI95_IMAGE" = 1 ] && [ -f "$STAGE/samsung.shell_payload.img" ]; then
    mount_payload "samsung.shell" "com.samsung.android.shell" &&
        echo "One UI 9.5: the image's Samsung shell module (samsung.shell_payload.img)"
fi
# One UI guests: One UI's carrier configuration (/optics, the phone's own partition: carriers/single/<country>/conf,
# customer_carrier_feature.json, cscfeature.xml) bound read-only over the image's empty /optics. Without it the guest's
# phone process and SystemUI re-read their carrier features about 7 times a second for the whole session (A36 One UI
# 9.5 12-03: FeatureUtil "files does not exist from /optics/configs/carriers/single/KSA/...", SemCarrierFeature
# "update default carrier features" 4413 times; lag, heat, 1 % battery every 2 minutes). Live: one reload in 30 s.
# ONEOS_GUEST_OPTICS=0 leaves the image's.
if [ "${ONEOS_GUEST_OPTICS:-1}" = 1 ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null &&
   [ -d /optics/configs ] && [ -d "$ROOTFS/optics" ] && [ ! -L "$ROOTFS/optics" ] &&
   [ -z "$(ls -A "$ROOTFS/optics" 2>/dev/null)" ]; then
    # One UI mounts /optics read-only itself; the extra read-only remount is only belt and braces.
    if $BB mount --bind /optics "$ROOTFS/optics"; then
        $BB mount -o remount,bind,ro "$ROOTFS/optics" 2>/dev/null
        # A slave of One UI's /optics (shared): One UI's changes still reach the guest, but a mount made under the
        # guest's copy (the CSC features' cscfeature.xml below) no longer propagates back into One UI's own /optics
        # (0.5.77, S22 and A56 12-17: "the setup mounted over One UI's own partitions: /optics/.../cscfeature.xml").
        $BB mount --make-rslave "$ROOTFS/optics" 2>/dev/null
        echo "One UI guest: One UI's carrier configuration (/optics) bound"
    else
        echo "!!! One UI guest: One UI's carrier configuration (/optics) could not be bound"
    fi
fi
# One UI 9.5 guests: Samsung's subject cut-out (libdvs.camera.samsung.so: Wallpaper & style's suggested wallpapers,
# the lock screen's live effect, Gallery's clipper) with a guard in DVS::refine_mask. 9.5 adds a refiner model whose
# SNAP session does not open on an older vendor (S22/S22+ One UI 8: "Snap wrapper snapExecute skipped"); the code then
# read the refiner's empty output (SIGSEGV, fault addr 0x8, refine_mask+1720) every time Wallpaper & style opened
# (R3938). The phone's own One UI 8 library (test 18) stopped the crash but lacks 9.5's getSegmentInfoJni, so the
# live effect then failed ("Generate 3D model buffer is failed", R3942). Now the image's library, copied, with 88 bytes
# at refine_mask+0x684 (file offset 0x27228; the timing and shape logs it replaces): an empty refiner output leaves
# refine_mask by its own "not refined" exit (returns 0, its locals cleaned up as on its low-confidence path), and the
# caller then keeps the coarse mask (get_segmentation_mask_unified: refined && data, else the unrefined one). With a
# working refiner nothing changes. Only for the beta 3 library (sha256 2a2833b6) and only if the result is the
# expected file (dbb958dd). ONEOS_GUEST_DVS_GUARD=0 keeps the image's as it is.
# 12-21 (R3977, S22 Ultra: the vendor has no dis_refiner_cnn.dlc): the first guard (549a101d) fired but its exit
# skipped the store to [sp+0x30] that the not-refined exit compares the empty Mat's step.p with (stock 0x2b2e0), so
# 0x2c19c fastFree'd a stack address ("Pointer tag ... truncated", SIGABRT at refine_mask+5624). Now it also tests the
# SNAP wrapper's own flags (x20 bytes +0 dlopen, +1 session, as SRIBSnapWrapper::ExecuteSNAP does), outputs[0].data
# non-null, and stores step.buf to [sp+0x30] before the exit. Checked statically by two disassemblies; live on an S22.
DVS_LIB=/system/lib64/libdvs.camera.samsung.so
DVS_COPY="$STAGE/oneos-libdvs.camera.samsung.so"
rm -f "$DVS_COPY"
if [ "${ONEOS_GUEST_DVS_GUARD:-1}" = 1 ] && [ -f "$ROOTFS$DVS_LIB" ] && [ ! -L "$ROOTFS$DVS_LIB" ] &&
   [ "$($BB sha256sum "$ROOTFS$DVS_LIB" | cut -d' ' -f1)" = 2a2833b616eabb0188a07087bab82bb77c5f3697c4974eec42d6622c3f7d13fe ]; then
    if cp "$ROOTFS$DVS_LIB" "$DVS_COPY" &&
       $BB printf '\210\002\100\071\211\006\100\071\352\043\102\371\250\000\000\064\211\000\000\064\152\000\000\264\112\001\100\371\352\001\000\265\351\303\021\221\350\137\250\122\050\175\000\051\077\375\000\251\077\375\001\251\077\375\002\251\077\035\000\371\052\041\000\221\053\101\001\221\052\055\004\251\077\175\005\251\353\033\000\371\363\003\037\052\255\003\000\024' | $BB dd of="$DVS_COPY" bs=1 seek=160296 conv=notrunc 2>/dev/null &&
       [ "$($BB sha256sum "$DVS_COPY" | cut -d' ' -f1)" = dbb958ddb10fd3c937f501238bd0a976e90384578b2bb207cbf178b73abd22ae ] &&
       chmod 644 "$DVS_COPY" && $BB chcon u:object_r:system_lib_file:s0 "$DVS_COPY" &&
       $BB mount --bind "$DVS_COPY" "$ROOTFS$DVS_LIB"; then
        $BB mount -o remount,bind,ro "$DVS_COPY" "$ROOTFS$DVS_LIB" 2>/dev/null || true
        echo "One UI 9.5: subject cut-out library with the refiner guard (an empty refiner output keeps the coarse mask)"
    else
        rm -f "$DVS_COPY"
        echo "!!! One UI 9.5: the refiner guard for libdvs.camera.samsung.so could not be applied; the image's as it is"
    fi
fi
# One UI guests: CSC features other countries' CSCs have, in the guest's copy of the phone's own CSC (owner 12-17: "gather
# all the CSC features that can be enabled and add them under flags"). The phone's cscfeature.xml (mdc.system.path,
# gzip'd and scrambled by Samsung) goes through OneOSCsc.dex (switcher/patches/OneOSCsc.java): each feature set or
# added, written back the same way, and bound over the file in the guest's /optics only; One UI keeps its own. The
# values are the CSCs' own, tested live on the A36 (KSA, One UI 9.5 beta 3, 12-17), one app flag each:
# - ONEOS_GUEST_CSC_RECORDING: call recording, THL's RecordingAllowed (no announcement to the other side; INS adds a
#   disclaimer, others hide it).
# - ONEOS_GUEST_CSC_SCAM: Google's Scam detection (google_scam). Google's call service also checks the country:
#   guest_props.sh gives it INS/India where the phone's country is not one Google takes (patches/guest_csc_spoof.py).
# - ONEOS_GUEST_CSC_LIVE_TRANSLATE / ONEOS_GUEST_CSC_TEXT_CALL: Live Translate and Bixby text call in the Phone app
#   (XAA's/EUX's operator styles).
# - ONEOS_GUEST_CSC_MSG_CATEGORIES: Samsung Messages' suggested categories.
CSC_SYS=$(getprop mdc.system.path)
CSC_HOST="$CSC_SYS/cscfeature.xml"
CSC_OUT="$STAGE/data/oneos_cscfeature.xml"
rm -f "$CSC_OUT"
# One word per feature (no value has a space).
CSC_ARGS=""
[ "${ONEOS_GUEST_CSC_RECORDING:-1}" = 1 ] && CSC_ARGS="$CSC_ARGS CscFeature_VoiceCall_ConfigRecording=RecordingAllowed"
[ "${ONEOS_GUEST_CSC_SCAM:-1}" = 1 ] && CSC_ARGS="$CSC_ARGS CscFeature_VoiceCall_ConfigScamDetectionSolution=google_scam,en-US"
[ "${ONEOS_GUEST_CSC_LIVE_TRANSLATE:-1}" = 1 ] &&
    CSC_ARGS="$CSC_ARGS CscFeature_VoiceCall_ConfigOpStyleForLiveTranslate=true,en-US,de-DE,default_on"
[ "${ONEOS_GUEST_CSC_TEXT_CALL:-1}" = 1 ] &&
    CSC_ARGS="$CSC_ARGS CscFeature_VoiceCall_ConfigOpStyleForBixbyTextCall=true,en-US,default_on,consent_com,true"
[ "${ONEOS_GUEST_CSC_MSG_CATEGORIES:-1}" = 1 ] && CSC_ARGS="$CSC_ARGS CscFeature_Message_SupportSuggestedCategory=TRUE"
if [ -n "$CSC_ARGS" ] && [ -n "$CSC_SYS" ] && [ -f "$CSC_HOST" ] && [ -f "$ROOTFS$CSC_HOST" ] && [ -f "$STAGE/OneOSCsc.dex" ] &&
   grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    if CSC_LOG=$(CLASSPATH="$STAGE/OneOSCsc.dex" app_process /system/bin OneOSCsc "$CSC_HOST" "$CSC_OUT" $CSC_ARGS 2>&1) &&
       [ -s "$CSC_OUT" ]; then
        chown 0:0 "$CSC_OUT"; chmod 644 "$CSC_OUT"
        chcon "$(ls -Z "$CSC_HOST" | awk '{ print $1 }')" "$CSC_OUT" 2>/dev/null
        # Never through a mount shared with One UI: the bind would land in One UI's own /optics too.
        CSC_MNT=$(awk -v f="$ROOTFS$CSC_HOST" '{ m = $5; if (index(f, m "/") == 1 && length(m) > length(best)) { best = m; opt = $0 } }
                  END { print (opt ~ / shared:[0-9]+/) ? "shared" : "ok" }' /proc/self/mountinfo)
        if [ "$CSC_MNT" != ok ]; then
            rm -f "$CSC_OUT"
            echo "!!! CSC features: the guest's $CSC_HOST sits on a mount shared with One UI; the guest keeps it as it is"
        elif { $BB umount -l "$ROOTFS$CSC_HOST" 2>/dev/null; $BB mount --bind "$CSC_OUT" "$ROOTFS$CSC_HOST"; }; then
            echo "CSC features in the guest's $CSC_HOST: $(echo "$CSC_LOG" | sed 's/CscFeature_//' | tr '\n' ' ')"
        else
            echo "!!! CSC features: could not bind the guest's $CSC_HOST"
        fi
    else
        rm -f "$CSC_OUT"
        echo "!!! CSC features: the phone's $CSC_HOST not rewritten ($(echo "$CSC_LOG" | tail -n 1)); the guest keeps it as it is"
    fi
fi
# One UI 9.5 audio routes: the guest's audio policy reads the device's audio layout from One UI 9's audio
# HAL, and beta 2 gave up on the whole layout at the first port or route it could not convert (F8U 12-03:
# APM_Config "aidl2legacy_AudioHwModule_HwModule Line: 85", then "aidl2legacy_AudioRoute Line: 59", "Config
# source: AudioPolicyConfig::setDefault"): only the speaker played, no Bluetooth, earpiece or USB. Three
# branches of libaudiopolicycomponents.so loadFromAidl changed to skip what it cannot convert and go on:
# 0x7fc3c (port loop: cbnz to the next port), 0x80ed4 (route sources: b to the next source, so a route
# keeps its other sources; without it the built-in mic's route into the primary input went with the bad
# port, "Input profile contains no device on module primary", and every AudioRecord failed: Samsung
# Camera crashed on photo and video, "Cannot create AudioRecord") and 0x814c4 (route loop: cbnz to the
# next route when its sink is the bad port, after the route is freed; the loop end clears the error
# status before setRoutes). A config that converts cleanly never takes those branches. Patched from the
# guest's own library, only when it is beta 2's (sha256 5b32be17...), checked against the patched
# sha256, then bound over the guest's file. Live on the F8U: "Config source: AIDL HAL", 4 modules,
# Soundcore over A2DP, camera photo and video (owner 12-03).
# ONEOS_GUEST_APM_SKIP=0 leaves the library as it is.
if [ "$ONEUI95_IMAGE" = 1 ] && [ "${ONEOS_GUEST_APM_SKIP:-1}" = 1 ]; then
    apc_src="$ROOTFS/system/lib64/libaudiopolicycomponents.so"
    apc="$STAGE/oneui95_libaudiopolicycomponents.so"
    apc_sum=$($BB sha256sum "$apc_src" 2>/dev/null | cut -d' ' -f1)
    if [ "$apc_sum" = 5b32be1754cda37adff33dd0fe7e45e1cec35a532af41b59a9c5e3d7f09ad4a5 ]; then
        rm -f "$apc"
        if cp "$apc_src" "$apc" &&
            $BB printf '\010\124\000\065' | $BB dd of="$apc" bs=1 seek=523324 conv=notrunc 2>/dev/null &&
            $BB printf '\365\377\377\027' | $BB dd of="$apc" bs=1 seek=528084 conv=notrunc 2>/dev/null &&
            $BB printf '\363\275\377\065' | $BB dd of="$apc" bs=1 seek=529604 conv=notrunc 2>/dev/null &&
            [ "$($BB sha256sum "$apc" | cut -d' ' -f1)" = 4ae44fc9d04b7c9a14e84f8a479f614126cb1851a5b0a5c3b2788df0b614c954 ]; then
            chown 0:0 "$apc"; chmod 0644 "$apc"
            $BB chcon u:object_r:system_lib_file:s0 "$apc" 2>/dev/null || true
            $BB mount --bind "$apc" "$apc_src" &&
                echo "One UI 9.5 audio: libaudiopolicycomponents.so skips a port or route it cannot convert (Bluetooth, earpiece, USB, mic)" ||
                echo "!!! One UI 9.5 audio: the bind of the patched libaudiopolicycomponents.so failed"
        else
            rm -f "$apc"
            echo "!!! One UI 9.5 audio: patching libaudiopolicycomponents.so failed; the image's own"
        fi
    elif [ -n "$apc_sum" ]; then
        echo "One UI 9.5 audio: libaudiopolicycomponents.so is not beta 2's ($apc_sum); left as it is"
    fi
fi
# The guest's apps compiled by the guest's own artd (guest_start.sh runs it for
# the session, again each time the lazy service exits). Without it the guest's
# ArtService (the image's ART module) got One UI's artd, which init starts when
# no artd is registered: another ART version, and every package failed dexopt
# with a NullPointerException from IArtd.maybeCreateSdc (Pixel, 268 times in
# session 9455098f; every ColorOS, HyperOS and Infinity-X session of 0.4.58 too),
# so every app ran uncompiled (more CPU, lag, heat). Only with the guest's own ART
# payload mounted and another version than One UI's module (apex_manifest.pb
# differs; the same module keeps One UI's artd, as before). One UI's artd itself
# is not touched: a bind over it changed One UI's /apex, which the mount check
# below refuses (0.4.59 test build: aborted, then the in-place return's
# failsafe rebooted the phone). ONEOS_GUEST_ARTD=0 starts no guest artd.
# 0.4.81: also when the ART module is the same version as One UI's. One UI's artd
# lives in init's mount namespace and sees One UI's /system, /product and /apex,
# not the guest's: 242 to 248 "Unable to open ... No such file" lines per boot in
# all 13 reports of 0.4.72 to 0.4.74 that kept it (ColorOS 17 on Android 16
# phones: A15 336e9373, A34 7e5896b0, A36 78cc52a6, S24 Ultra 425a0ee1, ...),
# none with the guest's own (1afdbfac, 65ca637a). The guest's system apps stayed
# uncompiled (lag and heat on the slow phones), and the first boot's dexopt sat
# for minutes behind One UI's dex2oat (A36 78cc52a6: a root module's dex2oat
# wrapper, "child process timed out after 570000ms", then the boot timeout).
# The guest's artd is the same binary there, run inside the guest.
rm -f "$STAGE/data/oneos_guest_artd"
if [ "${ONEOS_GUEST_ARTD:-1}" = 1 ] && [ -x "$ROOTFS/apex/com.android.art/bin/artd" ] &&
        grep -q '^com.android.art /dev/block/loop' "$STAGE/payload_loops" 2>/dev/null; then
    touch "$STAGE/data/oneos_guest_artd"
    if cmp -s /apex/com.android.art/apex_manifest.pb "$ROOTFS/apex/com.android.art/apex_manifest.pb"; then
        echo "artd: the guest's own for the session (the same ART module version as One UI's; One UI's artd cannot see the guest's files)"
    else
        echo "artd: the guest's own for the session (its ART module is another version than One UI's)"
    fi
else
    echo "artd: One UI's (ONEOS_GUEST_ARTD=${ONEOS_GUEST_ARTD:-1}; the guest's ART payload $(grep -q '^com.android.art ' "$STAGE/payload_loops" 2>/dev/null && echo mounted || echo 'not mounted'), $([ -x "$ROOTFS/apex/com.android.art/bin/artd" ] && echo 'its artd is there' || echo 'no artd in it'))"
    # Experimental One UI 9.5 on One UI 8: One UI 8's artd is Android 16's ART, which cannot compile the
    # Android 17 guest's dex for its runtime (another ART module version, as above), so such a session
    # never starts without the guest's own.
    if [ "$A17_ON_A16" = 1 ]; then
        echo "ERROR: experimental One UI 9.5 on One UI 8 needs the guest's own artd (Android 17's ART); not starting the guest"
        exit 3
    fi
fi
# The image's boot image accepted. guest_start.sh's zygote uses the image's AOT
# boot image (or the one its odrefresh step builds), which ART checks against the versions
# /apex/apex-info-list.xml gives the ART and i18n modules: "/" for a factory
# module. The list above is One UI's, where Play system updates made ART an
# updated module (isFactory="false", lastUpdateMillis), so ART rejected the
# image's boot image ("ValidateApexVersions found APEX versions mismatch") and
# every guest process, the zygote and each app started from it, compiled the
# boot class path in memory and ran the framework JIT-only (Pixel: lag and heat,
# session 9455098f). Those two modules are the image's own factory payloads
# here (payload_loops), so the guest's copy says so. The guest's copy only;
# a set's clean_apex_info_list.xml is left as it is.
if [ ! -f "$STAGE/clean_apex_info_list.xml" ] && [ -f "$ROOTFS/apex/apex-info-list.xml" ]; then
    FACT=""
    for m in com.android.art com.android.i18n; do
        grep -q "^$m /dev/block/loop" "$STAGE/payload_loops" 2>/dev/null && FACT="$FACT $m"
    done
    # lastUpdateMillis kept for the guest's odrefresh step: vivo since 0.4.73, every
    # system since 0.4.76 (the step runs for all now; ColorOS 17 trial on the owner's
    # Fold, 11-10: without it "odrefresh --compile" died on the same assertion).
    # ONEOS_GUEST_APEX_MILLIS=0 removes it from the image's two modules, as before.
    AKEEP=1; [ "${ONEOS_GUEST_APEX_MILLIS:-1}" = 0 ] && AKEEP=0
    if [ -n "$FACT" ] && awk -v mods="$FACT" -v akeep="$AKEEP" 'BEGIN { RS = "<"; ORS = ""; n = split(mods, a, " "); for (i = 1; i <= n; i++) want[a[i]] = 1 }
            NR > 1 { printf "<" }
            /^apex-info[[:space:]]/ && /isActive="true"/ { m = $0; sub(/.*moduleName="/, "", m); sub(/".*/, "", m)
                if (m in want) { sub(/isFactory="false"/, "isFactory=\"true\""); if (!akeep) gsub(/[[:space:]]lastUpdateMillis="[0-9]*"/, "") }
                # lastUpdateMillis stays (ART ignores it for a factory module) and every active
                # entry has one: the guest odrefresh (guest_start.sh) aborts on an entry
                # without it (twelfth OriginOS run: "assertion hasLastUpdateMillis() failed").
                if (akeep && $0 !~ /lastUpdateMillis="/) sub(/isActive="true"/, "isActive=\"true\" lastUpdateMillis=\"0\"") }
            { print }' "$ROOTFS/apex/apex-info-list.xml" > "$ROOTFS/apex/apex-info-list.xml.oneos" &&
            [ -s "$ROOTFS/apex/apex-info-list.xml.oneos" ]; then
        mv -f "$ROOTFS/apex/apex-info-list.xml.oneos" "$ROOTFS/apex/apex-info-list.xml"
        chmod 644 "$ROOTFS/apex/apex-info-list.xml"
        echo "Guest apex-info-list: the image's own$FACT as factory modules (the image's boot image matches them)"
    else
        rm -f "$ROOTFS/apex/apex-info-list.xml.oneos"
        echo "Guest apex-info-list: One UI's as it is (no image ART/i18n payload mounted)"
    fi
fi
# Google Play services (GMS_WANT, top): the image's own gmssystem payload, a
# Google module name, so not com.android.<name>. mount_payload looks for the
# APEX itself only in system/apex (Pixel's is in product/apex), so the staged
# payload is what it mounts. The payload_loops pass after section 9 puts it on
# the @<version> dirs too: the guest never reads One UI's own gmssystem module.
if [ "$GMS_WANT" = 1 ]; then
    mount_payload "gmssystem" "com.google.android.gmssystem"
fi

# Payload extractions above used the GSI's own /system/apex files. Now that the
# images are cached, present the HOST's /system/apex to the container so the
# preinstalled paths reported by host apexd all resolve (see the note above
# about /system_ext/apex).
if [ -d /system/apex ]; then
    mkdir -p "$ROOTFS/system/apex"
    # Bound already only if the folder at that path IS One UI's. A mount there is not enough:
    # guest root's copy of the system top level (kernels without overlayfs: the S22 series,
    # S23 FE, A25, A33, A53) has the image's own apex folder mounted at this path, so the bind
    # was left out and the guest's system_server died in its APEX scan on One UI's modules the
    # image does not have ("Unable to parse: /system/apex/com.android.bt.apex": every switch
    # with guest root on, A33 36686a70 and 7b1d653e, S22 Ultra 5172a6c3, 0.4.85 to 0.4.92).
    if [ "$(stat -c %d:%i "$ROOTFS/system/apex" 2>/dev/null)" != "$(stat -c %d:%i /system/apex 2>/dev/null)" ]; then
        if mount | grep -q "$ROOTFS/system/apex "; then
            echo "Host APEX files: One UI's /system/apex bound over the image's own folder (guest root's copy of the system top level)"
        fi
        $BB mount --bind /system/apex "$ROOTFS/system/apex" ||
            echo "!!! WARNING: One UI's /system/apex not bound on $ROOTFS/system/apex; PackageManagerService will fail on host apexes"
    fi
fi

echo "=== 9. $(date +%T) Bind-mounting Remaining Non-Payload APEXes ==="
# One /proc/mounts read, not one mount process per APEX: 104 iterations of
# mount | grep cost 9 s on the S25 Ultra.
APEX_MOUNTED=" $(awk -v root="$ROOTFS/apex/" 'index($2, root) == 1 { print substr($2, length(root) + 1) }' /proc/mounts | tr '\n' ' ') "
APEX_TODO=""
APEX_DIRS=""
# A One UI image (0.5.22, One UI 9.5 on One UI 9.0) is Samsung's framework: its boot class
# path needs Samsung's modules (SystemServiceRegistry calls LifeGuardManagerFrameworkInitializer
# and ShellFrameworkInitializer; without them the zygote died preloading it, A36 run 2), so it
# gets the phone's. Every other image keeps them out, as before.
GUEST_ONEUI=0
grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && GUEST_ONEUI=1
for a in /apex/*; do
    [ -d "$a" ] || continue
    base=${a##*/}
    case "$base" in
        *samsung*)
       [ "$GUEST_ONEUI" = 1 ] || continue
       ;;
        com.android.btservices|com.android.btservices@*)
       case "$APEX_MOUNTED" in *" com.android.bt "*) continue ;; esac
       ;;
    esac
    case "$APEX_MOUNTED" in
        *" $base "*) continue ;;
    esac
    APEX_TODO="$APEX_TODO $base"
    APEX_DIRS="$APEX_DIRS $ROOTFS/apex/$base"
done
[ -z "$APEX_DIRS" ] || $BB mkdir -p $APEX_DIRS || true
for base in $APEX_TODO; do
    $BB mount --bind "/apex/$base" "$ROOTFS/apex/$base" 2>/dev/null || true
    echo "Bound $base -> $ROOTFS/apex/$base"
done

# OneOS: the versioned dirs (com.android.tethering@<version>, the paths host
# apexd reports to the guest's PackageManagerService) only exist now, so
# mount_payload's own @-loop never matched and they got the HOST's module from
# the binds above. The guest then saw its own NetworkStack next to Samsung's
# tethering APK: "Signature mismatch on system package
# com.google.android.networkstack.tethering for shared user
# android.uid.networkstack". Put the guest payload on them too.
if [ -f "$STAGE/payload_loops" ]; then
    while read -r TARGET LOOP FSTYPE; do
        for vdir in "$ROOTFS/apex/${TARGET}"@*; do
            [ -d "$vdir" ] || continue
            $BB umount -l "$vdir" 2>/dev/null || true
            $BB mount -t "${FSTYPE:-ext4}" -o ro "$LOOP" "$vdir" && echo "Guest payload $TARGET on $LOOP -> $vdir"
        done
    done < "$STAGE/payload_loops"
fi

# Experimental One UI 9.5 on One UI 8 (A17_ON_A16): the image's connectivity_native over One UI's in the guest's view
# of One UI's tethering module (see the A17_ON_A16 block above). Here, after One UI's modules are bound onto the
# guest's /apex: oneui8test5 ran it before, on empty directories ("bound nowhere", S22 Ultra 58c05b45).
if [ "$A17_ON_A16" = 1 ]; then
    CNA="$STAGE/tethering_connectivity_native_a17.so"
    if [ -f "$CNA" ]; then
        chmod 644 "$CNA"
        CNN=0
        for d in "$ROOTFS/apex/com.android.tethering" "$ROOTFS/apex/com.android.tethering"@*; do
            CNL="$d/lib64/libcom.android.tethering.connectivity_native.so"
            [ -f "$CNL" ] && [ ! -L "$CNL" ] || continue
            $BB mount --make-private "$d" 2>/dev/null || { echo "!!! could not make $d private, leaving its connectivity_native alone"; continue; }
            $BB umount -l "$CNL" 2>/dev/null || true
            $BB mount --bind "$CNA" "$CNL" && CNN=$((CNN + 1)) &&
                echo "Bound tethering_connectivity_native_a17.so -> $CNL (the image's, for its libandroid.so)"
        done
        [ "$CNN" -gt 0 ] || echo "!!! WARNING: the image's connectivity_native was bound nowhere: the image's libandroid.so will not load (AConnectivityNative_getNetworkBlockedReason)"
    elif [ "${GSDK_IMG:-37}" -ge 37 ]; then
        echo "!!! WARNING: tethering_connectivity_native_a17.so is not staged: the image's libandroid.so will not load on One UI 8's tethering module"
    fi
fi
# 0.5.79 test 6: the tethering module train 374252000 (Google Play system update, December) refuses "26Q3+"
# platforms (sdk_full above 37.0: One UI 9.5, Pixel 18) on kernels older than 5.15. On the S22 Ultra (5.10;
# 374234020 had no such rule and booted on 0.5.74) the guest's netd aborted every 5 s ("libnetd_updatable_init:
# Failed: 26Q3+ platform with kernel version < 5.15.0 is unsupported"), and system_server died waiting for it
# (8b7d42cf, 281e8067). The flag is only read by that check; One UI itself (36.x) is under it and runs the same
# module on the same kernel. So the guest gets a copy whose one comparison "kernel > 5.14" (cmp wN, #0x50e, then
# b.hi) reads "kernel > 5.9", bound over the module's library for the session. Found by pattern, not offset;
# nothing is changed unless that instruction is there exactly once. Kernels 5.15 and up: nothing done.
# ONEOS_GUEST_NETD_K510=0 leaves the library alone.
rm -f "$STAGE"/netd_updatable_k510_*.so "$STAGE/netd_k510_host.binds"
KV=$(uname -r); KMAJ=${KV%%.*}; KMIN=${KV#*.}; KMIN=${KMIN%%[!0-9]*}
if [ "${ONEOS_GUEST_NETD_K510:-1}" = 1 ] && [ "${KMAJ:-0}" -eq 5 ] && [ "${KMIN:-0}" -ge 10 ] && [ "${KMIN:-0}" -lt 15 ]; then
    KN=0
    for d in "$ROOTFS/apex/com.android.tethering" "$ROOTFS/apex/com.android.tethering"@*; do
        LNU="$d/lib64/libnetd_updatable.so"
        [ -f "$LNU" ] && [ ! -L "$LNU" ] || continue
        $BB grep -q '26Q3+ platform with kernel version < 5.15.0' "$LNU" 2>/dev/null || {
            echo "netd kernel check: $LNU has no 26Q3/5.15 rule; left alone"; continue; }
        KN=$((KN + 1)); PC="$STAGE/netd_updatable_k510_$KN.so"
        # One "offset word" per 32-bit word (little-endian arm64), then the "cmp wN, #0x50e" (mask 0xfffffc1f
        # = 0x7114381f) directly followed by a b.hi (0x54xxxxx8).
        hits=$($BB od -A d -t x4 -v "$LNU" | $BB awk '
            { for (i = 2; i <= NF; i++) print $1 + (i - 2) * 4, $i }' | $BB awk '
            prev != "" && $2 ~ /^54[0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]8$/ { print prev }
            { prev = ($2 ~ /^71143[89ab][13579bdf]f$/) ? $1 " " $2 : "" }')
        if [ -z "$hits" ] || [ "$(echo "$hits" | wc -l)" -ne 1 ]; then
            echo "!!! netd kernel check: the 5.15 comparison was not found once in $LNU (${hits:-none}); left alone, the guest's netd will abort on kernel $KV"
            continue
        fi
        off=${hits%% *}; w=${hits#* }; nw=$(( 0x$w - 0x1400 ))
        if cp "$LNU" "$PC" &&
           printf "\\$(printf %o $((nw & 255)))\\$(printf %o $(((nw >> 8) & 255)))\\$(printf %o $(((nw >> 16) & 255)))\\$(printf %o $(((nw >> 24) & 255)))" |
               $BB dd of="$PC" bs=1 seek="$off" conv=notrunc 2>/dev/null &&
           [ "$($BB od -A n -t x4 -j "$off" -N 4 "$PC" | tr -d ' ')" = "$(printf %08x $nw)" ] &&
           [ "$($BB cmp -l "$LNU" "$PC" 2>/dev/null | wc -l)" -le 2 ]; then
            chmod 644 "$PC"
            $BB chcon --reference="$LNU" "$PC" 2>/dev/null || $BB chcon u:object_r:system_lib_file:s0 "$PC" 2>/dev/null || true
            $BB mount --make-private "$d" 2>/dev/null || true
            $BB umount -l "$LNU" 2>/dev/null || true
            $BB mount --bind "$PC" "$LNU" &&
                echo "netd kernel check: $LNU bound with its 5.15 rule read as 5.10 (word at $off $w -> $(printf %08x $nw)), kernel $KV, patched md5 $($BB md5sum "$PC" | cut -c1-12)"
            # 0.5.79 test 11: the netd that aborts is One UI's own (guest_start.sh restarts it for the guest's DNS
            # resolver; it reads the guest's platform from the shared properties), started by One UI's init in this
            # namespace, where the module is One UI's /apex/<name>, not the guest's view above: test 6 patched
            # only the guest's, and the S22 Ultra's netd still aborted (abhera d74dc369, BuildId of One UI's file).
            # The same copy over One UI's path for the session, where it is the same file (the word unchanged
            # there); return_to_oneui.sh takes these off (netd_k510_host.binds) before its stage-mount check.
            HL="/apex/${d##*/}/lib64/libnetd_updatable.so"
            if [ -f "$HL" ] && [ ! -L "$HL" ] &&
               [ "$($BB od -A n -t x4 -j "$off" -N 4 "$HL" 2>/dev/null | tr -d ' ')" = "$w" ] &&
               [ "$($BB stat -c %s "$HL" 2>/dev/null)" = "$($BB stat -c %s "$PC" 2>/dev/null)" ]; then
                if $BB mount --bind "$PC" "$HL"; then
                    echo "$HL" >> "$STAGE/netd_k510_host.binds"
                    echo "netd kernel check: One UI's $HL (its netd serves the guest) bound with the same copy for the session"
                else
                    echo "!!! netd kernel check: could not bind One UI's $HL; One UI's netd will abort on kernel $KV"
                fi
            else
                echo "netd kernel check: One UI's $HL is not the same file (or absent); left alone"
            fi
        else
            echo "!!! netd kernel check: patching a copy of $LNU failed; left alone, the guest's netd will abort on kernel $KV"
            rm -f "$PC"
        fi
    done
fi
# One UI 8's tethering module train 372038420 (S22 Ultra 6fcc905a, oneui8test10) starts ConnectivityService's
# loopback event poller only on Android 17: under One UI 8 the boot-time BPF loader never pinned its ring buffer,
# and the guest's system_server aborted in LoopbackEventHandler::Start ("BpfRingbuf init failed ...
# map_netd_loopback_access_ringbuf: No such file or directory"). An empty ring buffer for the session
# (switcher/native/oneos_bpf_ringbuf.c); return_to_oneui.sh removes the one made here.
# 0.5.45 (S22 EU 208f35b9 on 0.5.44): the same for TcpMetricsLogger's ring buffer: One UI 8's module under
# Android 17 opens map_netd_tcp_metrics_ringbuf in ConnectivityService's constructor ("Failed to create
# BpfRingbuf ... ENOENT", system_server died 50 s in). Each ring buffer the module names (its .so or its
# service-connectivity.jar) and One UI did not pin gets an empty one; every path made is listed in
# bpf_ringbuf.created, one per line. Where no new map is allowed, a One UI ring buffer that nothing writes
# during the session is preferred as the alias (packet trace, test) before the others.
rm -f "$STAGE/bpf_ringbuf.created"
if [ "$A17_ON_A16" = 1 ]; then
    LSC="$ROOTFS/apex/com.android.tethering/lib64/libservice-connectivity.so"
    LSJ="$ROOTFS/apex/com.android.tethering/javalib/service-connectivity.jar"
    RB_MISSING=0
    for RBN in loopback_access tcp_metrics local_net_note_op; do
        RB=/sys/fs/bpf/netd_shared/map_netd_${RBN}_ringbuf
        if [ -e "$RB" ]; then
            echo "Ring buffer $RBN: One UI pinned its own; left alone"
        elif ! $BB grep -q "map_netd_${RBN}_ringbuf" "$LSC" 2>/dev/null &&
             ! { $BB unzip -p "$LSJ" 2>/dev/null | $BB grep -q "map_netd_${RBN}_ringbuf"; }; then
            echo "Ring buffer $RBN: One UI's tethering module does not use it; none needed"
        elif [ ! -d /sys/fs/bpf/netd_shared ] || [ ! -x "$STAGE/oneos_bpf_ringbuf" ]; then
            echo "!!! Ring buffer $RBN: no /sys/fs/bpf/netd_shared or no oneos_bpf_ringbuf; the guest's system_server will abort"
        elif "$STAGE/oneos_bpf_ringbuf" create "$RB" && [ -e "$RB" ]; then
            echo "$RB" >> "$STAGE/bpf_ringbuf.created"
            echo "Ring buffer $RBN: an empty one pinned at $RB for the session (One UI's module uses it on Android 17)"
        else
            # 0.5.38: the S22 Ultra (Exynos) 91c4fef5 refused to make one ("BPF_MAP_CREATE: Operation not
            # permitted") and system_server aborted 50 s in. A ring buffer One UI's own loader pinned (no program
            # of the guest's writes these events into it) pinned at the path instead: no map is created.
            RBA=""
            for x in /sys/fs/bpf/netd_shared/map_netd_packet_trace_ringbuf /sys/fs/bpf/net_shared/map_netd_test_ringbuf \
                     /sys/fs/bpf/netd_shared/map_netd_test_ringbuf /sys/fs/bpf/netd_shared/map_netd_local_net_note_op_ringbuf \
                     /sys/fs/bpf/netd_shared/map_*ringbuf /sys/fs/bpf/net_shared/map_*ringbuf /sys/fs/bpf/map_*ringbuf; do
                [ -e "$x" ] && [ "$x" != "$RB" ] || continue
                $BB grep -qxF "$x" "$STAGE/bpf_ringbuf.created" 2>/dev/null && continue
                if "$STAGE/oneos_bpf_ringbuf" alias "$x" "$RB" && [ -e "$RB" ]; then RBA=$x; break; fi
            done
            if [ -n "$RBA" ]; then
                echo "$RB" >> "$STAGE/bpf_ringbuf.created"
                echo "Ring buffer $RBN: no new map allowed on this phone; One UI's $RBA pinned at $RB for the session"
            else
                RB_MISSING=1
                echo "!!! Ring buffer $RBN: could not pin $RB; trying libservice-connectivity.so ringbuf stub fallback"
            fi
        fi
    done
    if [ "$RB_MISSING" = 1 ] && [ -f "$LSC" ] && [ -x "$STAGE/oneos_bpf_ringbuf" ]; then
        mkdir -p "$STAGE/tmp"
        SCP="$STAGE/tmp/libservice-connectivity.so"
        if "$STAGE/oneos_bpf_ringbuf" patch-sc "$LSC" "$SCP"; then
            SC_CTX=$(stat -c %C "$LSC" 2>/dev/null || true)
            [ -n "$SC_CTX" ] && chcon "$SC_CTX" "$SCP" 2>/dev/null || true
            SCN=0
            for d in "$ROOTFS/apex/com.android.tethering" "$ROOTFS/apex/com.android.tethering"@*; do
                SCL="$d/lib64/libservice-connectivity.so"
                [ -f "$SCL" ] && [ ! -L "$SCL" ] || continue
                $BB mount --make-private "$d" 2>/dev/null || { echo "!!! could not make $d private, leaving its libservice-connectivity.so alone"; continue; }
                $BB umount -l "$SCL" 2>/dev/null || true
                $BB mount --bind "$SCP" "$SCL" && SCN=$((SCN + 1)) &&
                    echo "Bound ringbuf-patched libservice-connectivity.so -> $SCL (kernel lacks BPF_MAP_TYPE_RINGBUF)"
            done
            [ "$SCN" -gt 0 ] || echo "!!! WARNING: ringbuf-patched libservice-connectivity.so bound nowhere"
        else
            echo "!!! Ring buffer fallback: could not patch $LSC; system_server may abort"
        fi
        LBJ="$ROOTFS/apex/com.android.tethering/lib64/libnet_utils_device_common_bpfjni.so"
        BJP="$STAGE/tmp/libnet_utils_device_common_bpfjni.so"
        if [ -f "$LBJ" ] && "$STAGE/oneos_bpf_ringbuf" patch-bpfjni "$LBJ" "$BJP"; then
            BJ_CTX=$(stat -c %C "$LBJ" 2>/dev/null || true)
            [ -n "$BJ_CTX" ] && chcon "$BJ_CTX" "$BJP" 2>/dev/null || true
            BJN=0
            for d in "$ROOTFS/apex/com.android.tethering" "$ROOTFS/apex/com.android.tethering"@*; do
                BJL="$d/lib64/libnet_utils_device_common_bpfjni.so"
                [ -f "$BJL" ] && [ ! -L "$BJL" ] || continue
                $BB mount --make-private "$d" 2>/dev/null || continue
                $BB umount -l "$BJL" 2>/dev/null || true
                $BB mount --bind "$BJP" "$BJL" && BJN=$((BJN + 1)) &&
                    echo "Bound ringbuf-patched libnet_utils_device_common_bpfjni.so -> $BJL (kernel lacks BPF_MAP_TYPE_RINGBUF)"
            done
            [ "$BJN" -gt 0 ] || echo "!!! WARNING: ringbuf-patched libnet_utils_device_common_bpfjni.so bound nowhere"
        fi
    fi
fi
# oneui8test13: the guest's netd (Android 17) asks One UI 8's tethering module (train 374205010 on the S22)
# for the socket-ops program prog_netd_sockops_prog. Some boots of that phone had no such pin (test11
# 3d35a984, e7d51e44: "libnetd_updatable_init: Failed: Failed to get program from
# /sys/fs/bpf/netd_shared/prog_netd_sockops_prog", netd aborted every 5 s, system_server waited for it in
# NetworkManagementService.create and the watchdog killed it after 68 s). Then a socket-ops program that
# does nothing is pinned there for the session (switcher/native/oneos_bpf_ringbuf.c); the return detaches
# it if it is still the one attached and removes the pin. One UI's own pin is left alone.
rm -f "$STAGE/bpf_sockops.created"
if [ "$A17_ON_A16" = 1 ]; then
    SOP=/sys/fs/bpf/netd_shared/prog_netd_sockops_prog
    LNU="$ROOTFS/apex/com.android.tethering/lib64/libnetd_updatable.so"
    mkdir -p "$STAGE/diag_host" && ls -l /sys/fs/bpf/netd_shared > "$STAGE/diag_host/bpf_netd_shared.txt" 2>&1
    if [ -e "$SOP" ]; then
        echo "netd socket-ops program: One UI pinned its own; left alone"
    elif ! $BB grep -q prog_netd_sockops_prog "$LNU" 2>/dev/null; then
        echo "netd socket-ops program: One UI's tethering module does not ask for one"
    elif [ ! -d /sys/fs/bpf/netd_shared ] || [ ! -x "$STAGE/oneos_bpf_ringbuf" ]; then
        echo "!!! netd socket-ops program: no /sys/fs/bpf/netd_shared or no oneos_bpf_ringbuf; the guest's netd will abort"
    elif "$STAGE/oneos_bpf_ringbuf" sockops-create "$SOP" && [ -e "$SOP" ]; then
        echo "$SOP" > "$STAGE/bpf_sockops.created"
        echo "netd socket-ops program: none pinned on this boot; one that does nothing pinned at $SOP for the session"
    elif [ -x /system/bin/runcon ] && /system/bin/runcon u:r:bpfloader:s0 "$STAGE/oneos_bpf_ringbuf" sockops-create "$SOP" && [ -e "$SOP" ]; then
        # 0.5.47 (testing): the S22 Ultra Exynos 6daa8c2c refused BPF_PROG_LOAD to root (EPERM); tried again
        # as One UI's BPF loader (its SELinux domain) when root may switch to it.
        echo "$SOP" > "$STAGE/bpf_sockops.created"
        echo "netd socket-ops program: pinned at $SOP as One UI's BPF loader (root alone was refused)"
    else
        # 0.5.47: without it the guest's netd aborts every 5 s, the guest never finishes booting and Samsung's
        # bootchecker restarts the phone again and again (S22 Ultra Exynos 6daa8c2c: 'Infinite reset',
        # rescue level 4), which can end in One UI's recovery screen. Stopping here returns to One UI once.
        echo "ERROR: this phone's kernel does not let OneOS make the network program One UI 9.5's netd needs ($SOP: BPF_PROG_LOAD not permitted); not starting the guest (it would restart the phone in a loop)"
        exit 3
    fi
fi
# 0.5.44 (S22 on One UI 8, 0.5.43 494048ab): One UI 8's tethering module under Android 17 opens the L4S
# switch map in BpfNetMaps.initBpfMaps; One UI 8's loader never pinned it, and NetworkStatsService died on
# "Cannot open l4s_accecn_ map" (nativeBpfFdGet ENOENT) 10 s into the guest's boot. An empty one (an array,
# 4-byte key, 1-byte value, 1 entry, as One UI 9 pins it; zero = L4S off) for the session;
# return_to_oneui.sh removes the one made here. Pinned whether or not this module asks for it: an unused map
# does nothing.
rm -f "$STAGE/bpf_l4s.created"
if [ "$A17_ON_A16" = 1 ]; then
    L4S=/sys/fs/bpf/netd_shared/map_netd_l4s_accecn_enabled_map
    if [ -e "$L4S" ]; then
        echo "L4S map: One UI pinned its own; left alone"
    elif [ ! -d /sys/fs/bpf/netd_shared ] || [ ! -x "$STAGE/oneos_bpf_ringbuf" ]; then
        echo "!!! L4S map: no /sys/fs/bpf/netd_shared or no oneos_bpf_ringbuf; the guest's NetworkStatsService may die on 'Cannot open l4s_accecn_ map'"
    elif "$STAGE/oneos_bpf_ringbuf" array-create "$L4S" 4 1 1 && [ -e "$L4S" ]; then
        echo "$L4S" > "$STAGE/bpf_l4s.created"
        echo "L4S map: an empty one (L4S off) pinned at $L4S for the session"
    else
        echo "!!! L4S map: could not pin $L4S; the guest's NetworkStatsService may die on 'Cannot open l4s_accecn_ map'"
    fi
fi
# One UI 7 (SDK 35) hosting Android 17 (SDK 37): host tethering's BpfNetMaps.initBpfMaps
# sees isAtLeast25Q2() == true under ro.build.version.sdk=37 and opens local_net_access_map
# (LPM_TRIE, key=28, val=1) and local_net_blocked_uid_map (HASH, key=4, val=1), which One UI 7's
# loader did not pin. Pin empty maps for the session and remove them in return_to_oneui.sh.
rm -f "$STAGE/bpf_local_net.created"
if [ "$A17_ON_A16" = 1 ] && [ -d /sys/fs/bpf/netd_shared ] && [ -x "$STAGE/oneos_bpf_ringbuf" ]; then
    LNA=/sys/fs/bpf/netd_shared/map_netd_local_net_access_map
    LNB=/sys/fs/bpf/netd_shared/map_netd_local_net_blocked_uid_map
    LNH=/sys/fs/bpf/netd_shared/map_netd_local_net_uid_host_allowlist_map
    LNG=/sys/fs/bpf/netd_shared/map_netd_local_net_cache_generation_id_map
    if [ ! -e "$LNA" ]; then
        if "$STAGE/oneos_bpf_ringbuf" lpm-create "$LNA" 28 1 1000 && [ -e "$LNA" ]; then
            echo "$LNA" >> "$STAGE/bpf_local_net.created"
            echo "LocalNet map: pinned empty LPM_TRIE at $LNA for the session"
        else
            echo "!!! LocalNet map: could not pin $LNA"
        fi
    fi
    if [ ! -e "$LNB" ]; then
        if "$STAGE/oneos_bpf_ringbuf" hash-create "$LNB" 4 1 1000 && [ -e "$LNB" ]; then
            echo "$LNB" >> "$STAGE/bpf_local_net.created"
            echo "LocalNet map: pinned empty HASH at $LNB for the session"
        else
            echo "!!! LocalNet map: could not pin $LNB"
        fi
    fi
    if [ ! -e "$LNH" ]; then
        if "$STAGE/oneos_bpf_ringbuf" lpm-create "$LNH" 28 1 1000 && [ -e "$LNH" ]; then
            echo "$LNH" >> "$STAGE/bpf_local_net.created"
            echo "LocalNet map: pinned empty LPM_TRIE at $LNH for the session"
        else
            echo "!!! LocalNet map: could not pin $LNH"
        fi
    fi
    if [ ! -e "$LNG" ]; then
        if "$STAGE/oneos_bpf_ringbuf" array-create "$LNG" 4 8 1 && [ -e "$LNG" ]; then
            echo "$LNG" >> "$STAGE/bpf_local_net.created"
            echo "LocalNet map: pinned empty ARRAY at $LNG for the session"
        else
            echo "!!! LocalNet map: could not pin $LNG"
        fi
    fi
fi
# oneui8test13: Bluetooth stuck turning on (S22 Ultra test11 8ba80911: State BLE_TURNING_ON all session,
# "Waited one second for vendor.samsung.hardware.security.vaultkeeper.ISehVaultKeeper/default" every second
# from the Bluetooth stack's main thread). The image's Bluetooth module reads its key storage through
# libvkmanager.so (get_secure_storage_key: vkSupport is always true there), whose every call waits for
# Samsung's VaultKeeper AIDL HAL with AServiceManager_waitForService, with no time limit; One UI 8 on the
# S22 series has no such HAL. Where One UI neither declares nor runs it, the session binds a copy of the
# image's library whose import is AServiceManager_checkService instead (the same argument and result; with
# no service each call fails at once and logs "Failed to get service of ISehVaultKeeper", as when the HAL
# is not there): the dynamic string and that symbol's version (LIBBINDER_NDK31 -> LIBBINDER_NDK), 15 bytes,
# made here from the image's file only when it is the One UI 9.5 image's (sha256 pinned before and after).
# System_server's VaultKeeperService was handled the same way in set r6 (oneui_vaultkeeper_unreachable.py).
# ONEOS_GUEST_VK_NOWAIT=0 leaves the library alone.
VKM="$ROOTFS/system/lib64/libvkmanager.so"
VKS="$STAGE/libvkmanager.session.so"
rm -f "$VKS"
if [ -f "$VKM" ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ "${ONEOS_GUEST_VK_NOWAIT:-1}" = 1 ]; then
    # 0.5.38: on One UI 8 only a running one counts. The S22 Ultra (Snapdragon) declares it in its vendor
    # manifest but runs none: test13 68d44d68 left the library alone on the declaration, and Bluetooth stayed at
    # BLE_TURNING_ON (450 "Waited one second for ...ISehVaultKeeper/default" from com.android.bluetooth). One UI 9
    # phones keep the declaration rule (the HAL may start on demand there).
    if $BB timeout 5 service check vendor.samsung.hardware.security.vaultkeeper.ISehVaultKeeper/default 2>/dev/null | grep -q ': found' ||
       { [ "$A17_ON_A16" != 1 ] && grep -rqs ISehVaultKeeper /vendor/etc/vintf /odm/etc/vintf /system/etc/vintf 2>/dev/null; }; then
        echo "VaultKeeper: One UI has ISehVaultKeeper; the image's libvkmanager.so is left as it is"
    else
    # 0.5.64: One UI 9.5 beta 2's library (S948BXXU6ZZKU, read from the image with scripts/image-pull.py) has the
    # same layout, so the same two edits (S23 FE fd865dc930d7a827-d345408b and S22 Ultra 10b14bea9cb784ae-61e30535:
    # "not the known one" at every start since 0.5.57, Bluetooth stuck at BLE_TURNING_ON). Beta 1's pair kept.
    VK_HAVE=$(sha256sum "$VKM" 2>/dev/null | cut -c1-64)
    case "$VK_HAVE" in
        0c10e01a989baf6fff73421789105fb85c10e3dd80f337f2b677d248b39d9928) VK_WANT=33c26c4af7b0020a4599db97f4cddace2b7057e94fda67d6ff531771c1368772 ;;
        e1856e66e8cf8a5940fd5c5ed7be6b2d09a84874051650e15311299ace82a597) VK_WANT=9a50aaad57b2e2cca4bf3fc11affde116b56c61ebfab190f34a68f3c53e16622 ;;
        *) VK_WANT= ;;
    esac
    if [ -z "$VK_WANT" ]; then
        echo "!!! VaultKeeper: no ISehVaultKeeper on this phone and the image's libvkmanager.so ($VK_HAVE) is not a known one; Bluetooth may wait for it"
    elif cp "$VKM" "$VKS" &&
         $BB printf 'checkService\000\000\000' | $BB dd of="$VKS" bs=1 seek=4154 conv=notrunc 2>/dev/null &&
         $BB printf '\005' | $BB dd of="$VKS" bs=1 seek=2230 conv=notrunc 2>/dev/null &&
         [ "$(sha256sum "$VKS" 2>/dev/null | cut -c1-64)" = "$VK_WANT" ] &&
         chmod 644 "$VKS" && chown 0:0 "$VKS" &&
         { $BB chcon u:object_r:system_lib_file:s0 "$VKS" 2>/dev/null || true; } &&
         $BB mount --bind "$VKS" "$VKM"; then
        echo "VaultKeeper: no ISehVaultKeeper on this phone; the image's libvkmanager.so looks for it without waiting (Bluetooth starts without it)"
    else
        rm -f "$VKS"
        echo "!!! VaultKeeper: could not make or bind the no-wait libvkmanager.so; Bluetooth may wait for ISehVaultKeeper"
    fi
    fi
fi

# vivo's Wi-Fi code on One UI's connectivity module (OriginOS 6 CN): vivo's wifi
# APEX loads vivo-service-wifi.jar and vivo-service-wifi-ex.jar loads
# vivo-service-wifi-ex-impl.jar into system_server; both used transport 11 (vivo's
# second Wi-Fi), which One UI's tethering module refuses: system_server died making
# WifiService (first CN run), and vivo-service-wifi.jar calls five methods only
# vivo's CN connectivity module has. The patched ones (patches/vivo_wifi_connectivity.py)
# take vivo's overseas value and One UI's methods. After the payload mounts above,
# on every path of the guest's wifi module.
# libbluetooth_jni_patched.so (vivo's bt APEX, MediaTek's stack): the MediaTek-
# controller features off on Samsung's Qualcomm controller (make-overlays.sh; tenth
# CN run: Bluetooth crashed in HciLayer at every start).
if [ -f "$STAGE/libbluetooth_jni_patched.so" ]; then
    chmod 644 "$STAGE/libbluetooth_jni_patched.so"
    for vdir in "$ROOTFS/apex/com.android.bt" "$ROOTFS/apex/com.android.bt"@*; do
        BJ="$vdir/lib64/libbluetooth_jni.so"
        [ -f "$BJ" ] && [ ! -L "$BJ" ] || continue
        $BB umount -l "$BJ" 2>/dev/null || true
        $BB mount --bind "$STAGE/libbluetooth_jni_patched.so" "$BJ" &&
            echo "Bound libbluetooth_jni_patched.so -> $BJ (no MediaTek controller features)"
    done
fi
# service-bluetooth_patched.jar (One UI 9.5 One UI 8 set r11, patches/oneui_sehbt_nowait.py): BluetoothManagerService
# asks for Samsung's ISehBluetooth HAL with checkService instead of waitForService. On a phone without that HAL
# (Galaxy A06 on One UI 8, board R1545) the wait never returned, every Bluetooth binder call blocked behind it and
# the watchdog killed system_server 12 minutes in. Bound only when the host has no such service and the guest's
# jar is the one the patch was made from. ONEOS_GUEST_SEHBT_NOWAIT=0: off.
# Beta 2's jar (set r11) and beta 3's (S948BXXU7ZZLC, set oneui95-a16 r12).
SBT_ORIG="f14691d1655cd4a2641e41d16ee3b905982c2c3e73e1433b5c8efe97340537b4 620d5345bddcf9bbaff10d7bcf8ddd80b5d60f09b9279271a36ec6c7fba8571d"
if [ -f "$STAGE/service-bluetooth_patched.jar" ] && [ "${ONEOS_GUEST_SEHBT_NOWAIT:-1}" = 1 ]; then
    if $BB timeout 5 service check vendor.samsung.hardware.bluetooth.ISehBluetooth/default 2>/dev/null | grep -q ': found'; then
        echo "Bluetooth: One UI has ISehBluetooth; the image's service-bluetooth.jar is left as it is"
    else
        chmod 644 "$STAGE/service-bluetooth_patched.jar"
        SBT_DONE=0
        for vdir in "$ROOTFS/apex/com.android.bt" "$ROOTFS/apex/com.android.bt"@*; do
            SBJ="$vdir/javalib/service-bluetooth.jar"
            [ -f "$SBJ" ] && [ ! -L "$SBJ" ] || continue
            SBT_SUM=$($BB sha256sum "$SBJ" 2>/dev/null | cut -c1-64)
            case " $SBT_ORIG " in *" $SBT_SUM "*) ;; *) $BB cmp -s "$SBJ" "$STAGE/service-bluetooth_patched.jar" || continue ;; esac
            $BB umount -l "$SBJ" 2>/dev/null || true
            $BB mount --bind "$STAGE/service-bluetooth_patched.jar" "$SBJ" && SBT_DONE=1
        done
        if [ "$SBT_DONE" = 1 ]; then
            echo "Bluetooth: no ISehBluetooth on this phone; bound service-bluetooth_patched.jar (no waiting for it)"
        else
            echo "Bluetooth: no ISehBluetooth on this phone, but the guest's service-bluetooth.jar is not the known one; skipped"
        fi
    fi
fi
# framework-wifi_patched.jar (boot class path): VivoTrafficStats on vivo's overseas
# path (patches/vivo_traffic_stats.py): its natives read One UI's BPF stats maps with
# vivo's CN layout and aborted system_server (fourth CN run).
for VWN in vivo-service-wifi framework-wifi; do
    [ -f "$STAGE/${VWN}_patched.jar" ] || continue
    for vdir in "$ROOTFS/apex/com.android.wifi" "$ROOTFS/apex/com.android.wifi"@*; do
        VWJ="$vdir/javalib/$VWN.jar"
        [ -f "$VWJ" ] && [ ! -L "$VWJ" ] || continue
        $BB umount -l "$VWJ" 2>/dev/null || true
        $BB mount --bind "$STAGE/${VWN}_patched.jar" "$VWJ" &&
            echo "Bound ${VWN}_patched.jar -> $VWJ (vivo's Wi-Fi on One UI's connectivity module)"
    done
done
VWI="$ROOTFS/system/framework/vivo-service-wifi-ex-impl.jar"
if [ -f "$STAGE/vivo-service-wifi-ex-impl_patched.jar" ] && [ -f "$VWI" ] && [ ! -L "$VWI" ] && [ ! -L "$ROOTFS/system/framework" ]; then
    $BB umount -l "$VWI" 2>/dev/null || true
    $BB mount --bind "$STAGE/vivo-service-wifi-ex-impl_patched.jar" "$VWI" &&
        echo "Bound vivo-service-wifi-ex-impl_patched.jar -> $VWI (no transport 11)"
fi
for vdir in "$ROOTFS/apex/com.android.wifi" "$ROOTFS/apex/com.android.wifi"@*; do
    VWJ="$vdir/javalib/vivo-service-wifi.jar"
    if [ -f "$VWJ" ] && { [ ! -f "$STAGE/vivo-service-wifi_patched.jar" ] || [ ! -f "$STAGE/framework-wifi_patched.jar" ]; }; then
        echo "!!! WARNING: $VWJ is vivo's own and vivo-service-wifi_patched.jar or framework-wifi_patched.jar is not staged: system_server will die (transport 11, BPF map layout)"
        break
    fi
done

# The guest's own APEX payloads on One UI's /linkerconfig: its namespaces are linked
# from One UI's APEX manifests, and an image's module can need more (OriginOS CN:
# vivo's wifi APEX needs libnativehelper.so; third CN run: system_server died on an
# UnsatisfiedLinkError). A guest-only copy of ld.config.txt adds each missing
# requireNativeLibs entry (make-overlays.sh: oneos-apex-requires.txt) of the payloads
# mounted above, through the namespace the other namespaces of that section already
# take it from, as linkerconfig would. Bound on the guest's view only:
# $ROOTFS/linkerconfig is a slave of One UI's /linkerconfig, which the return checks.
GLD="$ROOTFS/linkerconfig/ld.config.txt"
if [ -f "$STAGE/oneos-apex-requires.txt" ] && [ -f "$STAGE/payload_loops" ] && [ -f "$GLD" ]; then
    $BB umount -l "$GLD" 2>/dev/null || true
    $BB awk 'NR == FNR { m[$1] = 1; next } ($1 in m) { $1 = ""; sub(/^ /, ""); print }' \
        "$STAGE/payload_loops" "$STAGE/oneos-apex-requires.txt" > "$STAGE/ld.config.guest.req"
    if $BB awk '
FNR == 1 { f++ }
f == 1 { for (i = 2; i <= NF; i++) req[$1] = req[$1] " " $i; next }
f == 2 && FNR == 1 { pass = 1 }
f == 3 && FNR == 1 {
    pass = 2
    for (k in exists) {
        split(k, a, SUBSEP); s = a[1]; ns = a[2]
        if (!(ns in req)) continue
        n = split(req[ns], libs, " ")
        for (i = 1; i <= n; i++) {
            lib = libs[i]
            if ((s SUBSEP ns SUBSEP lib) in have) continue
            hit = 0
            for (q in allowall) { split(q, b, SUBSEP); if (b[1] == s && b[2] == ns) hit = 1 }
            if (hit) continue
            best = ""; bc = 0
            m = split(provs[s SUBSEP lib], ps, " ")
            for (j = 1; j <= m; j++) if (ps[j] != ns && cnt[s SUBSEP lib SUBSEP ps[j]] > bc) { best = ps[j]; bc = cnt[s SUBSEP lib SUBSEP ps[j]] }
            if (best == "") { print "linker: [" s "] " ns ": no namespace provides " lib ", left out" > "/dev/stderr"; continue }
            addk = s SUBSEP ns SUBSEP best
            if (addk in add) v = add[addk] ":" lib; else v = lib
            add[addk] = v
            addp[s SUBSEP ns] = addp[s SUBSEP ns] " " best
            print "linker: [" s "] " ns " + " lib " from " best > "/dev/stderr"
        }
    }
}
/^\[[^]]*\]$/ { sec = substr($0, 2, length($0) - 2) }
pass == 1 {
    if (match($0, /^namespace\.[^.]+\./)) {
        ns = substr($0, 11, RLENGTH - 11); exists[sec SUBSEP ns] = 1
        rest = substr($0, RLENGTH + 1)
        if (rest ~ /^links *= */) { v = rest; sub(/^links *= */, "", v); links[sec SUBSEP ns] = "," v "," }
        else if (rest ~ /^link\.[^.]+\.shared_libs *= */) {
            p = rest; sub(/^link\./, "", p); sub(/\..*/, "", p)
            v = rest; sub(/^link\.[^.]+\.shared_libs *= */, "", v)
            n = split(v, ls, ":")
            for (i = 1; i <= n; i++) {
                have[sec SUBSEP ns SUBSEP ls[i]] = 1
                if (!((sec SUBSEP ls[i] SUBSEP p) in cnt)) provs[sec SUBSEP ls[i]] = provs[sec SUBSEP ls[i]] " " p
                cnt[sec SUBSEP ls[i] SUBSEP p]++
            }
        } else if (rest ~ /^link\.[^.]+\.allow_all_shared_libs *= *true/) {
            p = rest; sub(/^link\./, "", p); sub(/\..*/, "", p); allowall[sec SUBSEP ns SUBSEP p] = 1
        }
    }
    next
}
pass == 2 {
    line = $0
    if (match($0, /^namespace\.[^.]+\./)) {
        ns = substr($0, 11, RLENGTH - 11); rest = substr($0, RLENGTH + 1)
        if (rest ~ /^links *= */ && ((sec SUBSEP ns) in addp)) {
            n = split(addp[sec SUBSEP ns], ps, " "); newp = ""
            for (i = 1; i <= n; i++) {
                if (index(links[sec SUBSEP ns], "," ps[i] ",") || index(newp, " " ps[i] " ")) continue
                line = line "," ps[i]; newp = newp " " ps[i] " "
            }
            print line
            for (i = 1; i <= n; i++) if (index(newp, " " ps[i] " ") && !((sec SUBSEP ns SUBSEP ps[i]) in done)) {
                print "namespace." ns ".link." ps[i] ".shared_libs = " add[sec SUBSEP ns SUBSEP ps[i]]
                done[sec SUBSEP ns SUBSEP ps[i]] = 1
            }
            next
        }
        if (rest ~ /^link\.[^.]+\.shared_libs *= */) {
            p = rest; sub(/^link\./, "", p); sub(/\..*/, "", p)
            k = sec SUBSEP ns SUBSEP p
            if ((k in add) && !(k in done)) { line = line ":" add[k]; done[k] = 1 }
        }
    }
    print line
}
' "$STAGE/ld.config.guest.req" "$GLD" "$GLD" > "$STAGE/ld.config.guest.txt" 2> "$STAGE/ld.config.guest.log" &&
       [ "$($BB wc -l < "$STAGE/ld.config.guest.txt")" -ge "$($BB wc -l < "$GLD")" ]; then
        if $BB cmp -s "$STAGE/ld.config.guest.txt" "$GLD"; then
            echo "Guest linker config: One UI's covers the guest's APEX payloads"
        else
            chmod 644 "$STAGE/ld.config.guest.txt"
            $BB chcon "$(ls -Z "$GLD" | $BB awk '{print $1}')" "$STAGE/ld.config.guest.txt" 2>/dev/null || true
            $BB mount --bind "$STAGE/ld.config.guest.txt" "$GLD" &&
                echo "Guest linker config: $($BB grep -c ' + ' "$STAGE/ld.config.guest.log") links added for the guest's APEX payloads ($STAGE/ld.config.guest.log)"
        fi
    else
        echo "!!! WARNING: guest linker config not made ($(head -c 300 "$STAGE/ld.config.guest.log" 2>/dev/null)); One UI's stays"
    fi
fi
# Host Play System APEX updates can rename JNI libraries (e.g. libicing.so -> libicing_anywhere.so
# in com.android.appsearch) or omit guest-only APEX JNI entries in /linkerconfig/apex.libraries.config.txt.
# Bind a guest copy with the guest payloads' JNI libraries added ($ROOTFS/linkerconfig is rslave).
GALC="$ROOTFS/linkerconfig/apex.libraries.config.txt"
if [ -f "$GALC" ]; then
    cp "$GALC" "$STAGE/apex.libraries.config.guest.txt"
    ALC_CHG=0
    if [ -f "$STAGE/appsearch_payload.img" ] && ! grep -q 'libicing\.so' "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null; then
        if grep -q '^jni com_android_appsearch ' "$STAGE/apex.libraries.config.guest.txt"; then
            $BB sed -i '/^jni com_android_appsearch / s/$/:libicing.so/' "$STAGE/apex.libraries.config.guest.txt"
        else
            echo "jni com_android_appsearch libicing.so" >> "$STAGE/apex.libraries.config.guest.txt"
        fi
        ALC_CHG=1
    fi
    if [ -f "$STAGE/nfcservices_payload.img" ] && ! grep -q 'libnfc_nci_jni\.so' "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null; then
        echo "jni com_android_nfcservices libnfc_nci_jni.so" >> "$STAGE/apex.libraries.config.guest.txt"
        ALC_CHG=1
    fi
    if [ -f "$STAGE/extservices_payload.img" ] && ! grep -q '^jni com_android_extservices ' "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null; then
        echo "jni com_android_extservices libtflite_support_classifiers_native.so" >> "$STAGE/apex.libraries.config.guest.txt"
        ALC_CHG=1
    fi
    if [ -f "$STAGE/bt_payload.img" ] && ! grep -q '^jni com_android_bt ' "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null; then
        echo "jni com_android_bt libbluetooth_jni.so" >> "$STAGE/apex.libraries.config.guest.txt"
        ALC_CHG=1
    fi
    if [ -f "$STAGE/npumanager_payload.img" ] && ! grep -q '^jni com_android_npumanager ' "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null; then
        echo "jni com_android_npumanager libnpumanager_service_jni.so" >> "$STAGE/apex.libraries.config.guest.txt"
        ALC_CHG=1
    fi
    if [ -f "$STAGE/uwb_payload.img" ] && ! grep -q '^jni com_android_uwb ' "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null; then
        echo "jni com_android_uwb libuwb_uci_jni_rust.so" >> "$STAGE/apex.libraries.config.guest.txt"
        ALC_CHG=1
    fi
    if [ "$ALC_CHG" = 1 ]; then
        chmod 644 "$STAGE/apex.libraries.config.guest.txt"
        $BB chcon "$(ls -Z "$GALC" | $BB awk '{print $1}')" "$STAGE/apex.libraries.config.guest.txt" 2>/dev/null || true
        $BB mount --bind "$STAGE/apex.libraries.config.guest.txt" "$GALC" &&
            echo "Guest apex.libraries.config.txt: added guest APEX JNI exports"
    fi
fi
# When HIDL VaultKeeper (libvkmanager.so + vendor.samsung.hardware.security.vaultkeeper@2.0.so)
# was supplied in /system/lib64, allow com_android_bt (isolated APEX linker namespace for
# com.android.bluetooth) to resolve vaultkeeper@2.0.so and its HIDL deps from the default namespace.
if [ "$VK_HIDL_OV" = 1 ] && [ -f "$GLD" ]; then
    VK_BT_LIBS="vendor.samsung.hardware.security.vaultkeeper@2.0.so:libhidlbase.so:libutils.so:libcutils.so:libc++.so"
    if [ ! -f "$STAGE/ld.config.guest.txt" ]; then
        cp "$GLD" "$STAGE/ld.config.guest.txt"
    fi
    if ! grep -q 'vendor\.samsung\.hardware\.security\.vaultkeeper@2\.0\.so' "$STAGE/ld.config.guest.txt" 2>/dev/null; then
        $BB umount -l "$GLD" 2>/dev/null || true
        $BB sed -i "/^namespace\.com_android_bt\.link\.default\.shared_libs *=/ s/\$/:$VK_BT_LIBS/" "$STAGE/ld.config.guest.txt" &&
        chmod 644 "$STAGE/ld.config.guest.txt" &&
        $BB chcon "$(ls -Z "$GLD" | $BB awk '{print $1}')" "$STAGE/ld.config.guest.txt" 2>/dev/null || true
        if $BB mount --bind "$STAGE/ld.config.guest.txt" "$GLD"; then
            echo "Guest linker config: added HIDL VaultKeeper libs to com_android_bt namespace"
        else
            echo "!!! WARNING: could not bind VaultKeeper-patched ld.config.guest.txt onto $GLD"
        fi
    fi
fi

# Wi-Fi (run 41): Pixel's wifi module uses the mainline supplicant when its RRO
# sets config_wifiMainlineSupplicantEnabled, the SDK is 37+ and
# /apex/com.android.wifi/bin/wpa_supplicant_mainline is a file. The HOST's init
# then starts that daemon from One UI's wifi APEX, in One UI's namespace and
# /data, without Samsung's overlay conf: P2P lands on wlan0 and addStaInterface
# fails (code 1, "ISupplicantStaIface.addIface failed"). Without the file the
# guest takes Samsung's ISupplicant/default, as ColorOS does. Only the guest's
# own payload mounts are covered (bin/ holds nothing else).
# ONEOS_GUEST_MAINLINE_SUPPLICANT=1 keeps it.
if [ "${ONEOS_GUEST_MAINLINE_SUPPLICANT:-0}" != 1 ]; then
    for d in "$ROOTFS/apex/com.android.wifi" "$ROOTFS/apex/com.android.wifi"@*; do
        [ -f "$d/bin/wpa_supplicant_mainline" ] || continue
        $BB mount --make-private "$d" 2>/dev/null || { echo "!!! could not make $d private, leaving it alone"; continue; }
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d/bin" &&
            echo "Hid wpa_supplicant_mainline in $(basename "$d"): the guest uses the vendor supplicant"
    done
fi

# OneOS: modules the guest ships as plain system apps instead of APEXes
# (ColorOS: CellBroadcastService, NfcNci, Bluetooth). The host's APEX copies of
# those apps are Google-signed and collide with the guest's OPPO-signed ones
# ("Signature mismatch on system package com.google.android.cellbroadcastservice
# for shared user android.uid.networkstack"). Hide only their app dirs; the
# javalib/lib dirs stay, the boot class path references them. Each bind is made
# private first: it is still a shared peer of the host's /apex mount here, and
# a mount inside it would otherwise propagate into One UI's own APEX.
for m in com.android.nfcservices com.android.bt com.android.btservices; do
    [ -f "$STAGE/${m#com.android.}_payload.img" ] && continue
    [ "$m" = com.android.btservices ] && [ -f "$STAGE/bt_payload.img" ] && continue
    for d in "$ROOTFS/apex/$m" "$ROOTFS/apex/$m"@*; do
        [ -d "$d" ] || continue
        $BB mount --make-private "$d" 2>/dev/null || { echo "!!! could not make $d private, leaving it alone"; continue; }
        for sub in app priv-app; do
            [ -d "$d/$sub" ] || continue
            $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d/$sub" && echo "Hid host $m/$sub in $(basename "$d")"
        done
    done
done

# Play services from One UI's copy in my_product (guest_google.sh prepare wrote
# google_apps/active): hide One UI's own GmsCore in the gmssystem APEX bind, so
# the guest's package manager finds Play services once, where the image's
# privapp-permissions-google-product.xml grants it. Private first, as above.
if [ -f "$STAGE/google_apps/active" ] || { [ "$GMS_WANT" != 1 ] && { [ -f "$GUEST_PRODUCT/priv-app/GmsCore/GmsCore.apk" ] || [ -f "$GUEST_PRODUCT/priv-app/PrebuiltGmsCore/PrebuiltGmsCore.apk" ] || [ -f "$GUEST_PRODUCT/priv-app/PrebuiltGmsCoreVic/PrebuiltGmsCoreVic.apk" ]; }; }; then
    for d in "$ROOTFS/apex/com.google.android.gmssystem" "$ROOTFS/apex/com.google.android.gmssystem"@*; do
        [ -d "$d/priv-app" ] || continue
        $BB mount --make-private "$d" 2>/dev/null || { echo "!!! could not make $d private, leaving it alone"; continue; }
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d/priv-app" &&
            echo "Hid host com.google.android.gmssystem/priv-app in $(basename "$d") (Play services from product/my_product)"
    done
fi

# Recursive bind (issue #496, pull request #535). A KernelSU Magic Mount
# module under /system/priv-app turns it into a tmpfs of 0-byte placeholders
# with each stock APK bind-mounted on top; the non-recursive --bind left out
# those child mounts, so the guest got 0-byte NetworkStackGoogle APKs and no
# Wi-Fi or data (Z Fold8 Ultra, 0.5.68). Without such child mounts (no module,
# Magisk, overlayfs) --rbind binds the same as --bind. The bind of a shared
# host mount joins its peer group: --make-rslave keeps mounts made in the
# guest's copy out of One UI.
bind_host_dir() {
    $BB mount --rbind "$1" "$2" || return 1
    $BB mount --make-rslave "$2" 2>/dev/null || true
}
# The android.uid.networkstack group has to come from one signer. With the
# host's tethering (Google-signed) and cellbroadcast APEXes kept, use the
# host's NetworkStackGoogle and CaptivePortalLoginGoogle in place of ColorOS's
# OPPO-signed NetworkStack and CaptivePortalLogin, and hide ColorOS's own
# CellBroadcastService.
bind_host_app() {
    [ -d "$1" ] && [ -d "$2" ] || { echo "!!! cannot replace $2 with $1"; return 0; }
    # 0.4.61: the APK must be a readable zip. A36 Infinity-X 607556f1 (0.4.60):
    # "Failed to open APK '/system/priv-app/NetworkStack/NetworkStackGoogle.apk':
    # Invalid file", no MAINLINE_NETWORK_STACK permission, Network Stack and
    # Tethering failed to start, SystemUI's tethering call timed out at startup
    # and SystemUI crash-looped (no status bar, quick settings or navigation).
    # Then One UI's updated copy (/data/app, the same package and signer), bound
    # over the system one in a private folder.
    # 0.5.62: every APK there, the base first. One UI ships splits beside it (NetworkStackGoogle-arm64_v8a.apk,
    # CaptivePortalLoginGoogle-hdpi.apk ...) and "ls | head -1" checked only the first split: A36 PixelOS 4495dad3
    # (R2013) passed with a readable split while the base gave "Invalid file" (no Network Stack, no Wi-Fi, no data).
    a="$1/$(basename "$1").apk"
    [ -f "$a" ] || a=$(ls "$1"/*.apk 2>/dev/null | head -n 1)
    ok=0
    if [ -n "$a" ] && [ "$($BB head -c 2 "$a" 2>/dev/null)" = PK ] && [ "$($BB stat -c %s "$a" 2>/dev/null || echo 0)" -gt 65536 ] &&
       $BB unzip -l "$a" AndroidManifest.xml >/dev/null 2>&1; then
        ok=1
        for x in "$1"/*.apk; do
            [ "$($BB head -c 2 "$x" 2>/dev/null)" = PK ] && $BB unzip -l "$x" AndroidManifest.xml >/dev/null 2>&1 || { ok=0; a=$x; break; }
        done
    fi
    if [ $ok = 1 ]; then
        bind_host_dir "$1" "$2" && echo "Host $(basename "$1") -> $2"
        return 0
    fi
    echo "!!! host $(basename "$1"): ${a:-no APK} is not a readable APK ($($BB stat -c %s "$a" 2>/dev/null || echo none) bytes)"
    u=""
    [ -n "$3" ] && u=$(ls -d /data/app/*/"$3"-*/base.apk /data/app/"$3"-*/base.apk 2>/dev/null | head -n 1)
    if [ -n "$u" ] && [ "$($BB head -c 2 "$u" 2>/dev/null)" = PK ] && $BB unzip -l "$u" AndroidManifest.xml >/dev/null 2>&1 &&
       $BB mount -t tmpfs -o size=64k,mode=755 tmpfs "$2"; then
        : > "$2/$(basename "$1").apk" && chmod 644 "$2/$(basename "$1").apk" &&
            $BB mount --bind "$u" "$2/$(basename "$1").apk" && $BB mount -o remount,ro "$2" 2>/dev/null &&
            { echo "Host $3 from One UI's update ($u) -> $2"; return 0; }
        $BB umount -l "$2" 2>/dev/null
    fi
    echo "!!! no readable $3 from One UI either; binding $1 as it is"
    bind_host_dir "$1" "$2" && echo "Host $(basename "$1") -> $2"
}
bind_host_app /system/priv-app/NetworkStackGoogle "$ROOTFS/system/priv-app/NetworkStack" com.google.android.networkstack
bind_host_app /system/app/CaptivePortalLoginGoogle "$ROOTFS/system/app/CaptivePortalLogin" com.google.android.captiveportallogin
if [ -d "$GUEST_SYSTEM_EXT/priv-app/CellBroadcastService" ]; then
    $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$GUEST_SYSTEM_EXT/priv-app/CellBroadcastService" && \
        echo "Hid guest system_ext/priv-app/CellBroadcastService"
fi
# Pixel's PersistentBackgroundCameraServices registers three binder services
# that only Pixel's own VINTF manifest declares; the shared servicemanager checks
# One UI's and throws "VINTF declaration error", and the app is persistent: run
# 41, 9006 crashes in 6 minutes (a zygote fork every 40 ms, and a listener on One
# UI's cameraserver each time). Pixel's camera HAL is not here anyway.
if [ -d "$GUEST_SYSTEM_EXT/app/PersistentBackgroundCameraServices" ]; then
    $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$GUEST_SYSTEM_EXT/app/PersistentBackgroundCameraServices" && \
        echo "Hid guest system_ext/app/PersistentBackgroundCameraServices (services only Pixel's VINTF declares)"
fi
# Pixel's ConnectivityThermalPowerManager throttles the Pixel modem and Wi-Fi
# through GRIL when the phone warms up. Here the modem is Samsung's and GRIL is
# not in the image: from the first LIGHT thermal status on, each throttling
# request came back "modem does not support data throttling" and crashed the
# app, which is persistent: S25 Ultra Pixel 9 Pro XL session af6c2b17, 1394
# crashes in 15 minutes (a zygote fork every 0.6 s at full CPU clock, skin
# 54 C).
# 0.5.32: Pixel 11 Fold and Pixel 11 Pro ship the same app (same package) as
# ConnectivityThermalPowerManagerNextgen, which the folder name above missed (debloater inventory).
for d in ConnectivityThermalPowerManager ConnectivityThermalPowerManagerNextgen; do
    if [ -d "$GUEST_SYSTEM_EXT/priv-app/$d" ] && [ ! -L "$GUEST_SYSTEM_EXT/priv-app/$d" ]; then
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$GUEST_SYSTEM_EXT/priv-app/$d" && \
            echo "Hid guest system_ext/priv-app/$d (Pixel modem throttling; crash loop on a Samsung modem)"
    fi
done
# OxygenOS 16's NFC app (system/priv-app/NfcNci) asks for OPPO's NFC HAL
# (vendor.oplus.hardware.nfc@1.0::IOplusNfc) in a static initializer
# (NfcChipManager.<clinit> from VendorNfcService), and HwBinder.getService throws
# NoSuchElementException on a Samsung vendor: the persistent app dies in
# NfcApplication.onCreate and is started again, about five times a second for
# the whole session (M55s 0e73a8d6: 628 crashes in 3 minutes; S23 FE 6d13b740,
# S22 Ultra acd15d4c: the same, users report a slow, warm phone). ColorOS 17's
# NfcChipManager logs "Failed to get IOplusNfc service (binder null)" and goes on
# (S26 2f97ffa9), so only OxygenOS, and only when the vendor does not declare
# OPPO's HAL. NFC never started in those sessions either way.
# ONEOS_GUEST_OEM_NFC=1 keeps it.
if [ "${ONEOS_GUEST_OEM_NFC:-0}" != 1 ] && grep -q '^  "image": "oxygenos' "$STAGE/.oneos_stage" 2>/dev/null &&
   ! "$BB" grep -rqs 'vendor.oplus.hardware.nfc' /vendor/etc/vintf/ /odm/etc/vintf/; then
    d="$ROOTFS/system/priv-app/NfcNci"
    if [ -d "$d" ] && [ ! -L "$d" ]; then
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest system/priv-app/NfcNci (OxygenOS's NFC app dies without OPPO's NFC HAL; ONEOS_GUEST_OEM_NFC=1 keeps it)"
    fi
fi
# One UI images (0.5.22, One UI 9.5 S948BXXU6ZZKN on One UI 9.0 phones): three of Samsung's own
# apps cannot work in a guest and crash-loop or mislead (A36 run 9):
# - KnoxGuard (com.samsung.android.kgclient): the phone's KnoxGuard TA is One UI's and out of the
#   guest's reach on purpose (services.jar knoxguard_utils_patch); KG 3.0 read the refused TA as
#   error 0xFF02 and showed a false "Device locked ... 1100FF02" screen in the guest.
# - SamsungDeviceHealthManagerService (com.sec.android.sdhms): the image's thermal (SIOP) tables
#   are the S26 Ultra's; on another phone SiopExpression read a null array, 95 crashes. The
#   session's heat cap (oneos_switch.sh) does the thermal limiting.
#   0.5.77: hidden, Device Care's battery usage stayed empty (screen on/off 0 m, no app use: the
#   page reads SemDeviceHealthManager.getBatteryStats from SDHMS; A36 One UI 9.5 beta 3, S22/S22U).
#   A set that carries SamsungDeviceHealthManagerService_patched.apk (switcher/patches/
#   oneui_sdhms_guest.py: a SIOP limiter the phone has no table for is skipped, update_engine's
#   absence is survived) binds it over the image's own when guards.txt names that image APK
#   ("# oneos-sdhms-source <sha256>"): A36 12-17, no crash, screen time and app use recorded, and
#   the guest smoother (the image's SDHMS had crashed 1500 times in 15 minutes). The A36's own One
#   UI 9.0 SDHMS is no answer (crashed on a SemUidPowerInfo field One UI 9.5 dropped). Any other
#   image keeps it hidden. ONEOS_GUEST_SDHMS=0 hides it.
# - SamsungSmartSuggestions (moneta): Keep storage is unavailable in the guest.
#   The exact Fold8 patch uses the app's own storage fallback for this process.
# ONEOS_GUEST_ONEUI_KEEP_APPS=1 keeps them.
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ "${ONEOS_GUEST_ONEUI_KEEP_APPS:-0}" != 1 ]; then
    SDHMS_ONEUI=0
    sd_img="$ROOTFS/system/priv-app/SamsungDeviceHealthManagerService"
    sd_new="$STAGE/SamsungDeviceHealthManagerService_patched.apk"
    sd_src=$(awk '$1 == "#" && $2 == "oneos-sdhms-source" { print $3; exit }' "$STAGE/guards.txt" 2>/dev/null)
    sd_sum=$(awk '/^#/ { next } $2 == "SamsungDeviceHealthManagerService_patched.apk" { print $1; exit }' "$STAGE/guards.txt" 2>/dev/null)
    if [ "${ONEOS_GUEST_SDHMS:-1}" = 1 ] && [ -n "$sd_src" ] && [ -n "$sd_sum" ] && [ -f "$sd_new" ] && [ ! -L "$sd_img" ] &&
       [ -f "$sd_img/SamsungDeviceHealthManagerService.apk" ] &&
       [ "$(sha256sum "$sd_img/SamsungDeviceHealthManagerService.apk" | cut -d' ' -f1)" = "$sd_src" ] &&
       [ "$(sha256sum "$sd_new" | cut -d' ' -f1)" = "$sd_sum" ] &&
       chmod 644 "$sd_new" && chown 0:0 "$sd_new" && { $BB chcon u:object_r:system_file:s0 "$sd_new" 2>/dev/null || true; } &&
       $BB mount --bind "$sd_new" "$sd_img/SamsungDeviceHealthManagerService.apk"; then
        SDHMS_ONEUI=1
        echo "One UI: guest SamsungDeviceHealthManagerService patched for this phone (SIOP limiters without a hardware table skipped; Device Care's battery usage; ONEOS_GUEST_SDHMS=0 hides it)"
    fi
    for d in "$ROOTFS"/system/priv-app/KnoxGuard "$ROOTFS"/system/priv-app/SamsungDeviceHealthManagerService \
             "$ROOTFS"/system/priv-app/SamsungSmartSuggestions; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        [ "${d##*/}" = SamsungDeviceHealthManagerService ] && [ "$SDHMS_ONEUI" = 1 ] && continue
        # Josh's framework fallback (SemPassStorageManager.getInstance): set oneui95-f8 r3 (beta 1) for the SM-F971B and
        # 7.4.01.9; r4 (beta 2, 0.5.57) for SM-F97* (Fold8 and F8U) and any version (beta 2 has 7.4.01.35).
        if [ "$ONEUI95_FOLD8" = 1 ] && [ "${d##*/}" = SamsungSmartSuggestions ] &&
           case "$(sha256sum "$ROOTFS/system/framework/framework.jar" | cut -d' ' -f1):$(sha256sum "$d/SamsungSmartSuggestions.apk" 2>/dev/null | cut -d' ' -f1)" in
               3a3e65e4a58655f3f77ddf99c7bcc44a0d45c661a245c48024f49e22d7614e86:083ab3ff02b2aa7a92f99e4dd08eae698d71f0d2842e9fb5d065b59a0447f459) [ "${ONEOS_PROFILE:-}" = f8 ] ;;
               8dd42046ad9c722accd8975a6dc8bad336e86cef26930615817a30b8826b09a6:98fb655f9c0cdff1f7175352e73a36c7fa08dbf9ee13ab0e895cabeef72073d2) true ;;
               *) false ;; esac; then
            echo "One UI 9.5: kept SamsungSmartSuggestions with its guest-private storage fallback"
            continue
        fi
        # 0.5.79: sets whose framework_patched*.jar return no SemPassStorageManager to the Moneta process on any
        # model (patches/oneui_moneta_fallback.py) say so in guards.txt; Now Brief and Now Nudge
        # then run on the app's own storage (A36 One UI 9.5 beta 3, 12-16).
        if [ "${d##*/}" = SamsungSmartSuggestions ] &&
           grep -q '^# oneos-moneta-fallback$' "$STAGE/guards.txt" 2>/dev/null; then
            echo "One UI 9.5: kept SamsungSmartSuggestions (Now Brief, Now Nudge) with its app-private storage fallback"
            continue
        fi
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (One UI image: cannot work in a guest; ONEOS_GUEST_ONEUI_KEEP_APPS=1 keeps it)"
    done
fi
# HyperOS (0.5.31): Xiaomi Find Device (com.xiaomi.finddevice, product/priv-app/MiuiFindDevice) works only with
# Xiaomi's own servers and phone hardware; in a session its job held PARTIAL wakelocks for hours
# (FindDeviceJobExecutorWakeLock, the owner's A36 HyperOS 4 Global, 11-20: 14 min of deep sleep in 5.6 h, 20 % lost
# in 2 h with the screen off). Stopped, a job started it again within seconds, and HyperOS refuses to disable a
# system package. Hidden here like the One UI apps below. ONEOS_GUEST_MIUI_FIND_DEVICE=1 keeps it.
# 0.5.32: the China build (hyperos-lhasa) ships the same package as product/priv-app/MIUIFindDeviceCN.
if [ "${ONEOS_GUEST_MIUI_FIND_DEVICE:-0}" != 1 ]; then
    for d in "$ROOTFS"/product/priv-app/MiuiFindDevice "$ROOTFS"/system/product/priv-app/MiuiFindDevice \
             "$ROOTFS"/system/priv-app/MiuiFindDevice "$ROOTFS"/system_ext/priv-app/MiuiFindDevice \
             "$ROOTFS"/product/priv-app/MIUIFindDeviceCN "$ROOTFS"/system/product/priv-app/MIUIFindDeviceCN; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (Xiaomi Find Device held wakelocks for hours; ONEOS_GUEST_MIUI_FIND_DEVICE=1 keeps it)"
    done
fi
# HyperOS: VoIP calls on the VoIP output pair, so the echo canceller has its reference (S26 Ultra 2026-11-29: an
# Instagram call's far end played on the FAST output, the mic ran on VOIP_TX with aec/ns, and the far end heard
# himself on the speaker; One UI puts the same track on VOIP_RX). Xiaomi's audio policy moves a VoIP app's playback
# to VOIP_RX only for the apps in its rule file (libaudiopolicymanagerimpl.so, AudioPolicyFeatureManager:
# /vendor/etc/AudioFeatureConfig.xml, else /data/system/audio/AudioFeatureConfig.xml); a Galaxy's vendor has none,
# so no app ever moved. The guest's /data gets one with the common VoIP apps (format read from the parser:
# AudioPolicyFeature / GlobalConfig EnableRuleEngine / SwitchVoipClient Rule id enabled, Info RuleName PackageName,
# MatchConditions NameCompare UidCompare OutputSampleRate OutputChannelMask, 0 = any). A file without OneOS's
# marker (written by hand) is left alone. ONEOS_GUEST_VOIP_RULES=0: none.
AFC_DIR="$STAGE/data/system/audio"
AFC="$AFC_DIR/AudioFeatureConfig.xml"
if [ "${ONEOS_GUEST_VOIP_RULES:-1}" = 1 ] && [ ! -e /vendor/etc/AudioFeatureConfig.xml ] &&
   { [ -f "$ROOTFS/system_ext/lib64/libaudiopolicymanagerimpl.so" ] || [ -f "$ROOTFS/system/system_ext/lib64/libaudiopolicymanagerimpl.so" ]; } &&
   [ ! -L "$STAGE/data/system" ] && [ ! -L "$AFC_DIR" ] && [ ! -L "$AFC" ] &&
   { [ ! -e "$AFC" ] || grep -q 'OneOS: guest_prepare.sh' "$AFC" 2>/dev/null; }; then
    mkdir -p "$AFC_DIR"
    {
        echo '<?xml version="1.0" encoding="utf-8"?>'
        echo '<!-- OneOS: guest_prepare.sh (VoIP apps on the VoIP output pair; ONEOS_GUEST_VOIP_RULES=0 leaves it out) -->'
        echo '<AudioPolicyFeature>'
        echo '    <GlobalConfig><EnableRuleEngine>true</EnableRuleEngine></GlobalConfig>'
        echo '    <SwitchVoipClient>'
        id=0
        for pkg in com.instagram.android com.instagram.android.piko com.instagram.lite com.instagram.barcelona \
                   com.facebook.orca com.facebook.katana com.facebook.mlite com.facebook.lite \
                   com.whatsapp com.whatsapp.w4b org.telegram.messenger org.telegram.messenger.web org.telegram.plus \
                   org.thunderdog.challegram com.discord com.google.android.apps.tachyon com.google.android.apps.meetings \
                   com.google.android.apps.dynamite com.google.android.gm com.microsoft.teams com.microsoft.skydrive \
                   com.skype.raider us.zoom.videomeetings com.snapchat.android org.thoughtcrime.securesms \
                   com.viber.voip jp.naver.line.android com.tencent.mm com.tencent.mobileqq com.tencent.wemeet.app \
                   com.Slack com.imo.android.imoim com.zhiliaoapp.musically com.ss.android.ugc.trill \
                   com.kakao.talk com.bereal.ft com.truecaller com.google.android.apps.messaging; do
            id=$((id + 1))
            printf '        <Rule id="%d" enabled="true"><Info><RuleName>oneos_%s</RuleName><PackageName>%s</PackageName></Info>' "$id" "$pkg" "$pkg"
            printf '<MatchConditions><OutputName>voip_rx</OutputName><NameCompare>true</NameCompare><UidCompare>true</UidCompare>'
            printf '<OutputSampleRate>0</OutputSampleRate><OutputChannelMask>0</OutputChannelMask></MatchConditions></Rule>\n'
        done
        echo '    </SwitchVoipClient>'
        echo '</AudioPolicyFeature>'
    } > "$AFC.tmp" && mv -f "$AFC.tmp" "$AFC"
    chown 1000:1000 "$AFC_DIR" "$AFC" 2>/dev/null
    chmod 755 "$AFC_DIR"; chmod 644 "$AFC"
    $BB chcon u:object_r:system_data_file:s0 "$AFC_DIR" "$AFC" 2>/dev/null || true
    echo "VoIP calls: $(grep -c '<Rule ' "$AFC") VoIP apps on the VoIP output pair ($AFC, Xiaomi's rule file)"
fi
# HyperOS: every VoIP app's playback on the VoIP output, as stock Android and One UI do. Xiaomi's
# AudioPolicyManager::getOutputForDevices sets AUDIO_OUTPUT_FLAG_VOIP_RX for a voice-call stream only for
# com.tencent.wemeet.app and com.tencent.wework and leaves every other app's FAST request alone (Xiaomi's HAL takes
# its echo reference from any output). Samsung's HAL takes it from the VoIP output only, so an Instagram call on the
# speaker sent the far end his own voice back (S26 Ultra 2026-11-29; One UI put the same track on VOIP_RX). At
# 0x7f320 the "package is wemeet" branch (cbz w0) becomes unconditional (b), so every voice-call stream outside a
# phone call gets VOIP_RX. HyperOS 4 Global OS4.0.5.0's libaudiopolicymanagerdefault.so only, hash-pinned before and
# after; the guest's library, never the phone's. ONEOS_GUEST_VOIP_RX=0: off.
APD="$ROOTFS/system/lib64/libaudiopolicymanagerdefault.so"
APD_OLD=891a5e35785001954459b568f3f9bf96907641e5ffcccaca5571a45180b8e5e2
APD_NEW=0960f4646131567e7c8741d337b48570288c8deee21b322b444ab7109f6b6369
if [ "${ONEOS_GUEST_VOIP_RX:-1}" = 1 ] && [ -f "$APD" ] && [ ! -L "$APD" ] && [ ! -L "$ROOTFS/system/lib64" ] &&
   [ "$($BB sha256sum "$APD" 2>/dev/null | $BB cut -c1-64)" = "$APD_OLD" ]; then
    # Not named .so: the launch refuses a library in the stage that the set's list does not name.
    APP="$STAGE/hyperos_audiopolicy_voip.bin"
    if [ "$($BB sha256sum "$APP" 2>/dev/null | $BB cut -c1-64)" != "$APD_NEW" ]; then
        rm -f "$APP.tmp"
        cp -f "$APD" "$APP.tmp" &&
            $BB printf '\030\000\000\024' | $BB dd of="$APP.tmp" bs=1 seek=520992 count=4 conv=notrunc 2>/dev/null &&
            [ "$($BB sha256sum "$APP.tmp" | $BB cut -c1-64)" = "$APD_NEW" ] && mv -f "$APP.tmp" "$APP" || rm -f "$APP.tmp"
    fi
    if [ "$($BB sha256sum "$APP" 2>/dev/null | $BB cut -c1-64)" = "$APD_NEW" ]; then
        chmod 644 "$APP"
        $BB chcon u:object_r:system_lib_file:s0 "$APP" 2>/dev/null || true
        $BB mount --bind "$APP" "$APD" && echo "VoIP calls: every VoIP app on the VoIP output (patched copy of libaudiopolicymanagerdefault.so)"
    else
        echo "VoIP calls: libaudiopolicymanagerdefault.so patch failed verification; the image's kept"
    fi
fi
# One UI images (0.5.22): the phone's own netd client library. netd is One UI's; One UI 9.5's
# libnetd_client.so speaks a newer fwmarkd protocol (FwmarkClient::send(fd, CmdId, ...)) than
# One UI 9.0's netd reads (FwmarkCommand structs), so every socket bind to a network failed with
# EBADMSG and every DNS query with ENONET: Wi-Fi connected, "Internet not available", then
# NETWORK_SELECTION_PERMANENTLY_DISABLED (A36 run 11). The exported C API is the same.
# 0.5.57: every other image too on a phone with One UI 9.5 (S26 Ultra ebece294, LineageOS 24 on One UI 90500: the
# same EBADMSG on every bind, "Wi-Fi and data don't work"): its netd reads only the newer protocol, which the
# images' Android 17.0 libraries do not speak. One UI's library is used only when every library it needs is in the
# image (it links the platform's libbase/liblog/libc, none of Samsung's); else the image's, said so.
NETD_OUI=$(getprop ro.build.version.oneui)
case "$NETD_OUI" in ''|*[!0-9]*) NETD_OUI=0 ;; esac
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null ||
   { [ "$NETD_OUI" -ge 90500 ] && [ "${ONEOS_GUEST_HOST_NETD_CLIENT:-1}" = 1 ]; }; then
    for b in lib64 lib; do
        g="$ROOTFS/system/$b/libnetd_client.so"
        [ -f "$g" ] && [ -f "/system/$b/libnetd_client.so" ] || continue
        cmp -s "$g" "/system/$b/libnetd_client.so" && continue
        miss=""
        for n in $("$BB" strings "/system/$b/libnetd_client.so" 2>/dev/null | "$BB" grep -E '^lib[A-Za-z0-9_+.-]*\.so$' | "$BB" grep -vx libnetd_client.so | "$BB" sort -u); do
            [ -e "$ROOTFS/system/$b/$n" ] || [ -e "$ROOTFS/apex/com.android.runtime/$b/bionic/$n" ] || miss="$miss $n"
        done
        if [ -n "$miss" ]; then
            echo "!!! netd client: One UI's /system/$b/libnetd_client.so needs$miss, not in the image: the image's kept (One UI $NETD_OUI)"
            continue
        fi
        $BB mount --bind -o ro "/system/$b/libnetd_client.so" "$g" && \
            echo "Bound One UI's /system/$b/libnetd_client.so over the guest's (One UI $NETD_OUI's netd protocol)"
    done
fi
# One UI images (0.5.32): Samsung's Message Guard policy, which One UI's KumihoSync service keeps in /data/system
# and a guest never gets; MessageGuardSync died on it again and again ("/data/system/Kumiho/Kumiho.policy: open
# failed: ENOENT", 4 One UI 9.5 reports, S25 01073ad0). One UI's copy, owner, mode and label kept, when the guest
# has none.
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ -f /data/system/Kumiho/Kumiho.policy ] &&
   [ -d "$STAGE/data/system" ] && [ ! -L "$STAGE/data/system" ] && [ ! -e "$STAGE/data/system/Kumiho/Kumiho.policy" ] &&
   [ ! -L "$STAGE/data/system/Kumiho" ]; then
    if cp -a /data/system/Kumiho "$STAGE/data/system/" 2>/dev/null; then
        echo "Message Guard: One UI's /data/system/Kumiho policy copied for the guest"
    else
        echo "Message Guard: One UI's policy could not be copied"
    fi
fi
# One UI images: Samsung IMS's carrier settings (report d89e341c918e91c7-95ec47cc, Galaxy Z Fold8 SM-F971U on
# Spectrum, a carrier on Verizon's network: "It doesn't send or receive text messages"; the same phone's 0.5.48 report
# 08a69b15807f0554-b828825c has the guest's whole IMS start). Samsung IMS keeps its carrier NV values (SMS_FORMAT,
# sms_over_ip_network_indication, VOLTE_ENABLED, ...) in /efs/sec_efs/ims_nv_<OMC code>_<slot>.xml. /efs is One UI's
# sec_efs partition, which the phone's fstab mounts there; the guest saw only the image's empty /efs folder, so the
# guest's com.sec.imsservice could neither read One UI's file nor make its own ("NvStorage<1>: initDoc: Exception
# occurred! java.io.FileNotFoundException: /efs/sec_efs/ims_nv_CHA_1.xml: open failed: ENOENT"), fell back to 3GPP SMS
# with SMS over IMS off and told the modem so ("IilManager<1>: UpdateImsPreference: SmsFormat=3GPP", "IilIpcMessage:
# smsFormat 0 enableSmsOverIms 0"; One UI on the same SIM: "SmsFormat=3GPP2", "smsFormat 1 enableSmsOverIms 1").
# The guest's telephony then sent every SMS over CS ("SmsDomainSelector: SMS over IP Indication is disabled.",
# "selected domain = SMS_DOMAIN_CS_ONLY") although IMS was registered with smsip, and Verizon's LTE network has no CS
# SMS: nothing went out, nothing came in. Calls worked (VoLTE needs no NV file).
# The guest gets its own /efs: a folder in the staged /data with copies of One UI's ims_nv_*.xml (owner, mode and
# label kept), bound over the image's /efs. One UI's partition is never in the guest, and nothing the guest writes
# reaches it. A file the guest already has is kept (its IMS may have written to it); a SIM One UI never had a file for
# gets one from the guest's own IMS, made from its carrier defaults as on a new phone. Images without an /efs folder
# (AOSP, ColorOS) are left alone. ONEOS_GUEST_EFS=0 leaves it out.
EFS_G="$STAGE/data/oneos_efs"
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ "${ONEOS_GUEST_EFS:-1}" = 1 ]; then
    if [ ! -d "$ROOTFS/efs" ] || [ -L "$ROOTFS/efs" ]; then
        echo "IMS settings: the image has no /efs folder; Samsung IMS keeps its carrier defaults"
    elif [ ! -d /efs/sec_efs ] || [ -L /efs/sec_efs ]; then
        echo "IMS settings: One UI has no /efs/sec_efs; Samsung IMS keeps its carrier defaults"
    elif [ -L "$EFS_G" ] || [ -L "$EFS_G/sec_efs" ] || ! mkdir -p "$EFS_G/sec_efs"; then
        echo "!!! IMS settings: $EFS_G is not a plain folder; the guest's /efs stays the image's empty one"
    else
        efs_n=0 efs_kept=0
        for f in /efs/sec_efs/ims_nv_*.xml; do
            [ -f "$f" ] && [ ! -L "$f" ] || continue
            if [ -e "$EFS_G/sec_efs/${f##*/}" ] || [ -L "$EFS_G/sec_efs/${f##*/}" ]; then
                efs_kept=$((efs_kept + 1))
                continue
            fi
            cp -a "$f" "$EFS_G/sec_efs/" 2>/dev/null && efs_n=$((efs_n + 1))
        done
        # One UI's owner, mode and label on both folders and every file, each session: the staged /data relabel
        # (5b) gives the folder the guest's /data labels.
        for p in /efs /efs/sec_efs; do
            t="$EFS_G${p#/efs}"
            chown "$(stat -c %u:%g "$p")" "$t" 2>/dev/null
            chmod "$(stat -c %a "$p")" "$t" 2>/dev/null
            lab=$(ls -Zd "$p" 2>/dev/null | awk '{print $1}')
            case "$lab" in u:object_r:*) $BB chcon "$lab" "$t" 2>/dev/null ;; esac
        done
        for f in "$EFS_G"/sec_efs/ims_nv_*.xml; do
            [ -f "$f" ] && [ ! -L "$f" ] && [ -f "/efs/sec_efs/${f##*/}" ] || continue
            lab=$(ls -Z "/efs/sec_efs/${f##*/}" 2>/dev/null | awk '{print $1}')
            case "$lab" in u:object_r:*) $BB chcon "$lab" "$f" 2>/dev/null ;; esac
        done
        # Samsung Wallet (A36, One UI 9.5 beta 3, 12-17): its payment framework (com.samsung.android.spayfw) reads
        # each payment trustlet's PIN random from /efs/pfw_data/<trustlet>.dat. The guest's /efs had none ("Cannot
        # load PIN random for TA ... cncc_pay, file /efs/pfw_data/cncc_pay.dat not found"), the cncc_pay trustlet then
        # refused to wrap Wallet's database password ("TZ_wrap failed: cncc_sk_encrypt_wrap error: 0x1:
        # OPTION_WRAP_FOR_SELF failed"), spayfw killed itself and was restarted every few seconds while Wallet was
        # open. The trustlets are the phone's own (its /firmware/image, through One UI's payment HAL), so the files
        # must be One UI's: copied over the guest's each session (owner, mode and label kept), so a reset Wallet on
        # One UI is followed; files only the guest made stay. Live: card enrolment went through, no restarts.
        if [ -d /efs/pfw_data ] && [ ! -L /efs/pfw_data ] && [ "${ONEOS_GUEST_PFW_DATA:-1}" = 1 ] && [ ! -L "$EFS_G/pfw_data" ]; then
            pfw_n=0
            mkdir -p "$EFS_G/pfw_data"
            for f in /efs/pfw_data /efs/pfw_data/*; do
                [ -e "$f" ] && [ ! -L "$f" ] || continue
                t="$EFS_G/pfw_data${f#/efs/pfw_data}"
                if [ -f "$f" ]; then
                    [ -L "$t" ] && continue
                    cp -a "$f" "$t" 2>/dev/null && pfw_n=$((pfw_n + 1)) || continue
                fi
                chown "$(stat -c %u:%g "$f")" "$t" 2>/dev/null
                chmod "$(stat -c %a "$f")" "$t" 2>/dev/null
                lab=$(ls -Zd "$f" 2>/dev/null | awk '{print $1}')
                case "$lab" in u:object_r:*) $BB chcon "$lab" "$t" 2>/dev/null ;; esac
            done
            echo "Samsung Wallet: One UI's payment PIN random files (/efs/pfw_data, $pfw_n) copied into the guest's /efs"
        fi
        if $BB mount --bind "$EFS_G" "$ROOTFS/efs"; then
            $BB mount --make-private "$ROOTFS/efs" 2>/dev/null || true
            echo "IMS settings: the guest's own /efs ($efs_n of One UI's Samsung IMS files /efs/sec_efs/ims_nv_*.xml copied, $efs_kept kept from earlier sessions)"
        else
            echo "!!! IMS settings: could not bind $EFS_G over the image's /efs; Samsung IMS keeps its carrier defaults"
        fi
    fi
fi
# One UI images on a Galaxy A or M phone (0.5.32): the A series' own Samsung Camera (the Galaxy A36's, One UI on
# Android 17, out/samcam_a36_pull) over the image's, as the other systems' sets give A phones samcam_a.tar. The
# image's camera is the S26 Ultra's, and on an A phone's sensors it died at launch in its own tables (A17 48f7d45e:
# "RESOLUTION_4080X3060_60FPS is not registered"; earlier 1010d28b and 911eea3a, each patched around below). The
# set's samcam_a_oneui.tar holds SamsungCamera/ (the APK as Samsung signed it, the image's own signer, and in
# lib/arm64 the five libraries of its 83 that the image lacks); the whole folder is bound over the image's
# /system/priv-app/SamsungCamera, so the image's precompiled oat goes too. The camera's own data (made by the
# image's newer 17.5) is cleared once whenever the camera changes. ONEOS_ONEUI_A_CAMERA=0 keeps the image's.
ONEUI_A_CAMERA=0
OAC_TAR="$STAGE/samcam_a_oneui.tar"
OAC_DIR="$STAGE/samcam_a_oneui"
OAC_DST="$ROOTFS/system/priv-app/SamsungCamera"
if [ "$A17_ON_A16" = 1 ] && [ "$A16_CAMERA" = 0 ]; then
    # Experimental One UI 9.5 on One UI 8 (A17_ON_A16 above): no Samsung Camera at all, neither the A series' nor
    # the image's. An empty read-only tmpfs over the image's folder, as for the One UI apps hidden above, so
    # the package manager never installs it and nothing starts the camera with One UI 9.0's codes.
    if [ -d "$OAC_DST" ] && [ ! -L "$OAC_DST" ]; then
        $BB umount -l "$OAC_DST" 2>/dev/null || true
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$OAC_DST" &&
            echo "Hid guest ${OAC_DST#"$ROOTFS"/} (experimental One UI 9.5 on One UI 8: camera off)" ||
            echo "!!! Experimental One UI 9.5 on One UI 8: could not hide ${OAC_DST#"$ROOTFS"/}"
    fi
fi
# 0.5.35, MediaTek A and M phones: the phone's own Samsung Camera from its One UI, not the A36's. The A36's (a
# Snapdragon phone's) asks the sensor for its staggered HDR, which MediaTek's camera driver refuses (A17 0d249e83,
# 0.5.34: "MtkCam/HalSensor: SENSOR_CMD_SET_SWITCH_TG_FOR_STAGGER error", then every preview frame dropped as a
# buffer error); the phone's own was made for that sensor and chip. One UI's /system/priv-app/SamsungCamera bound
# read-only over the image's; its data cleared once when the camera changes, as below.
# ONEOS_ONEUI_HOST_CAMERA=0 keeps the A36's on these phones too.
HCAM_DIR=/system/priv-app/SamsungCamera
if [ "$A17_ON_A16" != 1 ] && [ "$ONEUI95_TAB_S9_FE" = 1 ] && [ "${TAB_CAM_COMPAT:-0}" = 1 ] && [ "${ONEOS_ONEUI_HOST_CAMERA:-1}" = 1 ] &&
   [ -d "$OAC_DST" ] && [ ! -L "$OAC_DST" ] && [ -f "$HCAM_DIR/SamsungCamera.apk" ] && [ ! -L "$HCAM_DIR/SamsungCamera.apk" ] &&
   [ -f "$GUEST_SYSTEM_EXT/framework/OneOSTabS9FeCamCompat.jar" ] &&
   [ -f "$ROOTFS/system/etc/permissions/worker_wrapper_compat.xml" ] && [ ! -L "$ROOTFS/system/etc/permissions/worker_wrapper_compat.xml" ]; then
    TFC_DIR="$STAGE/tab_s9_fe_cam/SamsungCamera"
    # Keep the APK and its native dependency set in sync. The camera's isolated
    # classloader checks this package's lib/arm64 directory before the guest's
    # /system/lib64, including for the Samsung public libraries in uses-native-library.
    # Stage the host's Samsung camera stacks even when the donor has a same-named
    # library: several donor One UI 9.5 builds contain Armv8.4+ code that SIGILLs on
    # this Armv8.2 tablet. Do not put these replacements in the system lib64 overlay.
    TFC_LIBS_ST="$(for hlib in /system/lib64/*vexfwk*.so /system/lib64/*arcsoft*.so \
        /system/lib64/*camera*.so /system/lib64/*polarr*.so /system/lib64/*quram*.so \
        /system/lib64/*spenocr*.so /system/lib64/*media.samsung.so /system/lib64/*snap.samsung.so \
        /system/lib64/libheifcapture.so /system/lib64/libimage_io.so /system/lib64/libmpbase.so \
        /system/lib64/libpadm.so /system/lib64/libppvdis_wrapper.so /system/lib64/libsccore.so \
        /system/lib64/libsembitmapcolorspace.so /system/lib64/libsemimagecrop.so \
        /system/lib64/libsecultrahdr.so /system/lib64/libsheif.so /system/lib64/libfloatingfeature.so \
        /system/lib64/libexif.so /system/lib64/libmotionphoto_utils.so /system/lib64/libnativecfms.so \
        /system/lib64/libsavsvc.so \
        /system/lib64/libsum*.so /system/lib64/libsume*.so /system/lib64/xmp_toolkit_sdk.so \
        /system/lib64/vexfwk_service_aidl-ndk.so \
        /system/lib64/vendor.samsung.hardware.snap-V3-ndk.so \
        /apex/com.samsung.android.media.imagecodec.system/lib64/libimagecodec.media.quram.so \
        /apex/com.samsung.android.media.imagecodec.system/lib64/libsavscmn.so; do
        [ -f "$hlib" ] || continue
        stat -c '%n:%s:%Y' "$hlib" 2>/dev/null
    done | sort -u | sha256sum | cut -c1-16)"
    TFC_ST="$(stat -c %s:%Y "$HCAM_DIR/SamsungCamera.apk" 2>/dev/null):$TFC_LIBS_ST:host-camera-libs-v3"
    tab_cam_stage_host_libs() {
        for hlib in /system/lib64/*.camera.samsung.so /system/lib64/*.arcsoft.so \
            /system/lib64/*.vexfwk.samsung.so /system/lib64/*.polarr.so /system/lib64/*.quram.so \
            /system/lib64/*.spenocr.samsung.so /system/lib64/*.media.samsung.so \
            /system/lib64/*.snap.samsung.so /system/lib64/libheifcapture.so \
            /system/lib64/libimage_io.so /system/lib64/libmpbase.so /system/lib64/libpadm.so \
            /system/lib64/libppvdis_wrapper.so /system/lib64/libsccore.so \
            /system/lib64/libsembitmapcolorspace.so /system/lib64/libsemimagecrop.so \
            /system/lib64/libsecultrahdr.so /system/lib64/libsheif.so /system/lib64/libfloatingfeature.so \
            /system/lib64/libexif.so /system/lib64/libmotionphoto_utils.so /system/lib64/libnativecfms.so \
            /system/lib64/libsavsvc.so \
            /system/lib64/libsum*.so /system/lib64/libsume*.so /system/lib64/xmp_toolkit_sdk.so \
            /system/lib64/vexfwk_service_aidl-ndk.so \
            /system/lib64/vendor.samsung.hardware.snap-V3-ndk.so \
            /apex/com.samsung.android.media.imagecodec.system/lib64/libimagecodec.media.quram.so \
            /apex/com.samsung.android.media.imagecodec.system/lib64/libsavscmn.so; do
            [ -f "$hlib" ] || continue
            b="${hlib##*/}"
            [ -e "$TFC_DIR/lib/arm64/$b" ] && continue
            cp "$hlib" "$TFC_DIR/lib/arm64/$b" 2>/dev/null || return 1
        done
        # Preserve the previous missing-only fallback for unsuffixed camera helpers
        # such as libtensorflowLite2_11_0_dynamic_camera.so. This deliberately
        # leaves guest core libraries (libcamera_client, graphics, OpenCL, etc.) alone.
        for hlib in /system/lib64/*vexfwk*.so /system/lib64/*arcsoft*.so \
            /system/lib64/*camera*.so /system/lib64/*polarr*.so; do
            [ -f "$hlib" ] || continue
            b="${hlib##*/}"
            [ -e "$TFC_DIR/lib/arm64/$b" ] && continue
            [ -e "$ROOTFS/system/lib64/$b" ] && continue
            cp "$hlib" "$TFC_DIR/lib/arm64/$b" 2>/dev/null || return 1
        done
        # Never override guest /system/lib64 libraries that link Android/One UI
        # platform C++ ABIs: host One UI 9.0 builds reference removed/changed
        # One UI 9.5 symbols (e.g. android::Rect::EMPTY_RECT in
        # libcore2nativeutil.camera.samsung.so -> black preview). Verified clean
        # of Armv8.4+ instructions in guest One UI 9.5 builds.
        # Exception: keep host libsnap_aidl.snap.samsung.so (uses only NDK
        # libbinder_ndk + vendor.samsung.hardware.snap-V3-ndk, no C++ libbinder
        # imports); donor S26U's 9.5 libsnap_aidl redirects Portrait /LFS_11_3
        # to nonexistent /system/lib64/libenn_wrapper_system.so -> SIGSEGV.
        if command -v readelf >/dev/null 2>&1; then
            for b in $(readelf -d "$TFC_DIR/lib/arm64"/*.so 2>/dev/null | $BB awk '
                /^File: / { cur = $2; sub(".*/", "", cur); next }
                cur == "libsnap_aidl.snap.samsung.so" { next }
                /\(NEEDED\)/ && /\[(libgui|libui|libhwui|libstagefright|libstagefright_foundation|libmedia|libmedia_omx|libandroid_runtime|libbinder)\.so\]/ {
                    if (!seen[cur]++) print cur
                }
            '); do
                [ -e "$ROOTFS/system/lib64/$b" ] && rm -f "$TFC_DIR/lib/arm64/$b"
            done
        else
            for p in \
                "$TFC_DIR/lib/arm64/libcore2nativeutil.camera.samsung.so" \
                "$TFC_DIR/lib/arm64/libsurfaceutil.camera.samsung.so" \
                "$TFC_DIR/lib/arm64/libsecimaging.camera.samsung.so" \
                "$TFC_DIR/lib/arm64/libsecimaging_pdk.camera.samsung.so" \
                "$TFC_DIR/lib/arm64/libsecjpeginterface.camera.samsung.so" \
                "$TFC_DIR/lib/arm64/libmotionphoto_jni.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libmotionphoto_utils.so" \
                "$TFC_DIR/lib/arm64/libmotionphoto_utils_jni.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libapex_motionphoto_utils_jni.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libheifcapture.so" \
                "$TFC_DIR/lib/arm64/libheifcapture_jni.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libsemimagecrop.so" \
                "$TFC_DIR/lib/arm64/libsemimagecrop_jni.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libsimba.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libsimba.decoder.media.samsung.so" \
                "$TFC_DIR/lib/arm64/libnativecfms.so" \
                "$TFC_DIR/lib/arm64"/libsum*.so \
                "$TFC_DIR/lib/arm64"/libsume*.so; do
                [ -e "$p" ] || continue
                b="${p##*/}"
                [ -e "$ROOTFS/system/lib64/$b" ] && rm -f "$p"
            done
        fi
        return 0
    }
    if [ "$(cat "$STAGE/tab_s9_fe_cam/.from_host" 2>/dev/null)" != "$TFC_ST" ] || [ ! -f "$TFC_DIR/SamsungCamera.apk" ]; then
        rm -rf "$STAGE/tab_s9_fe_cam" && mkdir -p "$TFC_DIR/lib/arm64" &&
            cp "$HCAM_DIR/SamsungCamera.apk" "$TFC_DIR/SamsungCamera.apk" &&
            tab_cam_stage_host_libs && echo "$TFC_ST" > "$STAGE/tab_s9_fe_cam/.from_host" ||
            echo "!!! Camera: failed to stage host Tab S9 FE SamsungCamera.apk/native libraries"
    fi
    if [ -f "$TFC_DIR/SamsungCamera.apk" ]; then
        chown -R 0:0 "$TFC_DIR"
        chmod 755 "$TFC_DIR" "$TFC_DIR/lib" "$TFC_DIR/lib/arm64" 2>/dev/null
        chmod 644 "$TFC_DIR/SamsungCamera.apk" "$TFC_DIR"/lib/arm64/*.so 2>/dev/null
        $BB chcon -R u:object_r:system_file:s0 "$TFC_DIR" 2>/dev/null || true
        $BB umount -l "$OAC_DST" 2>/dev/null || true
        $BB umount -l "$ROOTFS/system/etc/permissions/worker_wrapper_compat.xml" 2>/dev/null || true
        WWC_XML="$STAGE/data/oneos_worker_wrapper_compat.xml"
        printf '<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <library name="oneos_tab_s9_fe_cam_compat" file="/system_ext/framework/OneOSTabS9FeCamCompat.jar" />\n    <library name="worker_wrapper_compat" file="/system/framework/worker_wrapper_compat.jar" dependency="oneos_tab_s9_fe_cam_compat" />\n    <feature name="com.samsung.android.camera.cameraserviceworker" version="2" />\n</permissions>\n' > "$WWC_XML"
        chown 0:0 "$WWC_XML"; chmod 644 "$WWC_XML"
        $BB chcon u:object_r:system_file:s0 "$WWC_XML" 2>/dev/null || true
        if $BB mount --bind "$TFC_DIR" "$OAC_DST" &&
           $BB mount --bind "$WWC_XML" "$ROOTFS/system/etc/permissions/worker_wrapper_compat.xml"; then
            $BB mount -o remount,bind,ro "$OAC_DST" 2>/dev/null || true
            $BB mount -o remount,bind,ro "$ROOTFS/system/etc/permissions/worker_wrapper_compat.xml" 2>/dev/null || true
            # SamsungCamera opens its camera features and ML models by absolute
            # /system/cameradata and /system/saiv paths. Keep those in sync with
            # this tablet's host camera, rather than the S26 donor's sensor/model set.
            for d in cameradata saiv; do
                host_cam_data="/system/$d"
                guest_cam_data="$ROOTFS/system/$d"
                [ -d "$host_cam_data" ] && [ ! -L "$host_cam_data" ] &&
                    [ -d "$guest_cam_data" ] && [ ! -L "$guest_cam_data" ] || continue
                $BB umount -l "$guest_cam_data" 2>/dev/null || true
                if $BB mount --bind "$host_cam_data" "$guest_cam_data"; then
                    $BB mount --make-rslave "$guest_cam_data" 2>/dev/null || true
                    $BB mount -o remount,bind,ro "$guest_cam_data" 2>/dev/null || true
                    echo "Camera: Tab S9 FE host /system/$d model data bound over donor's"
                else
                    echo "!!! Camera: Tab S9 FE host /system/$d data could not be bound"
                fi
            done
            ONEUI_A_CAMERA=1
            OAC_ID="tab-host:$(sha256sum "$TFC_DIR/SamsungCamera.apk" | cut -c1-16)"
            if [ "$(cat "$STAGE/data/oneos_camera_variant" 2>/dev/null)" != "$OAC_ID" ]; then
                for d in "$STAGE/data/user/0/com.sec.android.app.camera" "$STAGE/data/user_de/0/com.sec.android.app.camera"; do
                    [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "${d:?}"/shared_prefs "${d:?}"/databases "${d:?}"/files "${d:?}"/cache 2>/dev/null
                done
                echo "$OAC_ID" > "$STAGE/data/oneos_camera_variant"
                echo "Camera: the camera's data cleared (another camera than last session)"
            fi
            echo "Camera: Tab S9 FE host SamsungCamera.apk + OneOSTabS9FeCamCompat.jar bound ($(ls "$TFC_DIR/lib/arm64" 2>/dev/null | wc -l) extra host libs)"
        else
            $BB umount -l "$OAC_DST" 2>/dev/null
            $BB umount -l "$ROOTFS/system/etc/permissions/worker_wrapper_compat.xml" 2>/dev/null
            echo "!!! Camera: Tab S9 FE host camera bind failed; falling back to image camera"
        fi
    fi
fi
if [ "$A17_ON_A16" != 1 ] && [ $ONEUI_A_CAMERA = 0 ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ "${ONEOS_ONEUI_A_CAMERA:-1}" = 1 ] &&
   [ "${ONEOS_ONEUI_HOST_CAMERA:-1}" = 1 ] && [ -d "$OAC_DST" ] && [ ! -L "$OAC_DST" ] &&
   [ -f "$HCAM_DIR/SamsungCamera.apk" ] && [ ! -L "$HCAM_DIR" ] && [ ! -L "$HCAM_DIR/SamsungCamera.apk" ]; then
    case "$(getprop ro.product.model):$(getprop ro.soc.manufacturer):$(getprop ro.board.platform)" in
        SM-[AM]*:[Mm]ediatek:*|SM-[AM]*:MediaTek:*|SM-[AM]*:MEDIATEK:*|SM-[AM]*:*:mt[0-9]*)
            $BB umount -l "$OAC_DST" 2>/dev/null || true
            if $BB mount --bind "$HCAM_DIR" "$OAC_DST" && $BB mount -o remount,bind,ro "$OAC_DST" 2>/dev/null; [ -f "$OAC_DST/SamsungCamera.apk" ]; then
                ONEUI_A_CAMERA=1
                OAC_ID="host:$(sha256sum "$HCAM_DIR/SamsungCamera.apk" | cut -c1-16)"
                if [ "$(cat "$STAGE/data/oneos_camera_variant" 2>/dev/null)" != "$OAC_ID" ]; then
                    for d in "$STAGE/data/user/0/com.sec.android.app.camera" "$STAGE/data/user_de/0/com.sec.android.app.camera"; do
                        [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "${d:?}"/shared_prefs "${d:?}"/databases "${d:?}"/files "${d:?}"/cache 2>/dev/null
                    done
                    echo "$OAC_ID" > "$STAGE/data/oneos_camera_variant"
                    echo "Camera: the camera's data cleared (another camera than last session)"
                fi
                echo "Camera: this $(getprop ro.product.model)'s own Samsung Camera (One UI's, $(getprop ro.soc.manufacturer) $(getprop ro.board.platform)) bound over the image's"
            else
                $BB umount -l "$OAC_DST" 2>/dev/null
                echo "!!! Camera: the phone's own camera could not be bound; trying the A series' camera"
            fi ;;
    esac
fi
# 0.5.35: a One UI image on an A or M phone that skips the A series' camera says why (an A17 on 0.5.34,
# report b23c750d, had the set's samcam_a_oneui.tar and no camera line at all).
if [ "$A17_ON_A16" != 1 ] && [ $ONEUI_A_CAMERA = 0 ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    case "$(getprop ro.product.model)" in
        SM-A*|SM-M*)
            if [ "${ONEOS_ONEUI_A_CAMERA:-1}" != 1 ]; then echo "Camera: the A series' camera not used (ONEOS_ONEUI_A_CAMERA=0)"
            elif [ ! -f "$OAC_TAR" ] || [ -L "$OAC_TAR" ]; then echo "Camera: the A series' camera not used: no samcam_a_oneui.tar in the stage ($(ls -l "$OAC_TAR" 2>&1 | cut -c1-120))"
            elif [ ! -d "$OAC_DST" ] || [ -L "$OAC_DST" ]; then echo "Camera: the A series' camera not used: the image has no plain system/priv-app/SamsungCamera folder ($(ls -ld "$OAC_DST" 2>&1 | cut -c1-120))"
            elif [ -L "$OAC_DIR" ]; then echo "Camera: the A series' camera not used: $OAC_DIR is a link"
            fi ;;
    esac
fi
if [ "$A17_ON_A16" != 1 ] && [ $ONEUI_A_CAMERA = 0 ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ "${ONEOS_ONEUI_A_CAMERA:-1}" = 1 ] &&
   [ -f "$OAC_TAR" ] && [ ! -L "$OAC_TAR" ] && [ -d "$OAC_DST" ] && [ ! -L "$OAC_DST" ] && [ ! -L "$OAC_DIR" ]; then
    case "$(getprop ro.product.model)" in
        SM-A*|SM-M*)
            st="$(stat -c %s:%Y "$OAC_TAR")"
            if [ "$(cat "$OAC_DIR/.from_tar" 2>/dev/null)" != "$st" ]; then
                rm -rf "$OAC_DIR" && mkdir -p "$OAC_DIR" && $BB tar -xf "$OAC_TAR" -C "$OAC_DIR" && echo "$st" > "$OAC_DIR/.from_tar" ||
                    echo "Camera: samcam_a_oneui.tar did not unpack"
            fi
            OAC_SRC="$OAC_DIR/SamsungCamera"
            if [ -f "$OAC_SRC/SamsungCamera.apk" ] && [ ! -L "$OAC_SRC" ]; then
                chown -R 0:0 "$OAC_SRC"; chmod 755 "$OAC_SRC" "$OAC_SRC/lib" "$OAC_SRC/lib/arm64" 2>/dev/null
                chmod 644 "$OAC_SRC/SamsungCamera.apk" "$OAC_SRC"/lib/arm64/*.so 2>/dev/null
                $BB chcon -R u:object_r:system_file:s0 "$OAC_SRC" 2>/dev/null || true
                $BB umount -l "$OAC_DST" 2>/dev/null || true
                if $BB mount --bind "$OAC_SRC" "$OAC_DST" && $BB mount -o remount,bind,ro "$OAC_DST" 2>/dev/null; [ -f "$OAC_DST/lib/arm64/libFoodDetector.camera.samsung.so" ]; then
                    ONEUI_A_CAMERA=1
                    OAC_ID="a36:$(sha256sum "$OAC_SRC/SamsungCamera.apk" | cut -c1-16)"
                    if [ "$(cat "$STAGE/data/oneos_camera_variant" 2>/dev/null)" != "$OAC_ID" ]; then
                        for d in "$STAGE/data/user/0/com.sec.android.app.camera" "$STAGE/data/user_de/0/com.sec.android.app.camera"; do
                            [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "${d:?}"/shared_prefs "${d:?}"/databases "${d:?}"/files "${d:?}"/cache 2>/dev/null
                        done
                        echo "$OAC_ID" > "$STAGE/data/oneos_camera_variant"
                        echo "Camera: the camera's data cleared (another camera than last session)"
                    fi
                    echo "Camera: the A series' Samsung Camera (the Galaxy A36's) bound over the image's for this $(getprop ro.product.model)"
                else
                    $BB umount -l "$OAC_DST" 2>/dev/null
                    echo "!!! Camera: the A series' camera could not be bound; the image's own stays"
                fi
            fi ;;
    esac
fi
if [ $ONEUI_A_CAMERA = 0 ] && [ -f "$STAGE/data/oneos_camera_variant" ] && grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null; then
    # Back to the image's camera after an A-series one: its data goes once the same way.
    for d in "$STAGE/data/user/0/com.sec.android.app.camera" "$STAGE/data/user_de/0/com.sec.android.app.camera"; do
        [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "${d:?}"/shared_prefs "${d:?}"/databases "${d:?}"/files "${d:?}"/cache 2>/dev/null
    done
    rm -f "$STAGE/data/oneos_camera_variant"
fi
# One UI images (0.5.22): the image's software features on the phone's hardware features, and
# the phone's camera configuration (A36 run 12: the S26 Ultra's camera app read the S26 Ultra's
# /system/cameradata and crashed on "There is no capability for : 20"; the A36 has other cameras).
# Both are prepared here, in One UI's namespace, and bound in the guest's by guest_start.sh:
# - $STAGE/data/oneos_floating_feature.xml: One UI's /vendor/etc/floating_feature.xml with every
#   SEC_FLOATING_FEATURE_<KEY>=value of $STAGE/oneui_floating_add.txt (the set's, software only)
#   set or added. ONEOS_ONEUI_FLOATING=0 keeps the phone's list as it is.
# - $STAGE/data/oneos_cameradata: a copy of One UI's /system/cameradata.
rm -rf "$STAGE/data/oneos_cameradata" "$STAGE/data/oneos_floating_feature.xml" "$STAGE/data/oneos_system_floating_feature.xml"
if grep -q '^ro.build.version.oneui=' "$ROOTFS/system/build.prop" 2>/dev/null && [ -d "$STAGE/data" ]; then
    # 0.5.32: not on the phone the image was built from (S26 Ultra 9.0 host, ed9a5fe0: its One UI 9.0 cameradata
    # under the image's 9.5 camera, "get : argument is invalid - 90500" in CameraApplication.onCreate): there the
    # image's own cameradata is the camera's, of its own version.
    IMG_MODEL=$(sed -n 's/^ro.product.system.model=//p' "$ROOTFS/system/build.prop" 2>/dev/null | head -n 1)
    HOST_MODEL=$(getprop ro.product.model)
    CAMDATA_OWN=0
    case "$IMG_MODEL:$HOST_MODEL" in
        SM-?????*:SM-?????*) [ "$(echo "$IMG_MODEL" | cut -c1-7)" = "$(echo "$HOST_MODEL" | cut -c1-7)" ] && CAMDATA_OWN=1 ;;
    esac
    [ $CAMDATA_OWN = 1 ] && echo "Camera: this $HOST_MODEL is the image's own model ($IMG_MODEL): the image's /system/cameradata stays"
    if [ $CAMDATA_OWN = 0 ] && [ -d /system/cameradata ] && cp -a /system/cameradata "$STAGE/data/oneos_cameradata" 2>/dev/null; then
        # Shooting modes the image's camera app has no table entry for (One UI 9.5's, on the A36:
        # "There is no matched ShootingModeIdByName with : LIVE_FOCUS_LITE", run 13) are left empty,
        # the answer for "no such mode"; MACRO's mode entry is turned off with it.
        cf="$STAGE/data/oneos_cameradata/camera-feature.xml"
        # Both only for the image's own (S26 Ultra) camera: the A series' one (above) knows the A phones' modes and sizes.
        [ -f "$cf" ] && [ "$ONEUI_A_CAMERA" = 0 ] && sed -i -e 's/="LIVE_FOCUS_LITE"/=""/g' \
            -e '/name="SHOOTING_MODE_MACRO"/{s/back="MACRO"/back=""/;s/enable="true"/enable="false"/}' "$cf"
        # Picture sizes the image's camera app has no entry for (One UI 9.5's knows the 170 below, the
        # RESOLUTION_* of its resolution table; 11-20 report 1010d28b, A17: "getResolution : argument is invalid
        # - 3408x2556", the camera never opened) become the known size of the same shape, the largest not
        # bigger (else the smallest bigger one). Only for the S948B image's app (ro.product.system.model).
        if [ -f "$cf" ] && [ "$ONEUI_A_CAMERA" = 0 ] && grep -q '^ro.product.system.model=SM-S948' "$ROOTFS/system/build.prop" 2>/dev/null; then
            CAMRES="3264x2448 2560x1920 2048x1536 1600x1200 1280x960 640x480 1920x1080 1280x720 352x288 320x240 176x144 3264x1836 2560x1440 2048x1152 2592x1944 1440x1080 4128x3096 4128x2322 1024x576 3840x2160 5312x2988 3984x2988 2976x2976 1072x1072 2448x2448 4608x2592 1440x1440 1920x1440 2592x1458 3344x3344 1936x1936 1920x1920 1088x1088 2576x1932 960x960 4608x3456 4032x3024 4032x2268 2880x2160 3024x3024 2160x2160 1066x800 800x800 1616x1212 1600x900 720x720 3456x3456 1536x1536 720x540 540x540 3088x3088 4032x1960 3264x1592 2224x1080 3648x2052 3648x2736 2736x2736 4032x1908 3968x2232 3968x1880 2280x1080 4608x2184 2288x1080 3216x1528 2640x1288 3216x1808 2640x1488 2944x2208 2640x1980 2208x2208 1968x1968 4032x1800 4032x1816 3968x1784 2400x1080 3216x1448 4000x1800 4000x2252 4000x3000 2992x2992 9248x6936 7680x4320 12000x9000 7296x5472 5888x4416 3840x1644 1920x824 7680x3296 4000x1868 3968x1852 3216x1500 2320x1080 8160x6120 3968x1832 2336x1080 4000x1844 3216x1488 4000x1848 3392x1564 3392x1580 3392x1908 3392x2544 2544x2544 16320x12240 3840x1648 7936x4464 5472x5472 7936x3700 7936x3664 7936x3572 8160x4592 6112x6112 8160x3808 8160x3768 9248x5204 6928x6928 9248x4312 9248x4268 9248x4164 12000x6752 8992x8992 12000x5596 12000x5540 12000x5400 16320x9180 12240x12240 16320x7612 16320x7532 7680x3248 3840x1624 2560x1080 1712x720 7680x2784 3840x1392 2976x1080 1984x720 1920x808 1920x696 4000x1716 3968x1700 4000x1688 4000x1456 3840x2880 5712x4284 5712x3212 4272x4272 5712x2636 7680x2160 3968x1116 3328x936 2240x630 1920x540 4000x1124 3056x1412 3056x1720 3056x2296 2288x2288 1920x2160 3840x4320 4640x3480 4640x2612 3472x3472 4640x2142 4640x1988 3008x2256 3008x1692 2256x2256 3008x1388 4080x3060 960x540"
            if $BB awk -v known="$CAMRES" '
                BEGIN { n = split(known, k, " "); for (i = 1; i <= n; i++) ok[k[i]] = 1 }
                function pick(w, h,    i, a, b, kw, kh, best, ba, up, ua) {
                    best = ""; ba = 0; up = ""; ua = 0
                    for (i = 1; i <= n; i++) { split(k[i], a, "x"); kw = a[1] + 0; kh = a[2] + 0
                        b = kw * h - kh * w; if (b < 0) b = -b; if (b * 100 > kh * h) continue
                        if (kw * kh <= w * h) { if (kw * kh > ba) { ba = kw * kh; best = k[i] } }
                        else if (ua == 0 || kw * kh < ua) { ua = kw * kh; up = k[i] } }
                    return best != "" ? best : up }
                { line = $0; out = ""
                  while (match(line, /value="[0-9]+x[0-9]+"/)) {
                      v = substr(line, RSTART + 7, RLENGTH - 8); split(v, d, "x"); r = v
                      if (!(v in ok)) { r = pick(d[1] + 0, d[2] + 0); if (r == "") r = v; else if (r != v) changed++ }
                      out = out substr(line, 1, RSTART - 1) "value=\"" r "\""; line = substr(line, RSTART + RLENGTH) }
                  print out line }
                END { print changed + 0 > "/dev/stderr" }' "$cf" > "$cf.tmp" 2> "$cf.n" && [ -s "$cf.tmp" ]; then
                mv -f "$cf.tmp" "$cf"; echo "Camera: $(cat "$cf.n") picture sizes the image's camera app does not know set to its nearest of the same shape"
            else
                rm -f "$cf.tmp"
            fi
            rm -f "$cf.n"
        fi
        chown -R 0:0 "$STAGE/data/oneos_cameradata"; chmod -R go-w "$STAGE/data/oneos_cameradata"
        echo "Camera: One UI's /system/cameradata copied for the guest ($(ls "$STAGE/data/oneos_cameradata" | wc -l) entries)"
    fi
    FF_ADD="$STAGE/oneui_floating_add.txt"
    if [ "${ONEOS_ONEUI_FLOATING:-1}" = 1 ] && [ -f "$FF_ADD" ] && [ -f /vendor/etc/floating_feature.xml ]; then
        if awk -v addf="$FF_ADD" '
            BEGIN { while ((getline l < addf) > 0) { if (l ~ /^SEC_FLOATING_FEATURE_[A-Z0-9_]+=/) { k = substr(l, 1, index(l, "=") - 1); v = substr(l, index(l, "=") + 1); add[k] = v; order[++n] = k } } }
            { line = $0
              if (match(line, /<SEC_FLOATING_FEATURE_[A-Z0-9_]+>/)) { k = substr(line, RSTART + 1, RLENGTH - 2)
                  if (k in add) { sub(/>.*</, ">" add[k] "<", line); done[k] = 1 } }
              if (line ~ /<\/SecFloatingFeatureSet>/) { for (i = 1; i <= n; i++) if (!(order[i] in done)) print "    <" order[i] ">" add[order[i]] "</" order[i] ">" }
              print line }' /vendor/etc/floating_feature.xml > "$STAGE/data/oneos_floating_feature.xml.tmp" &&
           grep -q '</SecFloatingFeatureSet>' "$STAGE/data/oneos_floating_feature.xml.tmp"; then
            mv -f "$STAGE/data/oneos_floating_feature.xml.tmp" "$STAGE/data/oneos_floating_feature.xml"
            chown 0:0 "$STAGE/data/oneos_floating_feature.xml"; chmod 644 "$STAGE/data/oneos_floating_feature.xml"
            echo "Floating features: One UI's list with $(grep -c '^SEC_FLOATING_FEATURE_' "$FF_ADD") software features of the image ($(grep -c '<SEC_FLOATING_FEATURE_' "$STAGE/data/oneos_floating_feature.xml") in all)"
        else
            rm -f "$STAGE/data/oneos_floating_feature.xml.tmp"
            echo "!!! Floating features: merge failed, the guest keeps One UI's list"
        fi
    fi
    # The image's own /system/etc/floating_feature.xml (MysticGSI keeps the S26 Ultra's there, and the
    # guest's framework reads it) names the S26 Ultra's cameras: SEC_FLOATING_FEATURE_CAMERA_CONFIG_CAMID_TELE2
    # 54, TELE 52, WIDE 56, UW 58. A phone without one of them took the S26 Ultra's (11-19 report 911eea3a,
    # S23: "There is no capability for : 54", the second telephoto's zoom, the camera closed). Every
    # SEC_FLOATING_FEATURE_CAMERA_* line of that list becomes the phone's own (removed where the phone has
    # none); the software ones of $FF_ADD stay the image's. Bound by guest_start.sh.
    SFF="$ROOTFS/system/etc/floating_feature.xml"
    PFF=/system/etc/floating_feature.xml
    grep -q '<SEC_FLOATING_FEATURE_CAMERA_' "$PFF" 2>/dev/null || PFF=/vendor/etc/floating_feature.xml
    if [ "${ONEOS_ONEUI_FLOATING:-1}" = 1 ] && [ -f "$SFF" ] && grep -q '<SEC_FLOATING_FEATURE_CAMERA_' "$PFF" 2>/dev/null; then
        if awk -v pf="$PFF" -v addf="$FF_ADD" '
            BEGIN { while ((getline l < pf) > 0) if (match(l, /<SEC_FLOATING_FEATURE_CAMERA_[A-Z0-9_]+>/)) {
                        k = substr(l, RSTART + 1, RLENGTH - 2); if (!(k in cam)) order[++n] = k; cam[k] = l }
                    while ((getline l < addf) > 0) if (l ~ /^SEC_FLOATING_FEATURE_CAMERA_[A-Z0-9_]+=/) keep[substr(l, 1, index(l, "=") - 1)] = 1
                        else if (l ~ /^SEC_FLOATING_FEATURE_[A-Z0-9_]+=/) { k = substr(l, 1, index(l, "=") - 1); if (!(k in sw)) sworder[++m] = k; sw[k] = substr(l, index(l, "=") + 1) } }
            { line = $0
              if (match(line, /<SEC_FLOATING_FEATURE_CAMERA_[A-Z0-9_]+>/)) { k = substr(line, RSTART + 1, RLENGTH - 2)
                  if (!(k in keep)) { if (k in cam) { print cam[k]; done[k] = 1 }; next } }
              else if (match(line, /<SEC_FLOATING_FEATURE_[A-Z0-9_]+>/)) { k = substr(line, RSTART + 1, RLENGTH - 2)
                  if (k in sw) { sub(/>.*</, ">" sw[k] "<", line); swdone[k] = 1 } }
              if (line ~ /<\/SecFloatingFeatureSet>/) {
                  for (i = 1; i <= n; i++) if (!(order[i] in done) && !(order[i] in keep)) print cam[order[i]]
                  for (i = 1; i <= m; i++) if (!(sworder[i] in swdone)) print "    <" sworder[i] ">" sw[sworder[i]] "</" sworder[i] ">" }
              print line }' "$SFF" > "$STAGE/data/oneos_system_floating_feature.xml.tmp" &&
           grep -q '</SecFloatingFeatureSet>' "$STAGE/data/oneos_system_floating_feature.xml.tmp"; then
            mv -f "$STAGE/data/oneos_system_floating_feature.xml.tmp" "$STAGE/data/oneos_system_floating_feature.xml"
            chown 0:0 "$STAGE/data/oneos_system_floating_feature.xml"; chmod 644 "$STAGE/data/oneos_system_floating_feature.xml"
            echo "Floating features: the image's /system/etc list with the phone's $(grep -c '<SEC_FLOATING_FEATURE_CAMERA_' "$PFF") camera lines ($PFF)"
        else
            rm -f "$STAGE/data/oneos_system_floating_feature.xml.tmp"
            echo "!!! Floating features: the image's /system/etc list not rewritten"
        fi
    fi
    # The fingerprint sensor and the panel are the phone's too (12-03): the image's list says the S26 Ultra's
    # BIOAUTH_CONFIG_FINGERPRINT_FEATURES=ultrasonic_display_phone and LCD_CONFIG_LOCAL_HBM=0, and the guest's
    # framework reads this list, so on the A36 (optical_display_phone, local HBM 1) One UI 9.5 never lit the spot
    # under the finger and every capture was too dark; enrolment never progressed. With the phone's two values, live on
    # the A36: enrolment and unlock as in One UI. The F8U's side key (capacitive_powerkey_phone) was read as ultrasonic
    # the same way. Every SEC_FLOATING_FEATURE_BIOAUTH_* and _LCD_* line of the phone's lists (vendor, then system)
    # replaces the image's or is added; keys the phone does not have stay the image's.
    if [ "${ONEOS_ONEUI_FLOATING:-1}" = 1 ] && [ -f "$SFF" ]; then
        SFO="$STAGE/data/oneos_system_floating_feature.xml"
        [ -f "$SFO" ] || { cp "$SFF" "$SFO" && chown 0:0 "$SFO" && chmod 644 "$SFO"; }
        if [ -f "$SFO" ] && awk -v vf=/vendor/etc/floating_feature.xml -v sf=/system/etc/floating_feature.xml '
            function take(f,   l, k) { while ((getline l < f) > 0) if (match(l, /<SEC_FLOATING_FEATURE_(BIOAUTH|LCD)_[A-Z0-9_]+>/)) {
                    k = substr(l, RSTART + 1, RLENGTH - 2); if (!(k in hw)) order[++n] = k; hw[k] = l } }
            BEGIN { take(vf); take(sf) }
            { line = $0
              if (match(line, /<SEC_FLOATING_FEATURE_(BIOAUTH|LCD)_[A-Z0-9_]+>/)) { k = substr(line, RSTART + 1, RLENGTH - 2)
                  if (k in hw) { print hw[k]; done[k] = 1; next } }
              if (line ~ /<\/SecFloatingFeatureSet>/) for (i = 1; i <= n; i++) if (!(order[i] in done)) print hw[order[i]]
              print line }' "$SFO" > "$SFO.tmp" && grep -q '</SecFloatingFeatureSet>' "$SFO.tmp"; then
            cat "$SFO.tmp" > "$SFO"
            echo "Floating features: the phone's fingerprint and panel lines in the image's /system/etc list ($(grep -o 'FINGERPRINT_FEATURES>[a-z_]*' "$SFO" | cut -d'>' -f2), local HBM $(grep -o 'LCD_CONFIG_LOCAL_HBM>[0-9]*' "$SFO" | cut -d'>' -f2))"
        else
            echo "!!! Floating features: the phone's fingerprint and panel lines not carried over"
        fi
        rm -f "$SFO.tmp"
    fi
fi
# The S26 Ultra donor does not describe the Fold8's cover or wide inner screen.
# Home (TouchWizHome 18.5.00.113) reads the FOLD and LANDSCAPE_FOLD flags before
# choosing separate cover/main layouts. Keep its native mirroring preference.
# Both floating feature files can supply defaults, so give them the same values
# derived from the Fold8. The 20271 floor and the optional ProScan capability
# apply to this guest only and preserve the donor's other scanner solutions.
if case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac && [ "$FORM" = fold ] &&
   [ "${ONEOS_ONEUI_FLOATING:-1}" = 1 ] &&
   grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' "$ROOTFS/system/build.prop" 2>/dev/null; then
    oneui95_fold8_features() {
        local input="$1" output="$2" scanner="$3"
        awk -v scanner="$scanner" '
            function set_feature(key, value) {
                if (!(key in values)) order[++count] = key
                values[key] = value
            }
            function read_feature(line,    tag) {
                if (!match(line, /<SEC_FLOATING_FEATURE_[A-Z0-9_]+>/)) return ""
                tag = substr(line, RSTART + 1, RLENGTH - 2)
                content = substr(line, RSTART + RLENGTH)
                sub(/<.*/, "", content)
                return tag
            }
            function print_feature(key) {
                print "    <" key ">" values[key] "</" key ">"
            }
            BEGIN {
                fold = "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_FOLDABLE_TYPE_FOLD"
                wide = "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_FOLDABLE_TYPE_LANDSCAPE_FOLD"
                half = "SEC_FLOATING_FEATURE_FRAMEWORK_SUPPORT_HALF_FOLDED_MODE"
                sip = "SEC_FLOATING_FEATURE_SIP_CONFIG_FOLD_UX_VERSION"
                taskbar = "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_TASKBAR"
                wallpaper = "SEC_FLOATING_FEATURE_LOCKSCREEN_CONFIG_WALLPAPER_STYLE"
                brand = "SEC_FLOATING_FEATURE_SETTINGS_CONFIG_BRAND_NAME"
                statusbar = "SEC_FLOATING_FEATURE_SYSTEMUI_CONFIG_STATUSBAR_CONTAINER_POSITION"
                navigation = "SEC_FLOATING_FEATURE_FRAMEWORK_CONFIG_NAVIGATION_BAR_THEME"
                subdisplay = "SEC_FLOATING_FEATURE_LOCKSCREEN_CONFIG_SUBDISPLAY_POLICY"
                camera_indicator = "SEC_FLOATING_FEATURE_LOCKSCREEN_CONFIG_PUNCHHOLE_VI"
                ai = "SEC_FLOATING_FEATURE_COMMON_CONFIG_AI_VERSION"
                scan = "SEC_FLOATING_FEATURE_CAMERA_DOCUMENTSCAN_SOLUTIONS"
                separator = "SEC_FLOATING_FEATURE_AUDIO_CONFIG_MULTISOURCE_SEPARATOR"
                call_audio = "SEC_FLOATING_FEATURE_AUDIO_CONFIG_AUDIO_ERASER"
                set_feature(call_audio, "VOICE")
                set_feature(ai, "20271")
            }
            FILENAME != ARGV[3] {
                key = read_feature($0)
                if ((key == fold || key == wide || key == half || key == taskbar) && content == "TRUE")
                    set_feature(key, content)
                if (key == sip && content ~ /^[0-9]+$/ && content + 0 > 0)
                    set_feature(key, content)
                if (key == wallpaper && content ~ /^[A-Z0-9_,]+$/ && content ~ /(^|,)LID(,|$)/)
                    set_feature(key, content)
                if (key == brand && content ~ /^Galaxy Z Fold8( [A-Za-z0-9 ]+)?$/)
                    set_feature(key, content)
                if ((key == statusbar || key == subdisplay) && content ~ /^[A-Za-z0-9_,]+$/)
                    set_feature(key, content)
                if (key == navigation && content ~ /^[A-Za-z0-9_|]+$/)
                    set_feature(key, content)
                if (key == separator && content ~ /^[A-Za-z0-9_.,{} ]+$/)
                    host_separator = content
                if (key == camera_indicator && content ~ /^[A-Za-z0-9_.,:]+$/)
                    set_feature(key, content)
                next
            }
            {
                key = read_feature($0)
                if (key == ai && content ~ /^[0-9]+$/ && content + 0 > values[ai] + 0)
                    set_feature(key, content)
                if (key == scan && scanner && content ~ /^[A-Z0-9_,]+$/) {
                    if (content !~ /(^|,)DOC_TYPE_DETECTOR(,|$)/)
                        set_feature(key, content ",DOC_TYPE_DETECTOR")
                }
                if (key == separator) {
                    if (content != "")
                        has_separator = 1
                    else if (host_separator != "")
                        next
                }
                if (key in values) {
                    if (!(key in written)) print_feature(key)
                    written[key] = 1
                    next
                }
                if ($0 ~ /<\/SecFloatingFeatureSet>/) {
                    if (!has_separator && host_separator != "") {
                        values[separator] = host_separator
                        print_feature(separator)
                    }
                    for (i = 1; i <= count; i++)
                        if (!(order[i] in written)) print_feature(order[i])
                    closed = 1
                }
                print
            }
            # The wide inner screen (LANDSCAPE_FOLD) belongs to the Fold8 alone: the F8U does not declare it, and requiring it
            # left every F8U session without the profile (12-02: no fold mode, squeezed cover tiles, black wallpaper).
            END { if (!closed || !(fold in values)) exit 1 }
        ' /vendor/etc/floating_feature.xml /system/etc/floating_feature.xml "$input" > "$output"
    }
    f8_vendor="$STAGE/data/oneos_floating_feature.xml"
    f8_system="$STAGE/data/oneos_system_floating_feature.xml"
    f8_scanner=0
    [ ! -f "$ROOTFS/system/priv-app/VexScanner/VexScanner.apk" ] || f8_scanner=1
    if [ -s "$f8_vendor" ] && [ -s "$f8_system" ] &&
       oneui95_fold8_features "$f8_vendor" "$f8_vendor.f8" "$f8_scanner" &&
       oneui95_fold8_features "$f8_system" "$f8_system.f8" "$f8_scanner" &&
       chown 0:0 "$f8_vendor.f8" "$f8_system.f8" &&
       chmod 644 "$f8_vendor.f8" "$f8_system.f8"; then
        mv -f "$f8_vendor.f8" "$f8_vendor" && mv -f "$f8_system.f8" "$f8_system" &&
            echo "Floating features: Fold8 profile ($(grep -c -E 'FOLDABLE_TYPE_LANDSCAPE_FOLD>TRUE' "$f8_vendor") wide inner screen flag), AI 20271 floor (Vex Scanner present: $f8_scanner)"
    else
        echo "!!! Floating features: could not apply the Fold8 profile to both files"
    fi
    rm -f "$f8_vendor.f8" "$f8_system.f8"
fi
# Galaxy Tabs on One UI 9.5 (generalized from Tab S9 FE PR #371 to all Galaxy Tabs):
# Preserve the tablet's floating features (Taskbar, brand name, navbar theme, LCD
# panel flags, and tablet/S-Pen HoneyBoard SIP flags) in both floating feature files, plus the
# 20271 AI version floor (like Fold8).
# Note: Do NOT bind host framework-res__gts*__auto_generated_rro_product.apk over
# S26 Ultra's m3qxxx product RRO: One UI 9.5's BrightnessMappingStrategy.create() requires
# config_screenBrightnessNitsPrivacy (size 257), which One UI 9.0's tablet RROs lack.
if [ "$ONEUI95_TAB" = 1 ]; then
    # Declare com.samsung.feature.device_category_tablet instead of phone: HoneyBoard (and
    # other One UI 9.5 Samsung apps) gate tablet layouts/keyboard proportions on
    # PackageManager.hasSystemFeature("com.samsung.feature.device_category_tablet").
    T9_CAT_H=/system/etc/permissions/com.samsung.feature.device_category_tablet.xml
    T9_CAT_G="$ROOTFS/system/etc/permissions/com.samsung.feature.device_category_phone.xml"
    if [ -f "$T9_CAT_H" ] && [ ! -L "$T9_CAT_H" ] && [ -f "$T9_CAT_G" ] && [ ! -L "$T9_CAT_G" ]; then
        $BB umount -l "$T9_CAT_G" 2>/dev/null || true
        if $BB mount --bind "$T9_CAT_H" "$T9_CAT_G"; then
            $BB mount -o remount,bind,ro "$T9_CAT_G" 2>/dev/null || true
            echo "One UI 9.5: bound com.samsung.feature.device_category_tablet.xml over phone feature XML"
        else
            $BB umount -l "$T9_CAT_G" 2>/dev/null || true
            echo "!!! One UI 9.5: could not bind tablet device_category feature XML"
        fi
    fi
    # Clear HoneyBoard data once when switching back from host HoneyBoard (or switching into tablet
    # category for the first time) so Room DB and cached phone dimensions reset cleanly.
    HB_MARKER="tablet-cat-v1"
    if [ -f "$STAGE/data/oneos_honeyboard_variant" ] &&
       [ "$(cat "$STAGE/data/oneos_honeyboard_variant" 2>/dev/null)" != "$HB_MARKER" ] ||
       [ ! -f "$STAGE/data/oneos_honeyboard_variant" ]; then
        for d in "$STAGE/data/user/0/com.samsung.android.honeyboard" "$STAGE/data/user_de/0/com.samsung.android.honeyboard"; do
            [ -d "$d" ] && [ ! -L "$d" ] && rm -rf "${d:?}"/shared_prefs "${d:?}"/databases "${d:?}"/cache "${d:?}"/files 2>/dev/null
        done
        echo "$HB_MARKER" > "$STAGE/data/oneos_honeyboard_variant"
        echo "Keyboard: cleared HoneyBoard data for One UI 9.5 tablet category"
    fi
    if [ "${ONEOS_ONEUI_FLOATING:-1}" = 1 ]; then
        oneui95_tab_features() {
            local input="$1" output="$2"
            awk '
                function set_feature(key, value) {
                    if (!(key in values)) order[++count] = key
                    values[key] = value
                }
                function read_feature(line,    tag) {
                    if (!match(line, /<SEC_FLOATING_FEATURE_[A-Z0-9_]+>/)) return ""
                    tag = substr(line, RSTART + 1, RLENGTH - 2)
                    content = substr(line, RSTART + RLENGTH)
                    sub(/<.*/, "", content)
                    return tag
                }
                function print_feature(key) {
                    print "    <" key ">" values[key] "</" key ">"
                }
                BEGIN {
                    taskbar = "SEC_FLOATING_FEATURE_LAUNCHER_SUPPORT_TASKBAR"
                    brand = "SEC_FLOATING_FEATURE_SETTINGS_CONFIG_BRAND_NAME"
                    navigation = "SEC_FLOATING_FEATURE_FRAMEWORK_CONFIG_NAVIGATION_BAR_THEME"
                    ai = "SEC_FLOATING_FEATURE_COMMON_CONFIG_AI_VERSION"
                    set_feature(ai, "20271")
                }
                FILENAME != ARGV[3] {
                    key = read_feature($0)
                    if (key == "") next
                    if (key == taskbar && content == "TRUE")
                        set_feature(key, content)
                    else if (key == brand && content ~ /^Galaxy Tab/)
                        set_feature(key, content)
                    else if (key == navigation && content ~ /^[A-Za-z0-9_|]+$/)
                        set_feature(key, content)
                    else if (key ~ /^SEC_FLOATING_FEATURE_LCD_CONFIG_/ || key ~ /^SEC_FLOATING_FEATURE_SIP_/)
                        set_feature(key, content)
                    next
                }
                {
                    key = read_feature($0)
                    if (key == ai && content ~ /^[0-9]+$/ && content + 0 > values[ai] + 0)
                        set_feature(key, content)
                    if (key in values) {
                        if (!(key in written)) print_feature(key)
                        written[key] = 1
                        next
                    }
                    if ($0 ~ /<\/SecFloatingFeatureSet>/) {
                        for (i = 1; i <= count; i++)
                            if (!(order[i] in written)) print_feature(order[i])
                        closed = 1
                    }
                    print
                }
                END { if (!closed) exit 1 }
            ' /vendor/etc/floating_feature.xml /system/etc/floating_feature.xml "$input" > "$output"
        }
        t9_vendor="$STAGE/data/oneos_floating_feature.xml"
        t9_system="$STAGE/data/oneos_system_floating_feature.xml"
        if [ -s "$t9_vendor" ] && [ -s "$t9_system" ] &&
           oneui95_tab_features "$t9_vendor" "$t9_vendor.t9" &&
           oneui95_tab_features "$t9_system" "$t9_system.t9" &&
           chown 0:0 "$t9_vendor.t9" "$t9_system.t9" &&
           chmod 644 "$t9_vendor.t9" "$t9_system.t9"; then
            mv -f "$t9_vendor.t9" "$t9_vendor" && mv -f "$t9_system.t9" "$t9_system" &&
                echo "Floating features: Galaxy Tab tablet, LCD, HoneyBoard SIP and AI 20271 floor applied"
        else
            echo "!!! Floating features: could not apply the Galaxy Tab profile to both files"
        fi
        rm -f "$t9_vendor.t9" "$t9_system.t9"
    fi
fi
# The phone's eSIM chip is shared hardware, and an eSIM manager (LPA) in the
# guest drives it directly: Pixel's EuiccGoogle opens the chip's ISD-R channel
# itself (run 43). A guest factory reset with "Erase eSIMs", Reset mobile
# network settings with "Erase downloaded SIMs", Erase SIM in the guest's SIM
# settings, or Find My Device's remote erase once a Google account is signed
# in, would delete One UI's eSIM profiles for good (the BCB and FRP guards
# stop the rest of such a wipe, not this part). Without an LPA the guest still
# uses the eSIM One UI left enabled (the modem runs it like a SIM card: calls,
# SMS, data); it cannot download, switch or erase profiles, and Settings hides
# those options. Every Euicc* app folder but RROs and permission-only
# packages: Pixel's product EuiccGoogle and system_ext EuiccSupportPixel-P23,
# the Find X9 Ultra's my_product EuiccOplus (the Find N6 has none).
# ONEOS_GUEST_ESIM_MANAGER=1 keeps them.
if [ "${ONEOS_GUEST_ESIM_MANAGER:-0}" != 1 ]; then
    for d in "$ROOTFS"/system/priv-app/Euicc* "$ROOTFS"/system/app/Euicc* \
             "$GUEST_PRODUCT"/priv-app/Euicc* "$GUEST_PRODUCT"/app/Euicc* \
             "$GUEST_SYSTEM_EXT"/priv-app/Euicc* "$GUEST_SYSTEM_EXT"/app/Euicc* \
             "$ROOTFS"/my_*/priv-app/Euicc* "$ROOTFS"/my_*/app/Euicc*; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        case ${d##*/} in *Overlay|*Permissions) continue ;; esac
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (eSIM manager: the eSIM chip is One UI's; ONEOS_GUEST_ESIM_MANAGER=1 keeps it)"
    done
fi
# vivo OriginOS (MediaTek build): MediaTek's telephony helpers talk only to
# MediaTek's vendor (mtkradioex, atcid, the IMS data channel and capability
# control), which a Samsung phone does not have; each retries once a second for
# the whole session. MediaTek's IMS too: it starts only with
# persist.vendor.ims_support=1 (vivo's vendor) and, when bound, waits 3 x 5 s per
# SIM for its service. With Samsung's IMS in the guest (ONEOS_GUEST_SEC_IMS=1, the
# thirteenth CN run's plan for SMS) it stays hidden as well: com.mediatek.ims is a
# persistent app in the phone process that declares the MMTEL, emergency MMTEL and
# RCS features, so the guest's ImsResolver would bind it as the device's IMS
# service at every start before the UI activator moves both slots to Samsung's;
# every session that worked so far ran without it. ONEOS_GUEST_MTK_TELEPHONY=1 keeps them.
if [ "${ONEOS_GUEST_MTK_TELEPHONY:-0}" != 1 ] && [ -e "$ROOTFS/system/framework/vivo-telephony-common-platform-ex.jar" ]; then
    for n in MtkTelephonyAssist MtkCapCtrl DataChannelService AtciService ImsService; do
        d="$GUEST_SYSTEM_EXT/priv-app/$n"
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (MediaTek's vendor only; ONEOS_GUEST_MTK_TELEPHONY=1 keeps it)"
    done
fi
# vivo OriginOS: Vivo3rdAlgoService waits for vivo's IVASAlgoProvider HAL and never
# finishes starting (seventh run: ANR, killed and started again, five times), and
# vdfs keeps asking init for vivo's vdfs daemon, which One UI's init refuses.
# ONEOS_GUEST_VIVO_EXTRAS=1 keeps them.
if [ "${ONEOS_GUEST_VIVO_EXTRAS:-0}" != 1 ] && [ -e "$ROOTFS/system/framework/vivo-services.jar" ]; then
    for d in "$ROOTFS/system/app/Vivo3rdAlgoService" "$ROOTFS/system/app/vdfs"; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (needs vivo's own HAL or daemon; ONEOS_GUEST_VIVO_EXTRAS=1 keeps it)"
    done
fi
# vivo's setup wizard (com.vivo.setupwizard) is a HOME activity until it finishes
# itself, so marking setup done (above) did not stop it: the sixth CN run opened it
# again, at its terms page. Hidden while setup is marked done; vivo's launcher is
# then the home. ONEOS_GUEST_VIVO_SETUP=1 keeps it (and the setup).
if [ "${ONEOS_GUEST_VIVO_SETUP:-0}" != 1 ] && [ -e "$ROOTFS/system/framework/vivo-services.jar" ]; then
    d="$ROOTFS/system/priv-app/SetupWizard"
    if [ -d "$d" ] && [ ! -L "$d" ] && [ -f "$d/SetupWizard.apk" ] &&
       $BB unzip -p "$d/SetupWizard.apk" AndroidManifest.xml 2>/dev/null | tr -d '\0' | grep -aq "com.vivo.setupwizard"; then
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" &&
            echo "Hid guest ${d#"$ROOTFS"/} (vivo's setup wizard; setup is marked done; ONEOS_GUEST_VIVO_SETUP=1 keeps it)"
    fi
fi
# HyperOS Global (11-19 A36 test, OS4.0.5.0 hongkong): Google's setup wizard and Xiaomi's Provision
# both answer the setup intent ("There should probably be exactly one setup wizard; found 2"), so
# Android names none, the setup-only permissions (NETWORK_SETUP_WIZARD) go to nobody, and Google's
# wizard, the one that opens, died at its Wi-Fi page ("SecurityException: WifiService: Permission
# denied ... does not have nearby devices permission", 10 times): setup could not get past Wi-Fi.
# Provision's DefaultActivity is the no-wizard fallback; hidden when Google's wizard is there.
# ONEOS_GUEST_MIUI_PROVISION=1 keeps it.
if [ "${ONEOS_GUEST_MIUI_PROVISION:-0}" != 1 ]; then
    for se in "$ROOTFS/system/system_ext" "$ROOTFS/system_ext"; do
        d="$se/priv-app/Provision"
        [ -d "$d" ] && [ ! -L "$d" ] && [ -f "$d/Provision.apk" ] && [ -d "$se/priv-app/SetupWizard" ] || continue
        { [ -e "$se/framework/miui-services.jar" ] || [ -e "$ROOTFS/system/framework/miui-services.jar" ]; } || continue
        $BB unzip -p "$d/Provision.apk" AndroidManifest.xml 2>/dev/null | tr -d '\0' | grep -aq "com.android.provision" || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" &&
            echo "Hid guest ${d#"$ROOTFS"/} (Xiaomi's fallback setup next to Google's wizard: one setup wizard; ONEOS_GUEST_MIUI_PROVISION=1 keeps it)"
        break
    done
fi
# HyperOS Global's screen recorder (11-19 A36 test: "screenrecorder keeps crashing"): it is installed from
# /product/data-app, so as an updatable app, and Android 15+ grants a platform-signed app outside the system
# partitions the platform's signature permissions only when a <signature-permissions> allowlist names it.
# Xiaomi's lists in the image do not (its entry is in a partition a Galaxy does not have), so its floating
# control died: "DisplayPolicy: uid ... does not have android.permission.INTERNAL_SYSTEM_WINDOW". Its own
# requested signature permissions are added to a copy of Xiaomi's voiceassist list, bound over it.
# ONEOS_GUEST_MIUI_SIGPERMS=0 leaves the image's lists alone.
SIGL=""
for f in "$ROOTFS/system/product/etc/permissions/signature-permissions-voiceassist.xml" "$ROOTFS/product/etc/permissions/signature-permissions-voiceassist.xml"; do
    [ -f "$f" ] && [ ! -L "$f" ] && { SIGL=$f; break; }
done
if [ "${ONEOS_GUEST_MIUI_SIGPERMS:-1}" = 1 ] && [ -n "$SIGL" ] && grep -q '</permissions>' "$SIGL" &&
   ! grep -q 'package="com.miui.screenrecorder"' "$SIGL" &&
   { [ -d "$ROOTFS/system/product/data-app/MIUIScreenRecorder" ] || [ -d "$ROOTFS/product/data-app/MIUIScreenRecorder" ]; }; then
    SIGC="$STAGE/data/oneos_sigperms_voiceassist.xml"
    {
        sed '/<\/permissions>/d' "$SIGL"
        echo '   <signature-permissions package="com.miui.screenrecorder">'
        for perm in ACCESS_SURFACE_FLINGER CAPTURE_VIDEO_OUTPUT CAPTURE_VOICE_COMMUNICATION_OUTPUT INTERACT_ACROSS_USERS \
                    INTERNAL_SYSTEM_WINDOW MANAGE_MEDIA_PROJECTION MANAGE_USERS MOUNT_UNMOUNT_FILESYSTEMS \
                    READ_PRIVILEGED_PHONE_STATE RECORD_SENSITIVE_CONTENT START_ACTIVITIES_FROM_BACKGROUND STATUS_BAR \
                    SUBSCRIBE_TO_KEYGUARD_LOCKED_STATE WRITE_MEDIA_STORAGE WRITE_SECURE_SETTINGS; do
            echo "      <permission name=\"android.permission.$perm\" />"
        done
        echo '   </signature-permissions>'
        echo '</permissions>'
    } > "$SIGC.tmp" && mv -f "$SIGC.tmp" "$SIGC" && chmod 644 "$SIGC" &&
    $BB chcon u:object_r:system_file:s0 "$SIGC" 2>/dev/null
    if grep -q 'INTERNAL_SYSTEM_WINDOW' "$SIGC" 2>/dev/null && $BB mount --bind "$SIGC" "$SIGL"; then
        echo "HyperOS screen recorder: its signature permissions allowed (${SIGL#"$ROOTFS"/})"
    else
        echo "HyperOS screen recorder: allowlist not bound; it keeps crashing at its floating control"
    fi
fi
# OPPO's camera in an image that also has LineageOS's Aperture (Infinity-X 4.1
# for the Find X9 Ultra): OplusCamera takes its camera list from the Find X9
# Ultra's own odm/etc/camera/config/oplus_camera_config, which a Samsung phone
# does not have ("configMap: {}"), and dies opening at CameraManager.c1 with a
# NullPointerException, every time, on every phone (0.4.32 reports: S24 Ultra,
# S25 Ultra, A56, A57, Z Flip5). The camera itself works: Open Camera and Lens
# opened it in the same sessions. Aperture uses the plain camera2 API, so with
# OplusCamera hidden it is the camera app. ColorOS keeps OplusCamera (no
# Aperture there). ONEOS_GUEST_OEM_CAMERA=1 keeps it.
# ColorOS too once Samsung Camera is in the guest (SAMCAM, above): OPPO's camera
# (my_product/app/OplusCamera) never showed a preview in any ColorOS report, Find
# N6 or X9 Ultra, on any Galaxy; it dies at start on its camera SDK
# (NoClassDefFoundError: com.oplus.ocs.camera.appinterface.adapter.
# CameraAdapterUtils), often dozens of times a session, and its launcher icon is
# the one users tap ("Camera crashed": 0.4.58 reports 45bc960f, d89cc8a5,
# 74bcf2b6). Samsung Camera is then the camera.
# ColorOS 17 on One UI 8 (A17_ON_A16, 0.5.51 testing): no Samsung Camera in that set, and OPPO's camera crashed at
# every start on the same SDK class (abhera, S22 Ultra, coloros22test6 logs-e99d05d4: 10 times in 11 minutes). Hidden
# there too; a camera2 app (Open Camera) from the store is the camera.
if [ "${ONEOS_GUEST_OEM_CAMERA:-0}" != 1 ] && { [ -d "$GUEST_PRODUCT/app/Aperture" ] || [ -d "$GUEST_SYSTEM_EXT/app/Aperture" ] || [ "$SAMCAM" = 1 ] || [ "$A17_ON_A16" = 1 ]; }; then
    if [ "$SAMCAM" = 1 ]; then OCWHY="Samsung Camera is the camera"; elif [ "$A17_ON_A16" = 1 ]; then OCWHY="One UI 8 phone: a camera2 app from the store is the camera"; else OCWHY="Aperture is the camera"; fi
    for d in "$GUEST_SYSTEM_EXT"/priv-app/OplusCamera "$ROOTFS"/system/priv-app/OplusCamera "$GUEST_PRODUCT"/priv-app/OplusCamera \
             "$ROOTFS"/my_*/app/OplusCamera "$ROOTFS"/my_*/priv-app/OplusCamera; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (OPPO's camera needs the Find X9 Ultra's camera config and SDK; $OCWHY; ONEOS_GUEST_OEM_CAMERA=1 keeps it)"
    done
    # Nothing's camera (0.5.15): it needs Nothing's camera HAL (vendor.noth.hardware.camera INtCamSession) and
    # its libcameradecision.so, which no Galaxy has; its UFS service and the app crashed in the background
    # on the A36 ("nothing camera crashes", owner 2026-11-15).
    for d in "$GUEST_SYSTEM_EXT"/priv-app/NTCamera "$ROOTFS"/system/priv-app/NTCamera "$GUEST_PRODUCT"/priv-app/NTCamera; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
            echo "Hid guest ${d#"$ROOTFS"/} (Nothing's camera needs Nothing's camera HAL; $OCWHY; ONEOS_GUEST_OEM_CAMERA=1 keeps it)"
    done
    # Xiaomi's camera in an image that also has Aperture (0.5.35, PixelOS 17 for the POCO F7: system/priv-app/MiuiCamera
    # as com.android.camera): it checks for its own phone and says it is not for this device (owner, A36, 11-21).
    # Only next to Aperture: HyperOS has no Aperture and keeps its own handling.
    if [ -d "$GUEST_PRODUCT/app/Aperture" ] || [ -d "$GUEST_SYSTEM_EXT/app/Aperture" ]; then
        for d in "$ROOTFS"/system/priv-app/MiuiCamera "$GUEST_SYSTEM_EXT"/priv-app/MiuiCamera "$GUEST_PRODUCT"/priv-app/MiuiCamera; do
            [ -d "$d" ] && [ ! -L "$d" ] || continue
            $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && \
                echo "Hid guest ${d#"$ROOTFS"/} (Xiaomi's camera checks for its own phone; $OCWHY; ONEOS_GUEST_OEM_CAMERA=1 keeps it)"
        done
    fi
fi
# Google Play services (GMS_WANT, top; docs/pixel-guest.md). GmsCore is
# presented as a plain product priv-app, as Pixels had it before Android 17,
# and the image is not changed: a small tmpfs package folder ($STAGE/gmscore,
# labelled system_file, read-only once filled) holds the APK, bound from the
# guest's own gmssystem payload (section 8, checked to be the guest's loop
# device, never One UI's module), and the image's own app_chimera and m
# (GmsCore's Dynamite modules, which it looks for next to its APK), and is
# bound over system/product/priv-app/PrebuiltGmsCore. The image already
# allowlists GmsCore's privileged permissions (product
# privapp-permissions-google-p.xml) and its user types
# (preinstalled-packages-product-pixel-2017-and-newer.xml). The payload's own
# priv-app folder is then hidden in every mount of it, so the package manager
# can find GmsCore only once. Everything here mounts the guest's own files; the
# tmpfs on $STAGE/gmscore sits in One UI's shared /data and is made private
# right after it is mounted, so the binds made into it stay in the stage;
# return_to_oneui.sh unmounts it with the rest of the stage, deepest first,
# and its reboot frees the loop device. Anything unexpected stops the session
# (exit 3) before or instead of a half-made folder: ONEOS_GUEST_GMS=0 starts
# without Google services. data/oneos_gms_present tells the UI activator.
mount_source() { # <mount point>: the source of the topmost mount there
    awk -v p="$1" '$5 == p { s = ""; for (i = 7; i < NF; i++) if ($i == "-") { s = $(i + 2); break } } END { print s }' /proc/self/mountinfo
}
loop_devnum() { # <loop device node>: its major:minor (the nodes made in section 2 need not match the kernel's names)
    _lb=$(stat -L -c '%t %T' "$1" 2>/dev/null) || return 1
    set -- $_lb
    printf '%d:%d' "0x$1" "0x$2"
}
on_gms_loop() { # <mount point>: the topmost mount there is the guest's gmssystem loop device (by name or number)
    awk -v p="$1" -v l="$GMS_LOOP" -v d="$GMS_LOOP_DEV" '$5 == p { s = ""; for (i = 7; i < NF; i++) if ($i == "-") { s = $(i + 2); break }
        ok = (s == l || (d != "" && $3 == d)) } END { exit !ok }' /proc/self/mountinfo
}
if [ "$GMS_WANT" = 1 ]; then
    gms_refuse() {
        echo "ERROR: Google services: $*; not starting the guest (ONEOS_GUEST_GMS=0 starts without them)"
        exit 3
    }
    GMS_APEX="$ROOTFS/apex/com.google.android.gmssystem"
    # Pixel's PrebuiltGmsCore (app_chimera and m), or vivo OriginOS's GmsCore (m only).
    GMS_DIR="$GUEST_PRODUCT/priv-app/PrebuiltGmsCore"
    [ -e "$GMS_DIR" ] || [ -L "$GMS_DIR" ] || [ ! -d "$GUEST_PRODUCT/priv-app/GmsCore" ] || GMS_DIR="$GUEST_PRODUCT/priv-app/GmsCore"
    GMS_PKG="$STAGE/gmscore"
    # 1. The payload is the guest's: its loop device (payload_loops, written by
    #    mount_payload), backed by the staged payload, on top at the APEX path.
    GMS_LOOP=$(awk '$1 == "com.google.android.gmssystem" { l = $2 } END { print l }' "$STAGE/payload_loops" 2>/dev/null)
    [ -n "$GMS_LOOP" ] || gms_refuse "gmssystem_payload.img was not mounted (section 8)"
    GMS_LOOP_DEV=$(loop_devnum "$GMS_LOOP")
    on_gms_loop "$GMS_APEX" ||
        gms_refuse "${GMS_APEX#$ROOTFS} is mounted from $(mount_source "$GMS_APEX"), not the guest's $GMS_LOOP ($GMS_LOOP_DEV)"
    g_bf=$(cat "/sys/dev/block/$GMS_LOOP_DEV/loop/backing_file" 2>/dev/null)
    [ -n "$GMS_LOOP_DEV" ] && [ "$g_bf" = "$STAGE/gmssystem_payload.img" ] ||
        gms_refuse "$GMS_LOOP (${GMS_LOOP_DEV:-no device}) is backed by ${g_bf:-nothing}, not $STAGE/gmssystem_payload.img"
    # Its @<version> dirs too (the payload_loops pass): one still on One UI's
    # module would show One UI's GmsCore to the guest, and a mount inside it
    # would reach One UI's own /apex.
    for g_d in "$GMS_APEX"@*; do
        [ -d "$g_d" ] || continue
        on_gms_loop "$g_d" || gms_refuse "${g_d#$ROOTFS} is mounted from $(mount_source "$g_d"), not the guest's $GMS_LOOP"
    done
    echo "Google services: payload ${GMS_APEX#$ROOTFS} (and its @ dirs) on $GMS_LOOP ($g_bf)"
    # 2. Exactly one GmsCore APK in it.
    GMS_APK_SRC=""; g_n=0
    for g_a in "$GMS_APEX"/priv-app/PrebuiltGmsCore*/PrebuiltGmsCore*.apk; do
        [ -f "$g_a" ] && [ ! -L "$g_a" ] || continue
        GMS_APK_SRC=$g_a; g_n=$((g_n + 1))
    done
    [ "$g_n" = 1 ] || gms_refuse "$g_n PrebuiltGmsCore APKs in the gmssystem payload (one expected)"
    GMS_APK_NAME=${GMS_APK_SRC##*/}
    echo "Google services: GmsCore ${GMS_APK_SRC#$GMS_APEX/} ($(stat -c %s "$GMS_APK_SRC") bytes)"
    # 3. The image's GmsCore folder: a real folder of the image (no link
    #    anywhere on the path: it would lead to One UI's own /product), with
    #    GmsCore's module folders (Pixel: app_chimera and m; vivo: m), and no
    #    APK of its own.
    [ -d "$GMS_DIR" ] && [ "$(readlink -f "$GMS_DIR")" = "$GMS_DIR" ] ||
        gms_refuse "${GMS_DIR#$ROOTFS} is missing or reached through a link"
    GMS_SUB=""
    for g_s in app_chimera m; do
        [ -e "$GMS_DIR/$g_s" ] || [ -L "$GMS_DIR/$g_s" ] || continue
        [ -d "$GMS_DIR/$g_s" ] && [ ! -L "$GMS_DIR/$g_s" ] ||
            gms_refuse "${GMS_DIR#$ROOTFS}/$g_s is not a folder of the image"
        GMS_SUB="$GMS_SUB $g_s"
    done
    case "${GMS_DIR##*/}:$GMS_SUB" in
        # The Pixel 7's Android 18 preview: PrebuiltGmsCore with m only.
        "PrebuiltGmsCore: app_chimera m"|"PrebuiltGmsCore: m"|"GmsCore: m") ;;
        *) gms_refuse "${GMS_DIR#$ROOTFS} has [${GMS_SUB# }] (Pixel's PrebuiltGmsCore has app_chimera and m, vivo's GmsCore m)" ;;
    esac
    for g_a in "$GMS_DIR"/*.apk; do
        [ -e "$g_a" ] || [ -L "$g_a" ] || continue
        gms_refuse "the image already has ${g_a#$ROOTFS} (GmsCore would be there twice)"
    done
    [ -n "$(mount_source "$GMS_DIR")" ] && gms_refuse "${GMS_DIR#$ROOTFS} is already a mount point"
    # 4. The package folder: a tmpfs under the stage (never under the staged
    #    /data, whose tree is rewritten every session), labelled like the image.
    [ -L "$GMS_PKG" ] && rm -f "$GMS_PKG"
    mkdir -p "$GMS_PKG" && [ -d "$GMS_PKG" ] && [ ! -L "$GMS_PKG" ] || gms_refuse "could not create $GMS_PKG"
    [ -n "$(mount_source "$GMS_PKG")" ] && gms_refuse "$GMS_PKG is already a mount point"
    g_label=mount
    if ! $BB mount -t tmpfs -o size=64k,mode=755,context=u:object_r:system_file:s0 tmpfs "$GMS_PKG" 2>/dev/null; then
        $BB mount -t tmpfs -o size=64k,mode=755 tmpfs "$GMS_PKG" || gms_refuse "could not mount a tmpfs on $GMS_PKG"
        g_label=chcon
    fi
    # Private at once: the stage sits on One UI's shared /data mount.
    $BB mount --make-private "$GMS_PKG" 2>/dev/null || gms_refuse "could not make $GMS_PKG private"
    echo "Google services: tmpfs package folder $GMS_PKG (label by $g_label)"
    (cd "$GMS_PKG" && mkdir $GMS_SUB && chmod 755 $GMS_SUB) && : > "$GMS_PKG/$GMS_APK_NAME" &&
        chmod 644 "$GMS_PKG/$GMS_APK_NAME" ||
        gms_refuse "could not fill $GMS_PKG"
    if [ "$g_label" = chcon ]; then
        $BB chcon -R u:object_r:system_file:s0 "$GMS_PKG" 2>/dev/null || gms_refuse "could not label $GMS_PKG system_file"
    fi
    $BB mount --bind "$GMS_APK_SRC" "$GMS_PKG/$GMS_APK_NAME" || gms_refuse "could not bind the GmsCore APK"
    echo "Google services: bound ${GMS_APK_SRC#$ROOTFS} -> $GMS_PKG/$GMS_APK_NAME"
    for g_s in $GMS_SUB; do
        $BB mount --bind "$GMS_DIR/$g_s" "$GMS_PKG/$g_s" || gms_refuse "could not bind ${GMS_DIR#$ROOTFS}/$g_s"
        echo "Google services: bound ${GMS_DIR#$ROOTFS}/$g_s -> $GMS_PKG/$g_s"
    done
    $BB mount -o remount,ro "$GMS_PKG" 2>/dev/null && echo "Google services: $GMS_PKG read-only" ||
        echo "!!! Google services: could not make $GMS_PKG read-only (its contents are: an erofs APK and the read-only image's folders)"
    # 5. Over the image's folder, recursively (the three binds come along).
    $BB mount --rbind "$GMS_PKG" "$GMS_DIR" || gms_refuse "could not bind $GMS_PKG over ${GMS_DIR#$ROOTFS}"
    $BB mount --make-rprivate "$GMS_DIR" 2>/dev/null || gms_refuse "could not make ${GMS_DIR#$ROOTFS} private"
    g_last=${GMS_SUB##* }
    [ "$(stat -c %s "$GMS_DIR/$GMS_APK_NAME" 2>/dev/null)" = "$(stat -c %s "$GMS_APK_SRC")" ] &&
        { [ "$g_last" != m ] || [ -d "$GMS_DIR/m" ]; } && { [ "${GMS_SUB# }" = m ] || [ -d "$GMS_DIR/app_chimera/m" ]; } ||
        gms_refuse "${GMS_DIR#$ROOTFS} does not show the APK and its module folders after the bind"
    echo "Google services: bound $GMS_PKG -> ${GMS_DIR#$ROOTFS} ($GMS_APK_NAME,$GMS_SUB)"
    # 6. The payload's own priv-app folder, hidden in each mount of the payload
    #    (each checked again to be the guest's loop device, as in 1).
    g_hid=0
    for g_d in "$GMS_APEX" "$GMS_APEX"@*; do
        [ -d "$g_d/priv-app" ] || continue
        on_gms_loop "$g_d" || gms_refuse "${g_d#$ROOTFS} is mounted from $(mount_source "$g_d"), not the guest's $GMS_LOOP"
        $BB mount --make-private "$g_d" 2>/dev/null || gms_refuse "could not make ${g_d#$ROOTFS} private"
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$g_d/priv-app" || gms_refuse "could not hide ${g_d#$ROOTFS}/priv-app"
        echo "Google services: hid ${g_d#$ROOTFS}/priv-app (GmsCore is found once, in product)"
        g_hid=$((g_hid + 1))
    done
    [ "$g_hid" -ge 1 ] || gms_refuse "no priv-app folder in ${GMS_APEX#$ROOTFS} to hide"
    rm -f "$STAGE/data/oneos_gms_present"
    echo "$GMS_APK_NAME $(stat -c %s "$GMS_DIR/$GMS_APK_NAME")" > "$STAGE/data/oneos_gms_present"
    echo "Google services presented: ${GMS_DIR#$GUEST_PRODUCT/}/$GMS_APK_NAME in /system/product (the image's setup wizard runs until it is finished)"
fi
# Google services in a global image (the Find X9 Ultra IN has Play services, the
# Play Store and their setup/restore helpers in my_product/priv-app).
# ONEOS_GUEST_HIDE_GMS=1 hides them for the session the same way: an empty
# read-only tmpfs over each folder, the image unchanged, so ColorOS's package
# manager never sees them and nothing Google signs in, restores or keeps keys
# there. For the first runs of such an image; off by default (owner: once a run
# with them on works, they stay on). Pixel's folders carry other names, some
# with a version (PrebuiltGmsCore, PartnerSetupPrebuilt,
# GoogleRestorePrebuilt-v<n>, product/app/PlayAutoInstallConfig_<key>, and
# Google Services Framework in system_ext), hence the patterns.
if [ "${ONEOS_GUEST_HIDE_GMS:-0}" = 1 ]; then
    hid=0
    for a in GmsCore PrebuiltGmsCore Phonesky GooglePartnerSetup PartnerSetupPrebuilt 'GoogleRestore*' \
             ConfigUpdater 'PlayAutoInstallConfig*' GoogleServicesFramework; do
        for d in "$ROOTFS/my_product/priv-app/"$a "$ROOTFS/system/priv-app/"$a "$GUEST_PRODUCT/priv-app/"$a \
                 "$GUEST_PRODUCT/app/"$a "$GUEST_SYSTEM_EXT/priv-app/"$a; do
            [ -d "$d" ] && [ ! -L "$d" ] || continue
            $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && { echo "Hid guest ${d#$ROOTFS/} (ONEOS_GUEST_HIDE_GMS=1)"; hid=$((hid + 1)); }
        done
    done
    echo "Google services hidden in the guest: $hid folder(s)"
fi
# Google's split permissions without Google Play services. Pixel's
# product/etc/permissions/split-permissions-google.xml (the X9U IN has one in
# my_product) splits com.google.android.gms.permission.ACTIVITY_RECOGNITION,
# which only GmsCore declares. Android 17's permission service throws on a
# split whose source nobody declares, and system_server died in
# PackageManagerService.<init> (run 38... run 39: "Unknown source permission
# com.google.android.gms.permission.ACTIVITY_RECOGNITION in split permissions").
# Pixel's GmsCore APK is in a product APEX the phone's apexd never activates,
# and ONEOS_GUEST_HIDE_GMS hides the others. So when the guest has no GmsCore
# APK, each such file is bound from a stage copy without the gms splits; the
# image is unchanged. Stale binds of a former session come off first: only this
# filter's own (oneos_split_*.xml). Up to 0.4.14 every bind on a permissions
# XML came off here, the ColorOS feature list bound above (FEAT) with them, so
# none of its additions reached a session (pull request #1, Z Fold8).
SPLIT_DIRS="$ROOTFS/system/etc/permissions $GUEST_PRODUCT/etc/permissions $GUEST_SYSTEM_EXT/etc/permissions $ROOTFS/my_product/etc/permissions"
for d in $SPLIT_DIRS; do
    for f in "$d"/*.xml; do
        [ -f "$f" ] || continue
        # Remove only this filter's bind, not ColorOS feature or other XML
        # overrides mounted earlier in prepare. On /data's filesystem the
        # mount root omits the /data prefix; retain support for both forms.
        split_source=$(awk -v target="$f" '$5 == target { source = $4 } END { print source }' /proc/self/mountinfo)
        case "$split_source" in
            "$STAGE"/oneos_split_*.xml|"${STAGE#/data}"/oneos_split_*.xml)
                split_id=${split_source##*/oneos_split_}; split_id=${split_id%.xml}
                case "$split_id" in ''|*[!0-9]*) continue ;; esac
                $BB umount -l "$f" 2>/dev/null
                ;;
        esac
    done
done
rm -f "$STAGE"/oneos_split_*.xml
GMS_APK=0
for a in "$ROOTFS"/my_product/priv-app/*GmsCore*/*.apk "$ROOTFS"/system/priv-app/*GmsCore*/*.apk \
         "$GUEST_PRODUCT"/priv-app/*GmsCore*/*.apk "$GUEST_SYSTEM_EXT"/priv-app/*GmsCore*/*.apk; do
    [ -f "$a" ] && GMS_APK=1
done
if [ "$GMS_APK" = 0 ]; then
    n=0
    for d in $SPLIT_DIRS; do
        for f in "$d"/*.xml; do
            [ -f "$f" ] && [ ! -L "$f" ] && grep -q '<split-permission[^>]*name="com.google.android.gms\.' "$f" || continue
            n=$((n + 1))
            c="$STAGE/oneos_split_$n.xml"
            # Whole <split-permission ...> ... </split-permission> blocks (or a
            # self-closed one) whose source is a gms permission.
            awk 'skip == 0 && /<split-permission[^>]*name="com\.google\.android\.gms\./ {
                     if ($0 !~ /\/>[[:space:]]*$/ && $0 !~ /<\/split-permission>/) skip = 1
                     next }
                 skip == 1 { if ($0 ~ /<\/split-permission>/) skip = 0; next }
                 { print }' "$f" > "$c" &&
                grep -q '</permissions>' "$c" && ! grep -q 'name="com.google.android.gms\.' "$c" || {
                echo "!!! could not filter ${f#$ROOTFS/}, left as it is"; rm -f "$c"; continue; }
            chmod 644 "$c"
            # A stage copy, not host data: labelled like the system file it replaces.
            $BB chcon u:object_r:system_file:s0 "$c" 2>/dev/null || true
            $BB mount --bind "$c" "$f" &&
                echo "Bound ${f#$ROOTFS/} without its gms split permissions (no GmsCore in the guest)"
        done
    done
    [ "$n" = 0 ] && echo "No GmsCore in the guest; no gms split permissions to drop"
fi
# NFC on a One UI 8 phone (oneui8test8 S22 b58434c4: com.samsung.android.nfc's SecNfcApplication died
# 2,700 times, "could not retrieve NFC service"). The service is AOSP's NfcService in com.android.nfc,
# the app inside the image's com.android.nfcservices (NfcNciApex). The guest's package manager registers
# apps in APEXes from the list One UI's apexd keeps active, and One UI 8 on the S22 has no nfcservices
# module: com.android.nfc was never installed (on One UI 9 phones: "Registering com.android.nfc as
# apk-in-apex of com.android.nfcservices"). Here it is a privileged app on the guest's product
# partition instead: the module's APK (system/priv-app/NfcNci), its JNI libraries (and those of their libraries the image's
# /system lacks) in lib/arm64, and the module's own privapp-permissions and preinstalled-packages
# files. Only when One UI has no nfcservices of its own. ONEOS_GUEST_NFC_APP=0 leaves it out.
# After the Google services step (oneui8test9 S22 5bcb40c9: made before it, the farm turned the image's
# product/priv-app/GmsCore into a bind and that step refused to start the guest); farm_dir binds the
# entries back recursively, so GmsCore keeps the APK bound over it.
if [ "$A17_ON_A16" = 1 ] && [ "${ONEOS_GUEST_NFC_APP:-1}" = 1 ] && [ ! -e /apex/com.android.nfcservices ]; then
    NM="$ROOTFS/apex/com.android.nfcservices"
    # On the system partition (oneui8test10 S22 40176409: from product/priv-app its JNI library could not load
    # libaconfig_storage_read_api_cc.so, a system library a product app's namespace does not reach).
    NSYS="$ROOTFS/system"
    NA=$(ls "$NM"/priv-app/NfcNciApex*/NfcNciApex.apk 2>/dev/null | head -n 1)
    NP="$NM/etc/permissions/com.android.nfc.xml"; NS="$NM/etc/sysconfig/preinstalled-packages-com.android.nfc.xml"
    if [ -z "$NA" ] || [ ! -f "$NM/lib64/libnfc_nci_jni.so" ] || [ ! -f "$NP" ]; then
        echo "!!! NFC: the image's nfcservices module has no NfcNciApex, JNI library or permissions file; NFC stays off"
    elif [ -e "$NSYS/priv-app/NfcNci" ] || [ ! -d "$NSYS/priv-app" ] || [ ! -d "$NSYS/etc/permissions" ]; then
        echo "!!! NFC: ${NSYS#$ROOTFS/}/priv-app/NfcNci exists or the system has no priv-app/etc/permissions; NFC stays off"
    else
        NAD="$STAGE/nfc_app/NfcNci"; nok=1
        rm -rf "$STAGE/nfc_app" && mkdir -p "$NAD/lib/arm64" && cp "$NA" "$NAD/NfcNci.apk" || nok=0
        nl=""
        for l in "$NM"/lib64/*.so; do
            [ $nok = 1 ] && [ -f "$l" ] || continue
            b=${l##*/}
            case "$b" in libnfc_*jni.so) ;; *) [ -e "$ROOTFS/system/lib64/$b" ] && continue ;; esac
            cp "$l" "$NAD/lib/arm64/$b" && nl="$nl $b" || nok=0
        done
        cp "$NP" "$STAGE/nfc_app/com.android.nfc.xml" || nok=0
        # 0.5.73: NfcApplication asks ActivityManager.getCurrentUser() as it starts, which needs INTERACT_ACROSS_USERS
        # (or _FULL, a signature permission). The module's app is signed with the ROM's NFC key, not its platform
        # key (Evolution X: NfcNciApex 32ce35f4, framework-res 40eb6862), so as a priv-app it gets only what its
        # privapp list names, and the module's list doesn't name it: com.android.nfc died ~3,000 times a session
        # on the S22 Ultra in Evolution X, LineageOS, PixelOS and HyperOS ("Permission Denial: getCurrentUser()
        # from uid=1027", R3131 R3100 R3102 R3104), no NFC. INTERACT_ACROSS_USERS is privileged: added to the list.
        if [ $nok = 1 ] && ! grep -q '"android.permission.INTERACT_ACROSS_USERS"' "$STAGE/nfc_app/com.android.nfc.xml"; then
            sed -i 's#</privapp-permissions>#<permission name="android.permission.INTERACT_ACROSS_USERS"/></privapp-permissions>#' \
                "$STAGE/nfc_app/com.android.nfc.xml" &&
                grep -q '"android.permission.INTERACT_ACROSS_USERS"' "$STAGE/nfc_app/com.android.nfc.xml" &&
                echo "NFC: INTERACT_ACROSS_USERS added to its privapp list (getCurrentUser at start)"
        fi
        [ -f "$NS" ] && { cp "$NS" "$STAGE/nfc_app/preinstalled-packages-com.android.nfc.xml" || nok=0; }
        if [ $nok = 1 ]; then
            chmod 755 "$STAGE/nfc_app" "$NAD" "$NAD/lib" "$NAD/lib/arm64"; chmod 644 "$NAD/NfcNci.apk" "$NAD"/lib/arm64/*.so "$STAGE"/nfc_app/*.xml
            $BB chcon -R u:object_r:system_file:s0 "$STAGE/nfc_app" 2>/dev/null
            if farm_dir "$NSYS/priv-app" "$STAGE/nfc_privapp_farm" NfcNci/ &&
               $BB mount --bind "$NAD" "$NSYS/priv-app/NfcNci" &&
               farm_dir "$NSYS/etc/permissions" "$STAGE/nfc_perm_farm" com.android.nfc.xml &&
               $BB mount --bind "$STAGE/nfc_app/com.android.nfc.xml" "$NSYS/etc/permissions/com.android.nfc.xml"; then
                echo "NFC: the image's NfcNciApex as ${NSYS#$ROOTFS/}/priv-app/NfcNci (One UI 8 has no nfcservices module), libraries:$nl"
                if [ -f "$STAGE/nfc_app/preinstalled-packages-com.android.nfc.xml" ] && [ -d "$NSYS/etc/sysconfig" ]; then
                    if farm_dir "$NSYS/etc/sysconfig" "$STAGE/nfc_sysconfig_farm" preinstalled-packages-com.android.nfc.xml &&
                       $BB mount --bind "$STAGE/nfc_app/preinstalled-packages-com.android.nfc.xml" "$NSYS/etc/sysconfig/preinstalled-packages-com.android.nfc.xml"; then
                        echo "NFC: its preinstalled-packages file in ${NSYS#$ROOTFS/}/etc/sysconfig"
                    else
                        echo "!!! NFC: its preinstalled-packages file not added (com.android.nfc may not be installed for the user)"
                    fi
                fi
            else
                echo "!!! NFC: could not add NfcNci to ${NSYS#$ROOTFS/}; NFC stays off"
            fi
        else
            echo "!!! NFC: could not copy the image's NfcNciApex to the stage; NFC stays off"
        fi
    fi
fi
# Telecom on a One UI 8 phone (0.5.58, S22 Ultra Evolution X b4e3ef9d on 0.5.57-evoxtest1: system_server died
# binding TelecomService, "Resources$NotFoundException: String resource ID #0x0" in TelecomResourceId.getText,
# after "com.android.server.telecom.resources is allowlisted but not present"). Android 17 keeps Telecom's apps
# (TelecomServiceResources, TelecomUi) in the com.android.telephonycore module; One UI 8 has no such module, so its
# apexd never lists it and the guest's package manager never installs them: the NFC case above. The same way:
# each priv-app of the image's module as a privileged app on the guest's system partition, with the module's
# privapp-permissions and preinstalled-packages files. Only when One UI has no telephonycore of its own.
# ONEOS_GUEST_TELECOM_APPS=0 leaves them out.
if [ "$A17_ON_A16" = 1 ] && [ "${ONEOS_GUEST_TELECOM_APPS:-1}" = 1 ] && [ ! -e /apex/com.android.telephonycore ] &&
        [ -d "$ROOTFS/apex/com.android.telephonycore/priv-app" ]; then
    TM="$ROOTFS/apex/com.android.telephonycore"; TSYS="$ROOTFS/system"; TW="$STAGE/telecom_app"
    rm -rf "$TW" && mkdir -p "$TW/app" "$TW/perm" "$TW/sysconfig"
    tnames=""; tok=1
    for d in "$TM"/priv-app/*; do
        [ -d "$d" ] || continue
        n=${d##*/}; n=${n%%@*}
        a=$(ls "$d"/*.apk 2>/dev/null | head -n 1)
        [ -n "$a" ] && [ ! -e "$TSYS/priv-app/$n" ] || continue
        mkdir -p "$TW/app/$n" && cp "$a" "$TW/app/$n/$n.apk" && tnames="$tnames $n" || tok=0
    done
    tperm=""; tsys=""
    for f in "$TM"/etc/permissions/*.xml; do
        [ -f "$f" ] && [ ! -e "$TSYS/etc/permissions/${f##*/}" ] || continue
        cp "$f" "$TW/perm/" && tperm="$tperm ${f##*/}" || tok=0
    done
    for f in "$TM"/etc/sysconfig/*.xml; do
        [ -f "$f" ] && [ ! -e "$TSYS/etc/sysconfig/${f##*/}" ] || continue
        cp "$f" "$TW/sysconfig/" && tsys="$tsys ${f##*/}" || tok=0
    done
    if [ $tok = 0 ] || [ -z "$tnames" ] || [ ! -d "$TSYS/priv-app" ] || [ ! -d "$TSYS/etc/permissions" ]; then
        echo "!!! Telecom apps: not copied from the image's telephonycore module (apps:${tnames:- none}); calls may stop the system"
    else
        find "$TW" -type d -exec chmod 755 {} +; find "$TW" -type f -exec chmod 644 {} +
        $BB chcon -R u:object_r:system_file:s0 "$TW" 2>/dev/null
        tfarm=""
        for n in $tnames; do tfarm="$tfarm $n/"; done
        # shellcheck disable=SC2086
        if farm_dir "$TSYS/priv-app" "$STAGE/telecom_privapp_farm" $tfarm; then
            for n in $tnames; do
                $BB mount --bind "$TW/app/$n" "$TSYS/priv-app/$n" || tok=0
            done
        else
            tok=0
        fi
        if [ $tok = 1 ] && [ -n "$tperm" ]; then
            # shellcheck disable=SC2086
            farm_dir "$TSYS/etc/permissions" "$STAGE/telecom_perm_farm" $tperm || tok=0
            for f in $tperm; do
                [ $tok = 1 ] && { $BB mount --bind "$TW/perm/$f" "$TSYS/etc/permissions/$f" || tok=0; }
            done
        fi
        if [ $tok = 1 ] && [ -n "$tsys" ] && [ -d "$TSYS/etc/sysconfig" ]; then
            # shellcheck disable=SC2086
            if farm_dir "$TSYS/etc/sysconfig" "$STAGE/telecom_sysconfig_farm" $tsys; then
                for f in $tsys; do $BB mount --bind "$TW/sysconfig/$f" "$TSYS/etc/sysconfig/$f" || echo "!!! Telecom apps: $f not bound"; done
            else
                echo "!!! Telecom apps: preinstalled-packages files not added (the apps may not be installed for the user)"
            fi
        fi
        if [ $tok = 1 ]; then
            echo "Telecom apps: the image's telephonycore apps as ${TSYS#$ROOTFS/}/priv-app (One UI 8 has no telephonycore module):$tnames; permissions:${tperm:- none}"
            # Android 18 (pixel18-a16, S22 Ultra db979e98 on 0.5.62-p18oneui8test3): service-telecom.jar keeps a
            # resources or UI package only from /apex/com.android.telephonycore/, dropped these and died the same way.
            # service-telecom_patched.jar (patches/a18_telecom_priv_app.py) also takes /system/priv-app/Telecom*; only
            # over the very jar it was made from (service-telecom_patched.jar.src_sha256).
            STJ="$TM/javalib/service-telecom.jar"
            if [ -f "$STAGE/service-telecom_patched.jar" ] && [ -f "$STJ" ] && [ ! -L "$STJ" ]; then
                $BB umount -l "$STJ" 2>/dev/null || true
                STJ_SUM=$(sha256sum "$STJ" 2>/dev/null | cut -d' ' -f1)
                STJ_SRC=$(cat "$STAGE/service-telecom_patched.jar.src_sha256" 2>/dev/null)
                if [ -z "$STJ_SUM" ] || [ "$STJ_SRC" != "$STJ_SUM" ]; then
                    echo "!!! Telecom: the staged service-telecom_patched.jar was made from another service-telecom.jar (${STJ_SRC:-no .src_sha256}); the image's stays, calls may stop the system"
                else
                    chmod 644 "$STAGE/service-telecom_patched.jar"
                    $BB chcon u:object_r:system_file:s0 "$STAGE/service-telecom_patched.jar" 2>/dev/null || true
                    $BB mount --bind "$STAGE/service-telecom_patched.jar" "$STJ" &&
                        $BB mount -o remount,bind,ro "$STAGE/service-telecom_patched.jar" "$STJ" 2>/dev/null
                    if [ "$(stat -c %d:%i "$STJ" 2>/dev/null)" = "$(stat -c %d:%i "$STAGE/service-telecom_patched.jar")" ]; then
                        echo "Telecom: bound service-telecom_patched.jar (the module's apps taken from ${TSYS#$ROOTFS/}/priv-app)"
                    else
                        echo "!!! Telecom: service-telecom_patched.jar is not in place; calls may stop the system"
                    fi
                fi
            fi
        else
            echo "!!! Telecom apps: could not add them to ${TSYS#$ROOTFS/}; calls may stop the system"
        fi
    fi
fi
# Bluetooth on One UI 7 (SDK 35): Android 17 ships Bluetooth.apk inside com.android.bt,
# while One UI 7's apexd only reports com.android.btservices, so PackageManager never
# scans /apex/com.android.bt/app. Promote Bluetooth.apk + JNI libs + permissions into
# /system/priv-app/Bluetooth via farm_dir (same pattern as NFC and Telecom above).
if [ "$A17_ON_A16" = 1 ] && [ ! -e /apex/com.android.bt ] && [ -d "$ROOTFS/apex/com.android.bt/app" ]; then
    BM="$ROOTFS/apex/com.android.bt"; BSYS="$ROOTFS/system"; BW="$STAGE/bt_app"
    rm -rf "$BW" && mkdir -p "$BW/app/Bluetooth/lib/arm64" "$BW/perm" "$BW/sysconfig"
    bapk=$(ls "$BM"/app/Bluetooth*/Bluetooth.apk "$BM"/app/Bluetooth/Bluetooth.apk 2>/dev/null | head -n 1)
    bok=1
    if [ -n "$bapk" ] && [ ! -e "$BSYS/priv-app/Bluetooth" ]; then
        cp "$bapk" "$BW/app/Bluetooth/Bluetooth.apk" || bok=0
        for blib in "$BM"/lib64/libbluetooth_jni.so "$BM"/lib64/libcrypto.so; do
            [ -f "$blib" ] && { cp "$blib" "$BW/app/Bluetooth/lib/arm64/" || bok=0; }
        done
        bperm=""; bsys=""
        for f in "$BM"/etc/permissions/*.xml; do
            [ -f "$f" ] && [ ! -e "$BSYS/etc/permissions/${f##*/}" ] || continue
            cp "$f" "$BW/perm/" && bperm="$bperm ${f##*/}" || bok=0
        done
        for f in "$BM"/etc/sysconfig/*.xml; do
            [ -f "$f" ] && [ ! -e "$BSYS/etc/sysconfig/${f##*/}" ] || continue
            cp "$f" "$BW/sysconfig/" && bsys="$bsys ${f##*/}" || bok=0
        done
        if [ $bok = 1 ] && [ -d "$BSYS/priv-app" ]; then
            find "$BW" -type d -exec chmod 755 {} +; find "$BW" -type f -exec chmod 644 {} +
            $BB chcon -R u:object_r:system_file:s0 "$BW" 2>/dev/null
            if farm_dir "$BSYS/priv-app" "$STAGE/bt_privapp_farm" "Bluetooth/"; then
                $BB mount --bind "$BW/app/Bluetooth" "$BSYS/priv-app/Bluetooth" || bok=0
            else
                bok=0
            fi
            if [ $bok = 1 ] && [ -n "$bperm" ] && [ -d "$BSYS/etc/permissions" ]; then
                # shellcheck disable=SC2086
                farm_dir "$BSYS/etc/permissions" "$STAGE/bt_perm_farm" $bperm || bok=0
                for f in $bperm; do
                    [ $bok = 1 ] && { $BB mount --bind "$BW/perm/$f" "$BSYS/etc/permissions/$f" || bok=0; }
                done
            fi
            if [ $bok = 1 ] && [ -n "$bsys" ] && [ -d "$BSYS/etc/sysconfig" ]; then
                # shellcheck disable=SC2086
                if farm_dir "$BSYS/etc/sysconfig" "$STAGE/bt_sysconfig_farm" $bsys; then
                    for f in $bsys; do $BB mount --bind "$BW/sysconfig/$f" "$BSYS/etc/sysconfig/$f" || echo "!!! Bluetooth app: $f not bound"; done
                fi
            fi
            [ $bok = 1 ] && echo "Bluetooth app: promoted com.android.bt Bluetooth.apk to ${BSYS#$ROOTFS/}/priv-app/Bluetooth (One UI 7 has no com.android.bt apex); permissions:${bperm:- none}" \
                || echo "!!! Bluetooth app: failed to bind Bluetooth into ${BSYS#$ROOTFS/}/priv-app"
        fi
    fi
fi
# OPPO region overlays in a global image (the Find X9 Ultra IN keeps them in
# my_product/cust/<region>/overlay, one folder per region). OPPO's own first
# stage maps the phone's region onto an allowed path; the container does not
# run it, so ColorOS's package manager finds them at the raw path, the zygote
# opens one while preloading, and its file-descriptor allowlist (fd_utils in
# libandroid_runtime: /my_product/overlay yes, /my_product/cust no) aborts the
# fork of system_server. Run 37 (IN on the Fold): "JNI FatalError called:
# (system_server) Not allowlisted (72): /my_product/cust/IN/overlay/
# GmsConfigOverlaySearchSelector/...", then zygote gone and the auto-return.
# Hidden for the session like the folders above (the region's dialer, contacts
# and Google config tweaks do not apply). The N6 and X9U CN images have
# my_product/cust/<region> folders but no overlay folder in any of them (checked
# with debugfs), so this finds nothing there; the IN image has 24.
# ONEOS_GUEST_REGION_OVERLAYS=1 keeps them (adb loop only: the abort above).
if [ "${ONEOS_GUEST_REGION_OVERLAYS:-0}" != 1 ] || [ "${ONEOS_APP:-0}" = 1 ]; then
    hid=0
    for d in "$ROOTFS"/my_product/cust/*/overlay; do
        [ -d "$d" ] && [ ! -L "$d" ] || continue
        $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$d" && hid=$((hid + 1))
    done
    [ "$hid" = 0 ] || echo "OPPO region overlays hidden in the guest: $hid my_product/cust/*/overlay folder(s) (outside the zygote's allowlist)"
fi

# PermissionController patch, second pass. The same block near step 4 runs
# before the apex set is mounted, so find(1) finds nothing and Samsung's
# PermissionController stays behind. Samsung's build requires
# android.permission.RANGING, which the GSI platform does not define, so every
# runtime-permission dialog dies with
#   IllegalStateException: android.permission.RANGING not defined by platform
#   -> "Permission controller keeps stopping"
# and Gallery/Phone/Calendar can never be granted anything. Bind it now that
# /apex/com.android.permission actually exists.
if [ -f "$STAGE/PermissionController_patched.apk" ]; then
    chmod 644 "$STAGE/PermissionController_patched.apk" 2>/dev/null || true
    for PERM_APK in $(find "$ROOTFS/apex/com.android.permission" -name "PermissionController.apk" 2>/dev/null); do
        $BB umount -l "$PERM_APK" 2>/dev/null || true
        $BB mount --bind "$STAGE/PermissionController_patched.apk" "$PERM_APK" 2>/dev/null && echo "Bound PermissionController_patched.apk (late) -> $PERM_APK"
    done
else
    # No set ships the patched copy any more (the images bring a PermissionController that matches their platform);
    # the old three-line warning made every report look broken (12-02 report sweep).
    echo "PermissionController: the image's own (no patched copy in the stage)"
fi

# OneOS: make every mount under the rootfs private. The binds of /apex/*,
# /linkerconfig, /mnt etc. inherit the host's shared propagation, so the
# unmounts on the way back to One UI propagated to the HOST's own mounts: One
# UI came back without its wifi APEX contents (WifiService NPE on its
# resources, system_server boot loop, reboot). A private bind does not change
# the source mount.
$BB mount --make-rprivate "$ROOTFS" 2>/dev/null || true

# KernelSU in the guest (0.4.39): the host-side helpers for its own modules
# and for a soft reboot of this system only (oneos_switch.sh's watcher runs
# guest_softreboot.sh). In $STAGE/tmp: root's, never the guest's /data. The
# modules go on once here, after the tree is private and before the check of
# One UI's partitions below; guest_modules.sh checks One UI's mounts itself too.
cat > "$STAGE/tmp/guest_modules.sh" <<'GUESTMODULES'
#!/system/bin/sh
# OneOS: this guest system's own KernelSU modules (data/oneos_ksu/modules, what
# its KernelSU app installs; One UI's never load here) onto its tree, the way
# KernelSU's magic mount does: a module's system/ files over the image's (vendor/,
# product/, system_ext/ and odm/ at those partitions), new files and folders
# through a tmpfs copy of the folder they go into, a folder with a .replace file
# as a whole. Every target is resolved inside the guest's tree; a path that
# leads out of it (an absolute link) is skipped. disable, remove, skip_mount and
# modules_update are honoured. Modules' scripts (post-fs-data.sh, service.sh),
# system.prop and sepolicy.rule are not run in a guest system. Run by
# guest_prepare.sh at the switch and by guest_softreboot.sh before the guest
# starts again; the previous application is undone first.
S=${ONEOS_TEST_STAGE:-/data/local/tmp/oneos}
R=$S/rootfs
K=$S/data/oneos_ksu
[ ! -f "$S/data/oneos_root/enabled" ] || K=$S/data/oneos_root/adb
M=$K/modules
U=$K/modules_update
L=$S/tmp/module_mounts
# The folder copies under the guest's private tree (no propagation to One UI's
# namespaces, unlike the stage's own folders on /data).
W=$R/data/oneos_ksu/.mirrors
[ -n "$BB" ] || for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do [ -x "$c" ] && { BB=$c; break; }; done
[ -x "$BB" ] && [ -d "$M" ] || { echo "Modules: none for this system"; exit 0; }
under() { case "$1" in "$R"|"$R"/*) return 0 ;; esac; return 1; }
# One UI's own mounts (everything outside the stage) before: compared at the end.
# and the module store itself (a mount there would be in /data's peer group).
outside() { awk -v s="$S/" -v k="$K/" 'index($2, s) != 1 || index($2, k) == 1 { print $2 }' /proc/1/mounts | sort; }
outside > "$S/tmp/module_outside.before"
record() { echo "$1" >> "$L"; }

# The last application (a soft reboot): its mounts off, deepest first.
if [ -f "$L" ]; then
    sort -r "$L" | while read -r t; do $BB umount -l "$t" 2>/dev/null; done
    rm -f "$L"
fi
# Never rm -r here: a copy still mounted would delete through its binds. The
# copies come off, then only their empty mount points go.
if [ -d "$W" ]; then
    for t in $(awk -v w="$W/" 'index($2, w) == 1 { print $2 }' /proc/self/mounts | sort -r); do $BB umount -l "$t" 2>/dev/null; done
    for t in "$W"/*; do [ -d "$t" ] && rmdir "$t" 2>/dev/null; done
    rm -f "$W/.mirrored"
fi
mkdir -p "$W" || { echo "Modules: no $W"; exit 0; }

# Cleanup scripts run in the guest root before deleting anything, never in host /data/adb.
# Bounded, and by SIGKILL (a shell waiting for a child acts on SIGTERM only after it): nothing
# here may hold the switch behind the splash (S22 Ultra 0.4.91, 2026-11-11: this step never
# returned, guest_runtime.sh's uninstall stage has the cause). Each uninstall.sh has its own
# 30 s. A bootstrap su the stopped cleanup left is ended by the pid it recorded.
if [ -f "$S/data/oneos_root/enabled" ]; then
    rm -f "$K/oneos/run/bootstrap.pid"
    "$BB" timeout -s KILL 150 "$BB" chroot "$R" /system/bin/sh /data/oneos_runtime.sh uninstall || {
        rc=$?
        if [ "$rc" = 137 ]; then
            echo "Modules: the guest's module cleanup did not end within 150 s and was stopped"
            bp=$(cat "$K/oneos/run/bootstrap.pid" 2>/dev/null)
            case "$bp" in ''|*[!0-9]*) ;; *)
                case "$("$BB" readlink "/proc/$bp/exe" 2>/dev/null)" in */oneos/bin/su) kill -KILL "$bp" 2>/dev/null ;; esac ;;
            esac
            rm -f "$K/oneos/run/bootstrap.pid"
        fi
        echo "Modules: the guest's module cleanup failed (exit $rc; its log: data/oneos_root/adb/oneos/run/session.log)"; exit 1; }
fi
# Remove wins over a pending update. Never delete an active module at button press.
for d in "$M"/* "$U"/*; do
    [ -d "$d" ] && [ ! -L "$d" ] && [ -f "$d/remove" ] || continue
    id=${d##*/}
    case "$id" in ''|.*|*[!A-Za-z0-9._-]*) echo "Modules: invalid module id"; exit 1 ;; esac
    [ ! -L "$M/$id" ] && [ ! -L "$U/$id" ] || exit 1
    rm -rf "$M/$id" "$U/$id" || exit 1
    echo "Modules: $id removed"
done
for d in "$U"/*; do
    [ -d "$d" ] && [ ! -L "$d" ] || continue
    id=${d##*/}
    case "$id" in ''|.*|*[!A-Za-z0-9._-]*) echo "Modules: invalid module id"; exit 1 ;; esac
    [ ! -L "$M/$id" ] || exit 1
    rm -rf "$M/$id" && mv "$d" "$M/$id" && rm -f "$M/$id/update" && echo "Modules: $id updated" || exit 1
done

# The image's folder for a path under a module's system/ (inside the tree only).
target() {
    case "$1" in
        vendor/*|product/*|system_ext/*|odm/*) set -- "$R/$1" "$R/system/$1" ;;
        *) set -- "$R/system/$1" ;;
    esac
    for c; do
        p=$($BB realpath "$($BB dirname "$c")" 2>/dev/null) || continue
        under "$p" && { echo "$p/${c##*/}"; return 0; }
    done
    return 1
}
# A tmpfs copy of folder $1 bound over it, so new entries can go in: every
# entry of the original bound into the copy (links copied).
mirror() {
    a=$1
    $BB awk -v m="$a" '$2 == m { f = 1 } END { exit !f }' "$W/.mirrored" 2>/dev/null && return 0
    under "$a" && [ -d "$a" ] && [ ! -L "$a" ] || return 1
    t=$W/$($BB echo "$a" | $BB md5sum | cut -c1-12)
    mkdir -p "$t" && $BB mount -t tmpfs -o mode=0755 tmpfs "$t" || return 1
    $BB chmod "$($BB stat -c %a "$a")" "$t"; $BB chown "$($BB stat -c %u:%g "$a")" "$t"
    for e in $(ls -A "$a"); do
        if [ -L "$a/$e" ]; then $BB cp -P "$a/$e" "$t/$e"
        elif [ -d "$a/$e" ]; then mkdir "$t/$e" && $BB mount --rbind "$a/$e" "$t/$e"
        else : > "$t/$e" && $BB mount --bind "$a/$e" "$t/$e"
        fi
    done
    # Private before anything goes on top: a bind of a /data file (a module's) is
    # in /data's peer group, and a mount on it would show up in One UI's /data.
    $BB mount --make-rprivate "$t" 2>/dev/null
    $BB mount --rbind "$t" "$a" || { $BB umount -l "$t"; return 1; }
    $BB mount --make-rprivate "$a" 2>/dev/null
    record "$a"
    echo "$a" >> "$W/.mirrored"
}
# Make folder $2 (an absolute path inside the tree) exist, mirroring the
# deepest existing ancestor so the new folders can be created.
ensure_dir() {
    [ -d "$1" ] && return 0
    p=$1
    while [ ! -d "$p" ]; do p=$($BB dirname "$p"); done
    under "$p" || return 1
    mirror "$p" || return 1
    mkdir -p "$1"
}

n_mod=0
for d in "$M"/*; do
    [ -d "$d" ] && [ ! -L "$d" ] || continue
    id=${d##*/}
    [ -e "$d/disable" ] && { echo "Modules: $id disabled"; continue; }
    n_mod=$((n_mod + 1))
    note=""
    for f in post-fs-data.sh service.sh post-mount.sh boot-completed.sh system.prop sepolicy.rule; do
        [ -f "$d/$f" ] && note="$note $f"
    done
    [ -n "$note" ] && echo "Modules: $id has$note, not run in a guest system"
    [ -e "$d/skip_mount" ] && { echo "Modules: $id: skip_mount"; continue; }
    [ -d "$d/system" ] || { echo "Modules: $id: nothing to mount"; continue; }
    files=0 new=0 skipped=0
    # Folders with .replace first, as a whole.
    for r in $(cd "$d/system" && find . -name .replace -type f 2>/dev/null | sed 's|^\./||; s|/\.replace$||'); do
        tg=$(target "$r") || { skipped=$((skipped + 1)); continue; }
        ensure_dir "$tg" && $BB mount --bind "$d/system/$r" "$tg" && $BB mount --make-rprivate "$tg" && record "$tg" && files=$((files + 1)) || skipped=$((skipped + 1))
    done
    for rel in $(cd "$d/system" && find . \( -type f -o -type l \) ! -name .replace 2>/dev/null | sed 's|^\./||'); do
        skip=0
        for r in $(cd "$d/system" && find . -name .replace -type f 2>/dev/null | sed 's|^\./||; s|/\.replace$||'); do
            case "$rel" in "$r"/*) skip=1 ;; esac
        done
        [ $skip = 1 ] && continue
        tg=$(target "$rel") || { skipped=$((skipped + 1)); continue; }
        if [ -f "$tg" ] && [ ! -L "$tg" ] && [ ! -L "$d/system/$rel" ]; then
            $BB mount --bind "$d/system/$rel" "$tg" && $BB mount --make-private "$tg" && record "$tg" && files=$((files + 1)) || skipped=$((skipped + 1))
        else
            dir=$($BB dirname "$tg")
            if ensure_dir "$dir" && mirror "$dir"; then
                if [ -L "$d/system/$rel" ]; then
                    rm -f "$tg"; $BB cp -P "$d/system/$rel" "$tg" && new=$((new + 1))
                else
                    [ -L "$tg" ] && rm -f "$tg"
                    : > "$tg" && $BB mount --bind "$d/system/$rel" "$tg" && $BB mount --make-private "$tg" && record "$tg" && new=$((new + 1)) || skipped=$((skipped + 1))
                fi
            else
                skipped=$((skipped + 1))
            fi
        fi
    done
    echo "Modules: $id: $files replaced, $new added, $skipped skipped"
done
# Nothing may have landed outside the guest's tree; if it did, all of it goes.
outside > "$S/tmp/module_outside.after"
LEAK=$(awk 'NR == FNR { b[$0] = 1; next } !($0 in b)' "$S/tmp/module_outside.before" "$S/tmp/module_outside.after")
if [ -n "$LEAK" ]; then
    for t in $(echo "$LEAK" | sort -r); do $BB umount -l "$t" 2>/dev/null; done
    [ -f "$L" ] && sort -r "$L" | while read -r t; do $BB umount -l "$t" 2>/dev/null; done
    rm -f "$L"
    echo "Modules: ERROR mounts outside the guest's tree ($(echo $LEAK)); all module mounts undone"
    exit 1
fi
echo "Modules: $n_mod enabled for this system ($M)"
GUESTMODULES
cat > "$STAGE/tmp/guest_softreboot.sh" <<'GUESTSOFTREBOOT'
#!/system/bin/sh
# OneOS: a soft reboot of the guest system only (KernelSU's soft reboot inside
# it, through the ksud wrapper; oneos_switch.sh's watcher runs this). Its
# processes stop the way return_to_oneui.sh stops them (every process in its
# mount namespace or on its root), the zygote sockets' pins come off, its own
# modules are applied again (guest_modules.sh), and guest_start.sh starts it
# again in a fresh namespace exactly as the switch did. One UI stays as the
# switch left it (framework stopped, its zygote kept down), and so do the
# session's host helpers (heat cap, keepers, watchdogs, the watcher). No /proc
# file but the namespace link and root of each process is read. Exit 0 once
# guest_start.sh runs again; anything else and the watcher returns to One UI.
S=/data/local/tmp/oneos
[ -n "$BB" ] || for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do [ -x "$c" ] && { BB=$c; break; }; done
[ -x "$BB" ] || { echo "soft reboot: no busybox"; exit 1; }
GUEST_NS=$(cat $S/guest_mntns 2>/dev/null)
HOST_NS=$(readlink /proc/1/ns/mnt)
GUEST_DEV=$(cat $S/guest_rootdev 2>/dev/null)
HOST_DEV=$(stat -L -c %d /proc/1/root/ 2>/dev/null)
[ "$GUEST_DEV" = "$HOST_DEV" ] && GUEST_DEV=""
[ -n "$GUEST_NS" ] && [ "$GUEST_NS" != "$HOST_NS" ] || { echo "soft reboot: no guest namespace recorded"; exit 1; }
[ -f $S/data/guest_start.sh ] && [ -f $S/data/zygote_exec ] || { echo "soft reboot: guest_start.sh or zygote_exec missing"; exit 1; }
if [ -f "$S/boot_status.sh" ]; then
    . "$S/boot_status.sh"
    oneos_boot_begin restart
    restart_generation=$(cat "$ONEOS_BOOT_DIR/generation")
    restart_wake="oneos_restart_$$"
    echo "$restart_wake" > /sys/power/wake_lock 2>/dev/null || true
    ( end=$(( $(date +%s) + 120 ))
      while [ "$(date +%s)" -lt "$end" ] && [ ! -f "$ONEOS_BOOT_DIR/stop" ] &&
            [ "$(cat "$ONEOS_BOOT_DIR/generation" 2>/dev/null)" = "$restart_generation" ]; do sleep 1; done
      echo "$restart_wake" > /sys/power/wake_unlock 2>/dev/null || true
    ) </dev/null >/dev/null 2>&1 &
    oneos_boot_event 'Stopping guest apps'
    oneos_boot_wait_ready 5 || echo 'Restart splash: retaining the guest app fallback until the renderer reconnects'
    oneos_boot_hold_display 'Restarting guest'
fi
echo "$(date +%T) soft reboot ($1): stopping the guest's processes"
# Two spawned commands for every process in every pass took 50 s a pass on a
# Galaxy A34 and ran the restart into the watcher's limit (0.4.93). So each
# pass starts with one listing (one ls over every process's namespace link, one
# stat over every root; the same two things the look below reads): a process it
# shows outside the guest's namespace and off the guest's root is passed over,
# every other one is looked at by itself as before, and only that look decides
# a kill. No listing, or a process missing from it, means that look and nothing
# else; a process the look found not to be the guest's is not looked at again
# in a later pass.
not_guest_awk='
    NF >= 3 && $(NF - 1) == "->" && $NF ~ /^mnt:\[[0-9]+\]$/ && $(NF - 2) ~ /\/[0-9]+\/ns\/mnt$/ {
        p = $(NF - 2); sub(/\/ns\/mnt$/, "", p); sub(/^.*\//, "", p); n[p] = $NF; next }
    NF == 2 && $1 ~ /^[0-9]+$/ && $2 ~ /\/[0-9]+\/root$/ {
        p = $2; sub(/\/root$/, "", p); sub(/^.*\//, "", p); r[p] = $1; next }
    END { for (p in n) if ((n[p] "") != (ns "") && (dev == "" || ((p in r) && (r[p] "") != (dev "")))) printf "%s ", p }'
host=" "
pass=1
while [ $pass -le 5 ]; do
    killed=0; looked=0; total=0; left=""
    other=" $( { timeout 10 ls -l /proc/[0-9]*/ns/mnt; timeout 10 stat -L -c '%d %n' /proc/[0-9]*/root; } 2>/dev/null |
        $BB awk -v ns="$GUEST_NS" -v dev="$GUEST_DEV" "$not_guest_awk") "
    for p in /proc/[0-9]*; do
        pid=${p#/proc/}
        total=$((total + 1))
        case "$other$host" in *" $pid "*) continue ;; esac
        looked=$((looked + 1))
        if [ "$(readlink "$p/ns/mnt" 2>/dev/null)" != "$GUEST_NS" ]; then
            [ -n "$GUEST_DEV" ] && [ "$(stat -L -c %d "$p/root/" 2>/dev/null)" = "$GUEST_DEV" ] || { host="$host$pid "; continue; }
        fi
        killed=$((killed + 1))
        [ $pass = 5 ] && left="$left $pid:$(cat "$p/comm" 2>/dev/null)"
        kill -9 "$pid" 2>/dev/null
    done
    [ $pass = 1 ] && echo "$(date +%T) soft reboot: killed $killed guest processes (looked at $looked of $total)"
    [ $killed -gt 0 ] || break
    pass=$((pass + 1)); sleep 0.3
done
[ $pass -le 5 ] || { echo "soft reboot: guest processes still running after 5 passes:$left"; exit 1; }
# The zygote sockets were bound onto themselves in init's namespace (the
# switch's protect_zygote_sockets): off, so guest_start.sh can make new ones.
for s in zygote usap_pool_primary; do
    f=/dev/socket/$s
    n=0
    while [ $n -lt 5 ] && $BB awk -v m="$f" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo; do
        $BB umount -l "$f" 2>/dev/null; n=$((n + 1))
    done
    rm -f "$f"
done
rm -f /dev/socket/hyos_spawner
# The guest vold's name (gvld) leaves servicemanager with its process.
n=0
while [ $n -lt 30 ] && service check gvld 2>/dev/null | grep -q ': found'; do n=$((n + 1)); sleep 0.1; done
command -v oneos_boot_event >/dev/null 2>&1 && oneos_boot_event 'Preparing guest modules'
# Restore recorded system.prop values before loading the next set of modules.
if [ -f "$S/data/oneos_root/enabled" ]; then
    "$BB" chroot "$S/rootfs" /system/bin/sh /data/oneos_runtime.sh restore-props || exit 1
fi
# This system's modules, applied again (installs, updates and removals since).
[ -f $S/tmp/guest_modules.sh ] || exit 1
BB=$BB /system/bin/sh $S/tmp/guest_modules.sh || exit 1
if [ -f "$S/data/oneos_root/enabled" ]; then
    # New ZIPs need customize.sh before their generated files are mounted.
    "$BB" chroot "$S/rootfs" /system/bin/sh /data/oneos_runtime.sh install || exit 1
    BB=$BB /system/bin/sh $S/tmp/guest_modules.sh || exit 1
fi
rm -f $S/data/oneos_rec_stop
setprop sys.boot_completed 0
setprop dev.bootcomplete 0
setprop service.bootanim.exit 0
command -v oneos_boot_event >/dev/null 2>&1 && oneos_boot_event 'Starting guest services'
echo "$(date +%T) soft reboot: starting the guest again"
echo "=== OneOS soft reboot $(date '+%F %T') ($1) ===" >> $S/data/takeover.log
# 0.5.56: the vendor audio HAL fresh for the new guest audioserver, as the switch does (oneos_switch.sh's list in
# host_audio_hal_svcs). Without it the QTI HAL kept the old audioserver's streams and the session had no sound at
# all, also after the audioserver was restarted (owner, A36 Evolution X, 11-30: two soft restarts, "speakers dead").
if [ -s "$S/host_audio_hal_svcs" ] && [ ! -L "$S/host_audio_hal_svcs" ]; then
    AHAL=$(tr -cd 'a-z0-9._ -' < "$S/host_audio_hal_svcs")
    for s in $AHAL; do setprop ctl.stop "$s"; done
    sleep 1
    for s in $AHAL; do setprop ctl.start "$s"; done
    echo "$(date +%T) soft reboot: audio HAL services restarted: ${AHAL:-none}"
fi
RP=""
for c in /data/adb/ksu/bin/resetprop /data/adb/ap/bin/resetprop /debug_ramdisk/resetprop /sbin/resetprop; do
    [ -x "$c" ] && { RP=$c; break; }
done
[ -n "$RP" ] || RP=$(command -v resetprop 2>/dev/null)
if [ -s "$S/host_boot_hardware" ] && [ ! -L "$S/host_boot_hardware" ]; then
    [ -n "$RP" ] && "$RP" -n ro.boot.hardware qcom 2>/dev/null &&
        echo "$(date +%T) soft reboot: ro.boot.hardware=qcom for new zygote64 preload"
fi
# Cross-SDK (host <=35, guest >=36): host netd's libnetd_updatable.so static
# constructor aborts if netd restarts while ro.build.version.sdk>=36 is active.
# Temporarily restore the host SDK around ctl.restart netd and leave
# data/netd_restarted so guest_start.sh does not restart netd under SDK >= 36.
_sr_hsdk=$(sed -n 's/^ro\.build\.version\.sdk=//p' "$S/guest_props.overridden" 2>/dev/null | head -n 1)
_sr_gsdk=$(getprop ro.build.version.sdk)
if [ -n "$RP" ] && [ "${_sr_hsdk:-0}" -gt 0 ] 2>/dev/null && [ "${_sr_hsdk:-0}" -le 35 ] 2>/dev/null && [ "${_sr_gsdk:-0}" -ge 36 ] 2>/dev/null; then
    _sr_gsdk_full=$(getprop ro.build.version.sdk_full)
    _sr_hsdk_full=$(sed -n 's/^ro\.build\.version\.sdk_full=//p' "$S/guest_props.overridden" 2>/dev/null | head -n 1)
    "$RP" -n ro.build.version.sdk "$_sr_hsdk" 2>/dev/null || true
    if [ -n "$_sr_hsdk_full" ]; then
        "$RP" -n ro.build.version.sdk_full "$_sr_hsdk_full" 2>/dev/null || true
    elif [ -n "$_sr_gsdk_full" ]; then
        "$RP" -n --delete ro.build.version.sdk_full 2>/dev/null || true
    fi
    setprop ctl.restart netd
    _nn=0
    while [ $_nn -lt 50 ]; do
        case "$(getprop init.svc.zygote)" in running|restarting) setprop ctl.stop zygote 2>/dev/null || true ;; esac
        case "$(getprop init.svc.zygote_secondary)" in running|restarting) setprop ctl.stop zygote_secondary 2>/dev/null || true ;; esac
        [ "$(getprop init.svc.netd)" = running ] && service check dnsresolver 2>/dev/null | grep -q ": found" && break
        _nn=$((_nn + 1)); sleep 0.2
    done
    setprop ctl.stop zygote 2>/dev/null || true
    [ -n "$(getprop init.svc.zygote_secondary)" ] && setprop ctl.stop zygote_secondary 2>/dev/null || true
    setprop ctl.stop bootanim 2>/dev/null || true
    "$RP" -n ro.build.version.sdk "$_sr_gsdk" 2>/dev/null || true
    [ -n "$_sr_gsdk_full" ] && "$RP" -n ro.build.version.sdk_full "$_sr_gsdk_full" 2>/dev/null || true
    : > "$S/data/netd_restarted"
    echo "$(date +%T) soft reboot: cross-SDK host netd restarted under SDK $_sr_hsdk ($(getprop init.svc.netd)) after $((_nn / 5))s"
fi
$BB unshare -m $BB sh $S/data/guest_start.sh </dev/null >>$S/data/takeover.log 2>&1 &
TP=$!
sleep 0.5
NEW_NS=$(readlink /proc/$TP/ns/mnt 2>/dev/null)
[ -n "$NEW_NS" ] && [ "$NEW_NS" != "$HOST_NS" ] || { echo "soft reboot: the new guest did not start"; exit 1; }
echo "$NEW_NS" > $S/guest_mntns
stat -c %d $S/rootfs > $S/guest_rootdev 2>/dev/null
# The new zygote's sockets pinned again once zygote_exec is app_process64.
( n=0
  while :; do
      ZP=$TP
      if [ -f "$S/data/oneos_root/enabled" ]; then
          ZP=$(cat "$S/data/oneos_root/adb/oneos/run/injection.pid" 2>/dev/null)
          case "$ZP" in ''|*[!0-9]*) ZP=$TP ;; esac
      fi
      case "$(readlink /proc/$ZP/exe 2>/dev/null)" in
          */app_process64) break ;;
          '') exit 0 ;;
      esac
      n=$((n + 1)); [ $n -lt 3000 ] || exit 0
      sleep 0.1
  done
  for s in zygote usap_pool_primary; do
      f=/dev/socket/$s
      [ -S "$f" ] && ! $BB awk -v m="$f" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo &&
          $BB mount --bind "$f" "$f" && echo "$(date +%T) soft reboot: $f pinned again"
  done ) </dev/null >>$S/auto_return.log 2>&1 &
g=$(cat $S/tmp/softreboot.gen 2>/dev/null); case "$g" in ''|*[!0-9]*) g=0 ;; esac
echo $((g + 1)) > $S/tmp/softreboot.gen
echo "$(date +%T) soft reboot: guest_start.sh running again (pid $TP, $NEW_NS), generation $((g + 1))"
exit 0
GUESTSOFTREBOOT
chmod 700 "$STAGE/tmp/guest_modules.sh" "$STAGE/tmp/guest_softreboot.sh"
rm -f "$STAGE/tmp/softreboot.gen" "$STAGE/tmp/module_mounts"
if [ -f "$STAGE/data/oneos_root/enabled" ]; then
    STAGE="$STAGE" /system/bin/sh "$STAGE/guest_runtime.sh" prepare || exit 3
    BB=$BB /system/bin/sh "$STAGE/tmp/guest_modules.sh" || exit 3
fi
if [ -d "$STAGE/data/oneos_ksu/modules" ]; then
    BB=$BB /system/bin/sh "$STAGE/tmp/guest_modules.sh" || echo "Modules: not applied (see above)"
fi

# Debloater (0.5.32): the apps the user ticked on the system's Debloat screen, hidden the way the One UI
# apps above are (a read-only tmpfs over the app's folder), so the guest boots without them. The image is
# never changed: Restore all in the app empties the list and the next start shows every app again. The app
# writes $STAGE/debloat.list through root's debloat verb ("<package><TAB><folder>" per line, folders as the
# image names them, checked there and again here). Only an app's own folder is hidden: one under an app,
# priv-app, del-app, del-app-pre or data-app folder, every part of the path a real folder of the image (no
# link), holding 1 to 4 APKs; never a shared folder such as product/overlay. This runs before the check
# below that nothing landed on One UI's own partitions. ONEOS_DEBLOAT=0 skips it for a session.
debloat_path_ok() {
    case "$1" in /*) ;; *) return 1 ;; esac
    [ ${#1} -le 200 ] || return 1
    case "$1" in *[!A-Za-z0-9._/+-]*|*//*|*/.*|*/) return 1 ;; esac
    case "$1" in */app/?*|*/priv-app/?*|*/del-app/?*|*/del-app-pre/?*|*/data-app/?*) ;; *) return 1 ;; esac
    _top=${1#/}; case "${_top%%/*}" in data|dev|proc|sys|mnt|storage|apex|vendor|odm|cache|metadata|sdcard|debug_ramdisk) return 1 ;; esac
    case "${1##*/}" in app|priv-app|del-app|del-app-pre|data-app|overlay|framework|lib|lib64|bin|etc|apex|system|product|system_ext|vendor) return 1 ;; esac
    return 0
}
debloat_real_dirs() { # <folder>: every part of $ROOTFS<folder> is a folder, none a link
    _d=$ROOTFS
    _rest=${1#/}
    while [ -n "$_rest" ]; do
        _c=${_rest%%/*}
        [ "$_c" = "$_rest" ] && _rest='' || _rest=${_rest#*/}
        _d="$_d/$_c"
        [ -d "$_d" ] && [ ! -L "$_d" ] || return 1
    done
    return 0
}
DB_PKGS=''
DB_N=0; DB_LISTED=0; DB_ABSENT=0
if [ -s "$STAGE/debloat.list" ] && [ ! -L "$STAGE/debloat.list" ] && [ "${ONEOS_DEBLOAT:-1}" = 1 ]; then
    DB_TAB=$(printf '\t')
    while IFS="$DB_TAB" read -r db_pkg db_path || [ -n "$db_pkg" ]; do
        [ -n "$db_pkg" ] || continue
        DB_LISTED=$((DB_LISTED + 1))
        [ $DB_LISTED -le 600 ] || { echo "Debloat: more than 600 lines, the rest left alone"; break; }
        case "$db_pkg" in *[!A-Za-z0-9._]*|.*|*.|*..*) echo "Debloat: line $DB_LISTED names no package, left alone"; continue ;; esac
        if ! debloat_path_ok "$db_path"; then echo "Debloat: '$db_path' ($db_pkg) is not an app's own folder, left alone"; continue; fi
        db_t=''
        for db_c in "$db_path" "/system$db_path" "${db_path#/system}"; do
            debloat_path_ok "$db_c" && debloat_real_dirs "$db_c" && { db_t="$ROOTFS$db_c"; break; }
        done
        if [ -z "$db_t" ]; then DB_ABSENT=$((DB_ABSENT + 1)); continue; fi
        db_apks=$($BB find "$db_t" -maxdepth 2 -name '*.apk' -type f 2>/dev/null | wc -l)
        if [ "$db_apks" -lt 1 ] || [ "$db_apks" -gt 4 ]; then
            echo "Debloat: ${db_t#"$ROOTFS"} holds $db_apks APKs, not one app's: left alone"; continue
        fi
        if awk -v m="$db_t" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo; then
            # Still one of the hidden apps (0.5.69: left out of DB_PKGS, it counted as shown again below).
            case " $DB_PKGS " in *" $db_pkg "*) ;; *) DB_PKGS="$DB_PKGS $db_pkg" ;; esac
            echo "Debloat: ${db_t#"$ROOTFS"} is hidden already"; continue
        fi
        if $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$db_t"; then
            DB_N=$((DB_N + 1))
            case " $DB_PKGS " in *" $db_pkg "*) ;; *) DB_PKGS="$DB_PKGS $db_pkg" ;; esac
        else
            echo "Debloat: could not hide ${db_t#"$ROOTFS"}"
        fi
    done < "$STAGE/debloat.list"
    echo "Debloat: hid $DB_N app folders ($(echo $DB_PKGS | wc -w) apps) of $DB_LISTED listed; $DB_ABSENT not in this image"
    [ -z "$DB_PKGS" ] || echo "Debloat: hidden:$DB_PKGS"
fi
# ColorOS's com.oplus.apprecover (the MDSService app in /my_stock) restores system apps the user
# uninstalled. Keep its image folder hidden for every ColorOS session, including soft restarts, so its
# recovery service cannot put those apps back. This path is present only in the supported ColorOS images.
# Preserve the user's existing debloat behavior and data/app update handling by recording the package in
# DB_PKGS, the same list used for other hidden apps below.
DB_RECOVER="$ROOTFS/my_stock/priv-app/MDSService"
if [ -d "$DB_RECOVER" ] && [ ! -L "$DB_RECOVER" ] && debloat_real_dirs /my_stock/priv-app/MDSService; then
    DB_APKS=$($BB find "$DB_RECOVER" -maxdepth 2 -name '*.apk' -type f 2>/dev/null | wc -l)
    if [ "$DB_APKS" -ge 1 ] && [ "$DB_APKS" -le 4 ]; then
        if awk -v m="$DB_RECOVER" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo; then
            DB_RECOVER_HIDDEN=1
        elif $BB mount -t tmpfs -o ro,size=4k,mode=755 tmpfs "$DB_RECOVER"; then
            DB_RECOVER_HIDDEN=1
            DB_N=$((DB_N + 1))
            echo "Debloat: hid ColorOS app recovery service (com.oplus.apprecover)"
        else
            DB_RECOVER_HIDDEN=0
            echo "Debloat: could not hide ColorOS app recovery service (com.oplus.apprecover)"
        fi
        if [ "$DB_RECOVER_HIDDEN" = 1 ]; then
            case " $DB_PKGS " in *" com.oplus.apprecover "*) ;; *) DB_PKGS="$DB_PKGS com.oplus.apprecover" ;; esac
        fi
    else
        echo "Debloat: ColorOS app recovery folder holds $DB_APKS APKs, left visible"
    fi
fi
# 0.5.69 (Tab A9 Wi-Fi, One UI 9.5, report 2d8ae3a4): an app updated from a store keeps its newer copy in
# data/app (~~<random>/<package>-<random>), which the system folder's hiding above leaves installed: Interpreter's
# BixbyInterpreter folder was hidden and the app was still there, updated again in that session. Each hidden
# app's data/app folder goes to data/oneos_debloat_updates/<package>/ and comes back when the app is shown again
# (below). Only folders named for the package, two levels down; ONEOS_DEBLOAT=0 skips both.
DB_UPD="$STAGE/data/oneos_debloat_updates"
if [ -n "$DB_PKGS" ] && [ -d "$STAGE/data/app" ] && [ ! -L "$STAGE/data/app" ] && [ "${ONEOS_DEBLOAT:-1}" = 1 ]; then
    DB_MOVED=''
    for db_pkg in $DB_PKGS; do
        for db_d in "$STAGE"/data/app/*/"$db_pkg"-* "$STAGE"/data/app/"$db_pkg"-*; do
            [ -d "$db_d" ] && [ ! -L "$db_d" ] || continue
            db_p=$(dirname "$db_d")
            mkdir -p "$DB_UPD/$db_pkg" && chmod 0700 "$DB_UPD" || continue
            if [ "$db_p" != "$STAGE/data/app" ] && [ "$(ls -A "$db_p" | wc -l)" = 1 ]; then
                mv "$db_p" "$DB_UPD/$db_pkg/" || continue          # ~~<random>/ holds only this app
            else
                mkdir -p "$DB_UPD/$db_pkg/.top" && mv "$db_d" "$DB_UPD/$db_pkg/.top/" || continue
            fi
            case " $DB_MOVED " in *" $db_pkg "*) ;; *) DB_MOVED="$DB_MOVED $db_pkg" ;; esac
        done
    done
    [ -z "$DB_MOVED" ] || echo "Debloat: store-updated copies set aside (data/oneos_debloat_updates):$DB_MOVED"
fi
# Apps shown again (A36 HyperOS, Restore all): HyperOS installs a data-app app once and lists it in
# data/system/preinstall_packages.xml; one listed there but missing is never installed again ("package had beed
# uninstalled: ... skip!"), so to it an app the Debloater hid was uninstalled by the user. data/oneos_debloat_hidden
# keeps the apps the last start hid; each one this start shows again leaves that file and its copies, and HyperOS
# installs it fresh. Apps the user uninstalled were never hidden by OneOS and stay out.
DB_PREV="$STAGE/data/oneos_debloat_hidden"
if [ -f "$DB_PREV" ] && [ ! -L "$DB_PREV" ]; then
    DB_BACK=''
    for db_pkg in $(head -c 65536 "$DB_PREV"); do
        case "$db_pkg" in *[!A-Za-z0-9._]*|.*|*.|*..*) continue ;; esac
        case " $DB_PKGS " in *" $db_pkg "*) ;; *) DB_BACK="$DB_BACK $db_pkg" ;; esac
    done
    if [ -n "$DB_BACK" ]; then
        # Their store-updated copies back into data/app (set aside above while they were hidden).
        DB_RET=''
        for db_pkg in $DB_BACK; do
            [ -d "$DB_UPD/$db_pkg" ] && [ ! -L "$DB_UPD/$db_pkg" ] || continue
            for db_d in "$DB_UPD/$db_pkg"/* "$DB_UPD/$db_pkg"/.top/*; do
                [ -d "$db_d" ] && [ ! -L "$db_d" ] || continue
                [ "${db_d##*/}" = .top ] && continue
                [ -e "$STAGE/data/app/${db_d##*/}" ] || mv "$db_d" "$STAGE/data/app/"
            done
            rmdir "$DB_UPD/$db_pkg/.top" 2>/dev/null; rmdir "$DB_UPD/$db_pkg" 2>/dev/null && DB_RET="$DB_RET $db_pkg"
        done
        [ -z "$DB_RET" ] || echo "Debloat: store-updated copies back in data/app:$DB_RET"
        DB_FIXED=''
        for db_x in preinstall_packages.xml preinstall_packages.xml.reservecopy preinstall_packages-backup.xml preinstall_packages.xml.fallback; do
            db_f="$STAGE/data/system/$db_x"
            [ -f "$db_f" ] && [ ! -L "$db_f" ] || continue
            grep -q '<preinstall_packages' "$db_f" 2>/dev/null || continue
            awk -v back=" $DB_BACK " '/<preinstall_package / && match($0, /name="[^"]*"/) {
                n = substr($0, RSTART + 6, RLENGTH - 7); if (index(back, " " n " ")) { gone++; next } }
                { print } END { exit !gone }' "$db_f" > "$db_f.oneos" &&
                # A new file moved over the old one with its owner, mode and label (A36: writing into
                # HyperOS's own 0660 file in place: "Operation not permitted").
                chown "$(stat -c %u:%g "$db_f")" "$db_f.oneos" && chmod "$(stat -c %a "$db_f")" "$db_f.oneos" &&
                { chcon "$(ls -Zd "$db_f" | awk '{ for (i = 1; i <= NF; i++) if ($i ~ /^u:object_r:/) { print $i; exit } }')" "$db_f.oneos" 2>/dev/null || true; } &&
                mv -f "$db_f.oneos" "$db_f" && DB_FIXED="$DB_FIXED $db_x"
            rm -f "$db_f.oneos"
        done
        echo "Debloat: shown again:$DB_BACK${DB_FIXED:+ (HyperOS installs them again: taken out of$DB_FIXED)}"
    fi
fi
if [ -n "$DB_PKGS" ]; then
    echo "$DB_PKGS" > "$DB_PREV" && chmod 0600 "$DB_PREV"
else
    rm -f "$DB_PREV"
fi

# Nothing of the guest on One UI's own partitions (host_part_mounts, top).
host_part_mounts > "$STAGE/host_part_mounts.after"
LEAKED=$(awk 'NR == FNR { b[$0] = 1; next } !($0 in b)' "$STAGE/host_part_mounts.before" "$STAGE/host_part_mounts.after")
if [ -n "$LEAKED" ]; then
    echo "ERROR: the setup mounted over One UI's own partitions:" $LEAKED
    for m in $(echo "$LEAKED" | sort -r); do $BB umount -l "$m" 2>/dev/null && echo "  unmounted $m"; done
    echo "Not starting the guest"
    exit 3
fi
echo "One UI's partitions: no mount added by the setup"

# Capture existing preferences before the first signed-launcher startup;
# the bounded worker overlays only the pinned APKs after package scanning.
STAGE="$STAGE" BB="$BB" /system/bin/sh "$STAGE/fold8_coloros.sh" addons-prepare || exit 3
# /system_ext's own mount (SEXT_MOUNT, top): the real folder with everything
# mounted under it so far, so /system_ext/... is what the guest's zygote sees.
if [ "$SEXT_MOUNT" = 1 ]; then
    if $BB mount --rbind "$ROOTFS/system/system_ext" "$ROOTFS/system_ext" &&
       $BB mount --make-rprivate "$ROOTFS/system_ext" 2>/dev/null &&
       [ "$(stat -c %d:%i "$ROOTFS/system_ext/framework" 2>/dev/null)" = "$(stat -c %d:%i "$ROOTFS/system/system_ext/framework" 2>/dev/null)" ]; then
        echo "/system_ext: bound to /system/system_ext (its own mount point for the guest)"
    else
        echo "ERROR: could not bind /system/system_ext onto /system_ext; not starting the guest"
        exit 3
    fi
fi
echo "=== ALL MOUNTS PREPARED SUCCESSFULLY $(date +%T) ==="
