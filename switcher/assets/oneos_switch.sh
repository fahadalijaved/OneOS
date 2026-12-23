#!/system/bin/sh
# The OneOS session: the userspace takeover (started from WeWaffles' OneLineage
# switch_to_lineage.sh).
STAGE="/data/local/tmp/oneos"
# ONEOS_APP=1 (session.env): started by the OneOS app's root script. Then every
# preflight check below has to pass. Without it (the owner's adb loop,
# scripts/deploy-phone.sh) the app-only checks are skipped and a few warn.
APP="${ONEOS_APP:-0}"
[ "$APP" = 1 ] || APP=0

# --- PREFLIGHT ------------------------------------------------------------
# Every refusal comes before the first change to the phone (SELinux, props,
# watchdogs, One UI's framework), so a refused switch leaves One UI exactly as
# it was. Up to run 35 system.raw was only checked at [4/6], after setenforce
# 0, the persist snapshot, the watchdogs, disable_rescue and the BPF update,
# and that exit undid none of them.
refuse() {
    echo "PREFLIGHT REFUSED: $*"
    echo "Nothing on the phone was changed; One UI keeps running."
    exit 2
}
app_refuse() {
    [ "$APP" = 1 ] && refuse "$*"
    echo "WARNING (no ONEOS_APP): $*"
}
# Owned by root and writable by root only (stat %A: group w is the 6th
# character, other w the 9th).
root_only() {
    case "$(stat -c '%u %A' "$1" 2>/dev/null)" in
        "0 "?????w*|"0 "????????w*) return 1 ;;
        "0 "*) return 0 ;;
    esac
    return 1
}
[ "$(id -u 2>/dev/null)" = 0 ] || refuse "not running as root"

# 0.5.29: Android's own logcat, first in PATH for this session and everything it starts (the watcher, the
# return, the capture). On a Galaxy S24 FE (reports e15e83eb, e3b995a7) the "logcat" root's shell found was
# another program ("error: unexpected argument '-d' found / Usage: logcat <COMMAND>"): the full session log
# stayed empty and the watcher's logcat checks (the guest's power-off request among them) saw nothing.
LOGCAT_BIN=""
for c in /system/bin/logcat $(command -v logcat 2>/dev/null); do
    [ -x "$c" ] || continue
    if timeout 5 "$c" -d -t 1 >/dev/null 2>&1; then LOGCAT_BIN=$c; break; fi
done
LC_PATH=$(command -v logcat 2>/dev/null)
# 0.5.31: S24 FE b1feb4d2: /system/bin/logcat itself was a bind mount of a root tool's file
# (/data/local/tmp/ksud-s25u-kdp, f2fs). Android's logcat is still under it: a wrapper runs it in a mount
# namespace of its own (a slave of One UI's, so the unmount stays in it) with that mount taken off. It execs
# "logcat" by name, so the capture's command line still starts with "logcat " (pgrep '^logcat ...').
# 0.5.65: every mount on it comes off, not only the top one (S24 FE R2560, 0.5.64: the preflight saw Android's logcat
# but the capture, started later, still ran the root tool: "unexpected argument '-b' ... Usage: logcat <COMMAND>").
LCW=/data/local/tmp/oneos_logcat_bin
if [ -z "$LOGCAT_BIN" ] && grep -q -F ' /system/bin/logcat ' /proc/self/mountinfo 2>/dev/null; then
    mkdir -p "$LCW" && rm -f "$LCW/logcat" &&
        printf '%s\n' '#!/system/bin/sh' \
            "exec /system/bin/unshare -m /system/bin/sh -c 'mount -o rslave none / || exit 1; for i in 1 2 3 4 5 6 7 8; do umount -l /system/bin/logcat 2>/dev/null || break; done; PATH=/system/bin:/system/xbin; export PATH; exec logcat \"\$@\"' logcat \"\$@\"" \
            > "$LCW/logcat.new" && chmod 755 "$LCW/logcat.new" &&
        if timeout 5 "$LCW/logcat.new" -d -t 1 >/dev/null 2>&1; then
            mv -f "$LCW/logcat.new" "$LCW/logcat" && LOGCAT_BIN="$LCW/logcat"
            echo "preflight: /system/bin/logcat is covered by a mount ($(grep -F ' /system/bin/logcat ' /proc/self/mountinfo | cut -d' ' -f4 | head -n 1)); Android's own logcat runs from under it for this session"
        else
            rm -f "$LCW/logcat.new"
        fi
fi
if [ "$LOGCAT_BIN" = "$LCW/logcat" ]; then
    PATH="$LCW:$PATH" && export PATH
elif [ -z "$LOGCAT_BIN" ]; then
    echo "preflight: no logcat that takes logcat's options (PATH's: ${LC_PATH:-none}; $(ls -l /system/bin/logcat 2>&1 | cut -c1-160); mounts on it: $(grep -F ' /system/bin/logcat ' /proc/self/mountinfo 2>/dev/null | cut -d' ' -f4,5,9 | tr '\n' ';')): this session's logs have no logcat"
elif [ "$LC_PATH" != "$LOGCAT_BIN" ]; then
    mkdir -p /data/local/tmp/oneos_logcat_bin && ln -sf "$LOGCAT_BIN" /data/local/tmp/oneos_logcat_bin/logcat &&
        PATH="/data/local/tmp/oneos_logcat_bin:$PATH" && export PATH
    echo "preflight: logcat in PATH was ${LC_PATH:-none} ($(timeout 5 "${LC_PATH:-/nonexistent}" -d -t 1 2>&1 | head -n 1 | cut -c1-120)); using $LOGCAT_BIN"
fi

# A store app's native helper run as a program (libtimer.so from an app's lib
# folder, as the shell user, argument "umhpipe") that works on kernel pipes:
# every S24-family kernel panic in free_pipe_info/pipe_read since 0.4.9x ran in
# that thread (0.5.03's timer_threads.txt, report 60192300, 11-13). Up to 0.5.27 it was
# not stopped here (the panic was thought to come when its pipe is freed) and the switch
# refused until the app was uninstalled or turned off; see 0.5.28 below.
# 11-19 report 176dcdab (S24 Ultra, 0.5.25, kernel panic in libtimer.so pid 1730): the app had been updated
# while its tool ran, and the tool's exe read ".../==deleted==/.../lib/arm64/libtimer.so (deleted)", which the
# pattern missed; the app's name is then taken from the command line (its old /data/app path).
# 0.5.28 (owner: "can we not just kill it ourselves before booting"): S24 users could not start any system
# since 0.5.24, also after uninstalling the app: an uninstalled or updated app's tool keeps running from its
# deleted file until a restart, and "Turn it off" did not see it there. OneOS now stops every libtimer.so
# program itself, wherever it was started from (deleted or not), before anything else; the watcher stops one
# that starts during the session too. The switch is refused only when one survives the kill.
timer_tools() { # pid and program of every process whose program is a libtimer.so
    for ex in /proc/[0-9]*/exe; do
        t=$(readlink "$ex" 2>/dev/null) || continue
        case "${t% (deleted)}" in */libtimer.so) p=${ex%/exe}; echo "${p##*/} $t" ;; esac
    done
}
TT=$(timer_tools)
if [ -n "$TT" ]; then
    echo "$TT" | while read -r tp tt; do
        echo "preflight: stopping an app's kernel tool, pid $tp ($tt): it crashed the kernel of S24 phones during OneOS sessions"
        kill -s KILL "$tp" 2>/dev/null
    done
    n=0
    while [ -n "$(timer_tools)" ] && [ $n -lt 10 ]; do sleep 0.3; n=$((n + 1)); done
    TT=$(timer_tools)
    if [ -n "$TT" ]; then
        tt=$(echo "$TT" | head -n 1 | cut -d' ' -f2-)
        a=${tt#/data/app/}; a=${a#*/}; a=${a%%/lib/*}; a=${a%%-*}
        case "$a" in */*|""|"$tt") a="an app" ;; esac
        refuse "the app $a runs a kernel tool (libtimer.so, pid $(echo "$TT" | head -n 1 | cut -d' ' -f1)) that crashed the kernel of S24 phones during OneOS sessions, and it did not stop: restart the phone, then switch again"
    fi
    echo "preflight: the kernel tool stopped"
fi

# Root tools: the root manager's own busybox and resetprop (KernelSU, APatch,
# Magisk), never whatever a search of /data finds (OneLineage fell back to
# `find /data -name busybox`). A missing resetprop is fatal: without it
# guest_props.sh can neither snapshot nor restore One UI's persist.* props.
BB=""
for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    [ -x "$c" ] && { BB=$c; break; }
done
RP=""
for c in /data/adb/ksu/bin/resetprop /data/adb/ap/bin/resetprop /debug_ramdisk/resetprop /sbin/resetprop; do
    [ -x "$c" ] && { RP=$c; break; }
done
if [ "$APP" != 1 ]; then
    [ -n "$BB" ] || BB=$(command -v busybox 2>/dev/null)
    [ -n "$RP" ] || RP=$(command -v resetprop 2>/dev/null)
fi
[ -n "$BB" ] && [ -x "$BB" ] || refuse "no busybox at the root manager's paths (/data/adb/ksu/bin, /data/adb/ap/bin, /data/adb/magisk)"
APPLETS=" $("$BB" --list 2>/dev/null | tr '\n' ' ') "
missing=""
for a in sh mount umount losetup unshare nsenter pivot_root setsid awk grep sed; do
    case "$APPLETS" in *" $a "*) ;; *) missing="$missing $a" ;; esac
done
[ -z "$missing" ] || refuse "$BB lacks the applets:$missing"
# guest_prepare.sh attaches system.raw read-only (losetup -r).
"$BB" losetup --help 2>&1 | grep -q -e '-[A-Za-z]*r' || app_refuse "$BB losetup shows no -r (read-only loop device)"
[ -n "$RP" ] && [ -x "$RP" ] || refuse "no resetprop at the root manager's paths: One UI's persist.* props could not be saved and restored"
FP=$(getprop ro.build.fingerprint 2>/dev/null)
[ -n "$FP" ] && [ "$("$RP" ro.build.fingerprint 2>/dev/null)" = "$FP" ] || refuse "$RP does not read properties"
command -v sha256sum >/dev/null 2>&1 || refuse "no sha256sum"
command -v getevent >/dev/null 2>&1 || app_refuse "no getevent: Volume Up + Volume Down could not return to One UI"

# init's mount namespace. One UI's installd and artd run there: binds made in
# any other namespace (a root shell can get its own, e.g. KernelSU's per-app
# mount namespace option) would never reach them, and they would write into
# One UI's real /data for the guest (run 25). The app's launch enters init's
# namespace with nsenter; the adb loop is run again there, once.
SELF_NS=$(readlink /proc/$$/ns/mnt 2>/dev/null)
INIT_NS=$(readlink /proc/1/ns/mnt 2>/dev/null)
if [ -z "$SELF_NS" ] || [ "$SELF_NS" != "$INIT_NS" ]; then
    if [ "$APP" != 1 ] && [ -z "$ONEOS_NS_REENTERED" ]; then
        echo "Not in init's mount namespace (${SELF_NS:-unreadable}, init ${INIT_NS:-unreadable}): running again in init's"
        export ONEOS_NS_REENTERED=1
        exec "$BB" nsenter -t 1 -m -- /system/bin/sh "$STAGE/oneos_switch.sh" "$@"
    fi
    refuse "not in init's mount namespace (this shell: ${SELF_NS:-unreadable}, init: ${INIT_NS:-unreadable})"
fi

# The stage's name up to app 0.3.6 (OneLineage's). The app's root script and
# scripts/deploy-phone.sh rename it to $STAGE, only while it is idle; a session
# never starts while it is still there, so nothing runs from two stages.
LEGACY_STAGE=/data/local/tmp/lineage_stage
if [ -d "$LEGACY_STAGE" ] && [ ! -L "$LEGACY_STAGE" ]; then
    [ -e "$STAGE" ] || [ -L "$STAGE" ] ||
        refuse "the stage is still at its old path $LEGACY_STAGE, not $STAGE: prepare again in the OneOS app (or run scripts/deploy-phone.sh), which renames it"
    refuse "both $STAGE and the old $LEGACY_STAGE are on this phone: OneOS uses one stage; move the one you do not need aside (e.g. to $STAGE.old-<epoch>, which the OneOS app lists under Old copies)"
fi
[ -d "$STAGE" ] && [ ! -L "$STAGE" ] || refuse "$STAGE is missing or not a directory"
root_only "$STAGE" || app_refuse "$STAGE is not root's or is writable by others ($(stat -c '%U:%G %A' "$STAGE" 2>/dev/null))"
[ -f "$STAGE/system.raw" ] || refuse "the guest image ($STAGE/system.raw) is not staged"
for f in oneos_switch.sh guest_prepare.sh guest_start.sh guest_props.sh return_to_oneui.sh libsec-ril-patch.sh \
         check_host_apex.sh bridges.sh fold8_coloros.sh guest_google.sh zygote_exec guards.txt services_patched.jar; do
    [ -f "$STAGE/$f" ] || refuse "$STAGE/$f is missing"
done
# The guarded jars: services_patched.jar, and oplus-services_patched.jar for a
# ColorOS image, miui-services_patched.jar and apprecovery.proinstaller_patched.jar
# for a HyperOS one (guards.txt lists what make-overlays.sh built;
# guest_prepare.sh refuses an image with oplus-services.jar or miui-services.jar
# that lacks them). A set's
# vold_patched and service.incremental_patched.so (Pixel 17, and ColorOS 17
# since 0.4.8) go with its guarded jars (the guest vold as "gvld", run 44), so
# they are checked the same way.
GUARD_JARS="services_patched.jar $(awk '/^#/ { next } $2 == "oplus-services_patched.jar" || $2 == "vold_patched" || $2 == "service.incremental_patched.so" ||
                                       $2 == "miui-services_patched.jar" || $2 == "apprecovery.proinstaller_patched.jar" ||
                                       $2 == "framework_patched.jar" || $2 == "miui-wifi-service_patched.jar" || $2 == "miui-telephony-common_patched.jar" ||
                                       $2 == "telephony-common_patched.jar" || $2 == "framework_patched_oneui95.jar" || $2 == "framework_patched_oneui8.jar" || $2 == "service-bluetooth_patched.jar" { print $2 }' "$STAGE/guards.txt")"

if [ "$APP" = 1 ]; then
    # Every staged file (files.sha256, written by the app's root script; all
    # but system.raw) is checked, not only the two guarded jars: the scripts,
    # zygote_exec, bridges.sh, surfaceflinger_patched, the other jars, the
    # payloads and the RROs are all bound or run as root.
    SUMS="$STAGE/files.sha256"
    [ -f "$SUMS" ] && [ ! -L "$SUMS" ] && root_only "$SUMS" || refuse "files.sha256 is missing, or not root's"
    bad=$(awk 'NF != 2 || length($1) != 64 || $1 ~ /[^0-9a-f]/ || $2 !~ /^[A-Za-z0-9_][A-Za-z0-9._-]*$/ ||
               $2 == "system.raw" || seen[$2]++ { print NR ": " $0 }' "$SUMS" | head -3)
    [ -z "$bad" ] || refuse "files.sha256 has malformed lines: $bad"
    for need in oneos_switch.sh guest_prepare.sh guest_start.sh guest_props.sh return_to_oneui.sh libsec-ril-patch.sh \
                check_host_apex.sh bridges.sh zygote_exec guards.txt $GUARD_JARS; do
        awk -v n="$need" '$2 == n { f = 1 } END { exit !f }' "$SUMS" || refuse "files.sha256 does not list $need"
    done
    while read -r sum name || [ -n "$sum" ]; do
        f="$STAGE/$name"
        [ -f "$f" ] && [ ! -L "$f" ] || refuse "$name (files.sha256) is missing or a link"
        root_only "$f" || refuse "$name is not root's or is writable by others"
        [ "$(sha256sum "$f" 2>/dev/null | cut -d' ' -f1)" = "$sum" ] || refuse "$name does not match files.sha256"
    done < "$SUMS"
    # A leftover the package does not carry would still be bound by
    # guest_prepare.sh (framework_patched.jar, libaudio*_patched.so,
    # PermissionController_patched.apk, an extra payload, an apex info list).
    for f in "$STAGE"/*; do
        [ -f "$f" ] || [ -L "$f" ] || continue
        n=${f##*/}
        case "$n" in
            # Runtime-patched session caches regenerated by guest_prepare.sh on each switch
            oneos_Settings_patched.apk|oneos_ColorPanoramicSystemUI_patched.apk|oneos_Wallpapers_patched.apk|\
            oneos_services_patched.jar|oneos_OplusScreenRecorder_patched.apk|oneos_KeyguardPersonalityClocks_patched.apk|\
            oneos_telephony_common_patched.jar|oneos_oplus_telephony_common_patched.jar|\
            surfaceflinger_unirender|.surfaceflinger_unirender.src|\
            libaudioflinger_sb_patched.so|liboplusvideoboostservice_patched.so|libaudioclientextimpl_patched.so|\
            oplus_performance_shared_patched.so|libqti-perfd-client_system_patched.so|libqti_performance_patched.so|\
            liboplus-uah-client_patched.so|rf_patch_*.so|rf_patch_*.so.src)
                [ ! -L "$f" ] && root_only "$f" || refuse "$n is a link or not root's" ;;
            *_patched*|*_payload.img|*.apk|clean_apex_info_list.xml)
                awk -v n="$n" '$2 == n { f = 1 } END { exit !f }' "$SUMS" ||
                    refuse "$n is in $STAGE but not in files.sha256 (left from an older stage)" ;;
        esac
    done
    # system.raw is verified once, at staging (10 GB); since then its identity
    # must be unchanged: "<size> <sha256>" and stat dev:inode:size:mtime.
    ID="$STAGE/system.raw.id"
    [ ! -L "$STAGE/system.raw" ] && root_only "$STAGE/system.raw" || refuse "system.raw is a link, or not root's"
    [ -f "$ID" ] && root_only "$ID" || refuse "system.raw.id is missing, or not root's"
    ID_STAT=$(tr '\n' ' ' < "$ID" | awk 'NF == 3 && $1 ~ /^[0-9]+$/ && length($2) == 64 && $2 !~ /[^0-9a-f]/ &&
        $3 ~ /^[0-9]+:[0-9]+:[0-9]+:[0-9]+$/ && split($3, s, ":") == 4 && s[3] == $1 { print $3 }')
    [ -n "$ID_STAT" ] || refuse "system.raw.id is not \"<size> <sha256> <dev:inode:size:mtime>\""
    [ "$(stat -c '%d:%i:%s:%Y' "$STAGE/system.raw" 2>/dev/null)" = "$ID_STAT" ] ||
        refuse "system.raw changed since it was verified (system.raw.id $ID_STAT, now $(stat -c '%d:%i:%s:%Y' "$STAGE/system.raw" 2>/dev/null))"
    # The ways back to One UI and the session log cannot be switched off from
    # the app: the root script never writes these keys, checked again here.
    ENVF="$STAGE/session.env"
    [ -f "$ENVF" ] && root_only "$ENVF" && grep -qx 'ONEOS_APP=1' "$ENVF" || refuse "session.env is missing, not root's, or lacks ONEOS_APP=1"
    RMAX=${ONEOS_RETURN_MAX:-600}; RBLACK=${ONEOS_RETURN_BLACK:-150}
    case "$RMAX:$RBLACK" in *[!0-9:]*|:*|*:) refuse "ONEOS_RETURN_MAX/ONEOS_RETURN_BLACK not numbers" ;; esac
    [ "$RMAX" -ge 300 ] && [ "$RMAX" -le 900 ] || refuse "ONEOS_RETURN_MAX=$RMAX (300..900)"
    [ "$RBLACK" -ge 60 ] && [ "$RBLACK" -le "$RMAX" ] || refuse "ONEOS_RETURN_BLACK=$RBLACK (60..ONEOS_RETURN_MAX)"
    # GTA9/gta9wifi: OneOSBootStatus (boot splash) crashes at ART startup on this Samsung kernel.
    # The guest runs fine but the black-screen timer fires at 150 s. Force both limits to 600 s
    # so the user gets the full session window to reach the home screen past the black splash.
    case "${ONEOS_PROFILE:-}" in gta9|gta9wifi|gta11wifi)
        RBLACK=600; RMAX=600
        export ONEOS_RETURN_BLACK=600 ONEOS_RETURN_MAX=600
        echo "oneos_switch: GTA9 splash workaround: ONEOS_RETURN_BLACK=600 ONEOS_RETURN_MAX=600"
    ;; esac
    [ "${ONEOS_RETURN_KEYS:-1}" = 1 ] || refuse "ONEOS_RETURN_KEYS=$ONEOS_RETURN_KEYS"
    # 0.4.7: the app's session.env asks for the in-place return (run 48); any
    # check that fails there still reboots (return_to_oneui.sh failsafe).
    case "${ONEOS_RETURN_MODE:-reboot}" in reboot|inplace) ;; *) refuse "ONEOS_RETURN_MODE=$ONEOS_RETURN_MODE" ;; esac
    [ "${ONEOS_LOGCAT:-1}" = 1 ] || refuse "ONEOS_LOGCAT=$ONEOS_LOGCAT"
    [ "${ONEOS_STOCK_SF:-0}" = 0 ] || refuse "ONEOS_STOCK_SF=$ONEOS_STOCK_SF"
    [ "${ONEOS_KEEP_FOLD_LAYOUT:-0}" = 0 ] || refuse "ONEOS_KEEP_FOLD_LAYOUT=$ONEOS_KEEP_FOLD_LAYOUT"
    # ColorOS's own use of the return chord would turn TalkBack on (run 34).
    [ "${ONEOS_GUEST_A11Y_SHORTCUT:-0}" = 0 ] || refuse "ONEOS_GUEST_A11Y_SHORTCUT=$ONEOS_GUEST_A11Y_SHORTCUT"
    case "${ONEOS_PREPARE_ONLY:-0}" in 0|1) ;; *) refuse "ONEOS_PREPARE_ONLY=$ONEOS_PREPARE_ONLY" ;; esac
    env | grep -q '^ONEOS_TUNNEL_' && refuse "ONEOS_TUNNEL_* set"
fi
# Google services in a Pixel guest (guest_prepare.sh, docs/pixel-guest.md):
# ONEOS_GUEST_GMS is 0 or 1, unset meaning 1, from the app and the adb loop
# alike; and not on together with ONEOS_GUEST_HIDE_GMS=1 when the payload is
# staged. guest_prepare.sh checks both again, with the guards and the stage's
# app ids, but only after One UI's framework is stopped.
case "${ONEOS_GUEST_GMS:-1}" in 0|1) ;; *) refuse "ONEOS_GUEST_GMS=$ONEOS_GUEST_GMS (0 or 1)" ;; esac
# Cool down when hot (the heat cap below): 0 or 1, unset meaning 1.
case "${ONEOS_HEAT_CAP:-1}" in 0|1) ;; *) refuse "ONEOS_HEAT_CAP=$ONEOS_HEAT_CAP (0 or 1)" ;; esac
case "${ONEOS_FULL_LOGS:-1}" in 0|1) ;; *) refuse "ONEOS_FULL_LOGS=$ONEOS_FULL_LOGS (0 or 1)" ;; esac
case "${ONEOS_SHARE_FILES:-0}" in 0|1) ;; *) refuse "ONEOS_SHARE_FILES=$ONEOS_SHARE_FILES (0 or 1)" ;; esac
[ "${ONEOS_GUEST_GMS:-1}" = 1 ] && [ "${ONEOS_GUEST_HIDE_GMS:-0}" = 1 ] && [ -f "$STAGE/gmssystem_payload.img" ] &&
    refuse "ONEOS_GUEST_GMS is on (the default) with gmssystem_payload.img staged, and ONEOS_GUEST_HIDE_GMS=1 hides Google services: set one of them to 0"
# The same guard and app-id checks as guest_prepare.sh, here so a refusal comes
# before One UI's framework stops (after it, guest_prepare's exit 3 reboots).
if [ "${ONEOS_GUEST_GMS:-1}" = 1 ] && [ -f "$STAGE/gmssystem_payload.img" ]; then
    for t in gatekeeper pdb apexd appid15000; do
        grep '^#' "$STAGE/guards.txt" 2>/dev/null | grep -qw "$t" ||
            refuse "Google services: guards.txt lacks the $t guard (ONEOS_GUEST_GMS=0 starts without Google services)"
    done
    awk -v ksu="me.weishu.kernelsu com.rifsxd.ksunext com.sukisu.ultra app.kitsusu.manager" 'BEGIN { split(ksu, a, " "); for (i in a) m[a[i]] = 1 } $2 ~ /^[0-9]+$/ && $2 >= 10000 && $2 <= 14999 && !($1 in m) { f = 1 } END { exit !f }' "$STAGE/data/system/packages.list" 2>/dev/null &&
        refuse "Google services: the stage has guest app ids 10000-14999 from before the app-id guard (a fresh guest data dir, or ONEOS_GUEST_GMS=0)"
fi

# The guarded framework jars (scripts/make-overlays.sh: storage, installd,
# power, sysrq and weaver guards). guest_prepare.sh checks them again.
for need in $GUARD_JARS; do
    sum=$(awk -v n="$need" '/^#/ { next } $2 == n {print $1}' "$STAGE/guards.txt")
    [ -n "$sum" ] && [ "$(sha256sum "$STAGE/$need" 2>/dev/null | cut -d' ' -f1)" = "$sum" ] ||
        refuse "$need is missing or not the guarded build in guards.txt"
done
# The guest vold as "gvld" takes both binaries (guest_prepare.sh refuses one
# alone too, but only once One UI's framework is stopped).
[ "$(awk '/^#/ { next } $2 == "vold_patched" { v = 1 } $2 == "service.incremental_patched.so" { i = 1 } END { print v + i }' "$STAGE/guards.txt")" = 1 ] &&
    refuse "guards.txt lists only one of vold_patched and service.incremental_patched.so (a half-built set)"
# The /data bridges (bridges.sh) and their floor, as guest_prepare.sh needs
# them; nothing may be left mounted under the stage or bridged from a session
# that never returned (the return reboots, which removes them).
BRIDGES=""
. "$STAGE/bridges.sh" || refuse "bridges.sh unreadable"
for need in app:app user:user user_de:user_de data:user/0 media:media; do
    case " $BRIDGES " in *" $need "*) ;; *) refuse "bridges.sh lacks $need" ;; esac
done
left=$(awk -v s="$STAGE/" 'index($5, s) == 1 {print $5}' /proc/self/mountinfo | head -3 | tr '\n' ' ')
[ -z "$left" ] || refuse "mounted under the stage ($left): a session is running or never returned; return to One UI (reboot) first"
for pair in $BRIDGES; do
    awk -v p="/data/${pair%%:*}" '$5 == p' /proc/self/mountinfo | grep -q . &&
        refuse "/data/${pair%%:*} is still bridged from an earlier session; return to One UI (reboot) first"
done
# Safe retention cap for $STAGE/attic/<epoch> directories (default: keep 2 newest).
# Only removes numeric epoch subdirs that are not symlinks, not referenced in mountinfo
# or loop backing_file, and contain neither system.raw nor data.
if [ "${ONEOS_ATTIC_PRUNE:-1}" = 1 ] && [ -d "$STAGE/attic" ] && [ ! -L "$STAGE/attic" ]; then
    ATTIC_KEEP="${ONEOS_ATTIC_KEEP:-2}"
    case "$ATTIC_KEEP" in ''|*[!0-9]*) ATTIC_KEEP=2 ;; esac
    _attic_idx=0
    _attic_pruned=0
    for _ad_name in $(ls -1 "$STAGE/attic" 2>/dev/null | grep -E '^[0-9]+$' | sort -rn); do
        _ad="$STAGE/attic/$_ad_name"
        [ -d "$_ad" ] && [ ! -L "$_ad" ] || continue
        _attic_idx=$((_attic_idx + 1))
        [ "$_attic_idx" -gt "$ATTIC_KEEP" ] || continue
        grep -qF "$_ad" /proc/1/mountinfo 2>/dev/null && continue
        grep -qF "$_ad" /sys/block/loop*/loop/backing_file 2>/dev/null && continue
        if [ -e "$_ad/system.raw" ] || [ -e "$_ad/data" ]; then
            continue
        fi
        rm -rf "$_ad" && _attic_pruned=$((_attic_pruned + 1))
    done
    [ "$_attic_pruned" -eq 0 ] || echo "Attic prune: removed $_attic_pruned old snapshot(s) (kept $ATTIC_KEEP newest)"
fi
# The gap splash (below): the OneOS app's GapSplashActivity, started by root
# (it is not exported). ONEOS_SPLASH_COMPONENT names another package/.Activity,
# e.g. com.wewaffles.onelineage/.SplashActivity for the old switcher.
SPLASH_COMPONENT="${ONEOS_SPLASH_COMPONENT:-com.fahadali.oneos/.ui.GapSplashActivity}"
case "$SPLASH_COMPONENT" in
    */*/*|/*|*/|*[!A-Za-z0-9._/]*) refuse "ONEOS_SPLASH_COMPONENT=$SPLASH_COMPONENT is not package/.Activity" ;;
    */*) ;;
    *) refuse "ONEOS_SPLASH_COMPONENT=$SPLASH_COMPONENT is not package/.Activity" ;;
esac
# One UI's property space. Each property context is one fixed-size file in
# /dev/__properties__ (prop_area: a 128-byte header, bytes_used first) that
# only grows: a property resetprop deletes leaves its slot behind until the
# next reboot. With the in-place return the phone does not reboot between
# sessions, and every session adds the guest's build properties (the persist.sys.*
# ones to the same area as persist.sys.disable_rescue). The S25 Ultra's second
# session of a night (485d5ffa, 0.4.17): init "__system_property_add failed"
# for persist.sys.disable_rescue, guest_props added 339 of 439, and guest_start.sh
# rightly refused to start the guest without it, after One UI was already
# stopped. Checked here instead, before anything changes.
pa_free() { # bytes left in the property area file $1
    s=$(stat -c %s "$1" 2>/dev/null)
    u=$("$BB" od -An -tu4 -N4 "$1" 2>/dev/null | tr -d ' ')
    case "$s:$u" in *[!0-9:]*|:*|*:) return 1 ;; esac
    echo $((s - 128 - u))
}
# Two areas: the one holding persist.sys.disable_rescue, and the one property
# names One UI's policy does not know land in (default_prop: every
# persist.vivo.*, ro.vivo.*... of a vivo guest). Properties are never removed,
# only blanked, so each session's new names stay until the phone restarts; the
# sixth OriginOS run found default_prop full (196476 of 196608 bytes) and its
# system_server died setting a persist.vivo property.
# vivo OriginOS adds about 380 persist names of its own at runtime (audio policy:
# persist.vivo.audio.*, persist.sys.audio.vapc.*), about 45 to 95 KB of
# default_prop a session by the seventh run's count: it starts only with room for it.
PA_CTX=$(getprop -Z persist.sys.disable_rescue 2>/dev/null)
PA_DEF=$(getprop -Z oneos.unknown.name.probe 2>/dev/null)
PA_NEED_CTX=16384; PA_NEED_DEF=16384
if grep -q ' vivo-services_patched\.jar$' "$STAGE/guards.txt" 2>/dev/null; then
    # 0.5.17: 72 KB, not 96 (S25 5e098b17: 86 KB left right after a restart, refused at every try; OriginOS
    # had started on S25s before). The first session after a restart fits the 45-95 KB it adds.
    PA_NEED_CTX=32768; PA_NEED_DEF=73728
    # A vivo session earlier in this boot left those names blanked in memory
    # (guest_props.sh store-on): the next one writes into the same slots.
    if [ "$(cat "$STAGE/guest_props.blanked.boot" 2>/dev/null)" = "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" ] &&
       [ "$(grep -c '^persist\.vivo\.' "$STAGE/guest_props.blanked" 2>/dev/null)" -ge 100 ]; then
        PA_NEED_CTX=16384; PA_NEED_DEF=32768
    fi
fi
for PA_FILE in "/dev/__properties__/${PA_CTX:-u:object_r:system_prop:s0}" "/dev/__properties__/${PA_DEF:-u:object_r:default_prop:s0}"; do
    PA_NEED=$PA_NEED_CTX; [ "$PA_FILE" = "/dev/__properties__/${PA_DEF:-u:object_r:default_prop:s0}" ] && PA_NEED=$PA_NEED_DEF
    if PA_LEFT=$(pa_free "$PA_FILE"); then
        # No OneOS session since the phone restarted: a restart cannot help, this phone's One UI leaves too
        # little room for this system (0.5.17, S25 5e098b17 restarted many times and got the same refusal).
        # (0.5.28: also /data/local/tmp/oneos_props.boot, which a new stage does not remove.)
        PA_BOOT=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
        if [ "$PA_LEFT" -lt "$PA_NEED" ] && [ "$(cat "$STAGE/guest_props.boot" 2>/dev/null)" != "$PA_BOOT" ] &&
           [ "$(cat /data/local/tmp/oneos_props.boot 2>/dev/null)" != "$PA_BOOT" ]; then
            # 0.5.28: what fills it, for the report (S25+ a957415a: 4 KB left in default_prop right after a
            # restart): the area's property names by their first two parts, the most first (names only).
            echo "Property area ${PA_FILE##*/}: $(getprop -Z 2>/dev/null | grep -cF "[${PA_FILE##*/}]") names; the most common prefixes:"
            getprop -Z 2>/dev/null | grep -F "[${PA_FILE##*/}]" | sed -n 's/^\[\([^].]*\.[^].]*\).*/\1/p' | sort | uniq -c | sort -rn | head -n 20
            refuse "This phone's One UI leaves too little property space for this system, even right after a restart ($((PA_LEFT / 1024)) KB left in ${PA_FILE##*/}, it needs $((PA_NEED / 1024)) KB). Choose another system; please send a report so we can look at it"
        fi
        [ "$PA_LEFT" -ge "$PA_NEED" ] ||
            refuse "One UI's property space is nearly full ($((PA_LEFT / 1024)) KB left in ${PA_FILE##*/}): the sessions since the phone last restarted used it up. Restart the phone, then switch again"
        [ "$PA_LEFT" -ge 49152 ] || echo "WARNING: One UI's property space is getting full ($((PA_LEFT / 1024)) KB left in ${PA_FILE##*/}); some of the other system's settings may not load. Restart the phone before the next session"
    else
        echo "WARNING: could not read the free property space in $PA_FILE"
    fi
done
# One UI's thermal HAL taken down by a root module. Galaxy S23 Ultra ColorOS
# report 6a474324 (0.4.73, GUEST_DEAD after 110 s): ZyC_ThermalKiller and
# kreapic-disable-thermal-universal were on; One UI's thermal service had no
# temperatures before the stop ("thermal service none"; the earlier sessions of
# that phone read 40 C), and init could not start the HIDL thermal HAL again
# (hwservicemanager: "Unable to set property ctl.interface_start to
# android.hardware.thermal@1.0::IThermal/default", 1140 times). Every
# system_server started after that waits for that HAL on its main thread
# (HardwarePropertiesManagerService.nativeInit: "Thermal AIDL service is not
# declared, trying HIDL", then "Waited one second for
# android.hardware.thermal@1.0::IThermal/default") until its watchdog kills it:
# ColorOS's after 72 s, then One UI's own after the in-place return after 69 s,
# and the return's failsafe restarted the phone. Asked while One UI's thermal
# service still answers, only when such a module is on.
TH_MODS=""
for m in /data/adb/modules/*; do
    [ -d "$m" ] && [ ! -f "$m/disable" ] && [ ! -f "$m/remove" ] || continue
    if printf '%s\n' "${m##*/}" | grep -q -i therm ||
       sed -n 's/^name=//p' "$m/module.prop" 2>/dev/null | head -n 1 | grep -q -i therm; then
        TH_MODS="$TH_MODS ${m##*/}"
    fi
done
if [ -n "$TH_MODS" ]; then
    if timeout 10 dumpsys thermalservice 2>/dev/null | grep -q '^HAL Ready: false'; then
        refuse "One UI's thermal HAL is not running (thermal service: HAL Ready: false) and a root module that turns thermal control off is on:$TH_MODS. The other system's framework would wait for that HAL and stop after a minute, and One UI's own after the return too. Turn the module off in your root manager, restart the phone, then switch again"
    fi
    echo "Thermal modules on:$TH_MODS (One UI's thermal service did not report HAL Ready: false)"
fi
echo "Preflight passed (ONEOS_APP=$APP, profile ${ONEOS_PROFILE:-none}, busybox $BB, resetprop $RP, mount namespace $SELF_NS)"

# Every ColorOS set (pull request #1 began it for the Z Fold8): copy One UI's
# Play services and Play Store APK files, never their data, while One UI's
# package manager still runs, after checking the stage's guards
# (switcher/assets/guest_google.sh). It never refuses: without a copy the guest
# starts without them.
STAGE="$STAGE" BB="$BB" /system/bin/sh "$STAGE/guest_google.sh" snapshot ||
    echo "!!! guest_google.sh snapshot failed; the guest starts without One UI's Play services"

# mksh keeps a short here-document in memory and writes a long one to a temp
# file in $TMPDIR, a directory it accepts once, when the shell starts, and
# does not look at again. Started from the app, every long heredoc of
# guest_prepare.sh after its [5d] bridges failed with "can't create
# temporary file : No such file or directory" (run 36a; S25U session
# f075d93a): the shells had a TMPDIR that existed at their start and was gone
# by then (an app's own cache folder under /data/user/0 is what the bridges
# hide; adb shell's TMPDIR=/data/local/tmp never showed it), so
# fix_app_dirs.sh, ensure_app_storage.sh, net_fix.sh and app_storage_loop.sh
# were never written. The stage's own folder, root's alone, kept for the
# whole session; a link in its place (a guest with root) is refused like the
# other staged paths. guest_start.sh sets its own after the pivot.
[ ! -L "$STAGE/tmp" ] || refuse "$STAGE/tmp is a symlink"
mkdir -p "$STAGE/tmp" && chown 0:0 "$STAGE/tmp" && chmod 0700 "$STAGE/tmp" || refuse "could not make $STAGE/tmp"
export TMPDIR="$STAGE/tmp"

# Out of the launching app's cgroup and away from the OOM killer:
# ActivityManager kills an app's whole cgroup when the app dies, and a switch
# killed half way leaves One UI stopped with nothing to bring it back.
# Everything started below inherits both.
echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
echo -1000 > /proc/$$/oom_score_adj 2>/dev/null

export BB
export RP
export STAGE

set_prop() {
    if [ -n "$RP" ] && [ -x "$RP" ]; then
        "$RP" "$1" "$2" 2>/dev/null || true
    else
        setprop "$1" "$2" 2>/dev/null || true
    fi
}

echo "=== OneOS guest takeover starting ==="
# Samsung's record of the phone's last reset as it stands at the switch (read
# only). Samsung keeps one record, the newest: Galaxy S25 FE reports 7bcdf946
# (ColorOS) and a7bbbb41 (Pixel), both HARD_RESET, sent a kernel panic
# (rt_mutex_adjust_prio_chain, RCNT 10 and 6) at uptime 204 s and 456 s of a
# later boot, 4 and 19 minutes after the session's own reset, with no session
# running: the session's own reset record was gone. RCNT (resets so far) and
# the uptime here tell the next report how many resets came after the switch.
echo "Last reset before this session: $(cat /proc/reset_reason 2>/dev/null | tr -d '\000\n' | head -c 40); $(head -c 600 /proc/extra 2>/dev/null | tr -d '\000' | tr '\n' ' ' | head -c 300); boot reasons $(getprop persist.sys.boot.reason.history | head -n 3 | tr '\n' ' '); uptime $(cut -d' ' -f1 /proc/uptime 2>/dev/null) s"
# One header per session in auto_return.log, which every session appends to:
# the app's last-session screen reads the outcome of the newest session only.
echo "=== OneOS session $(date '+%F %T') epoch $(date +%s) boot $(cat /proc/sys/kernel/random/boot_id 2>/dev/null) app $APP profile ${ONEOS_PROFILE:-none} return max ${ONEOS_RETURN_MAX:-600}s black ${ONEOS_RETURN_BLACK:-150}s keys ${ONEOS_RETURN_KEYS:-1} ===" >> "$STAGE/auto_return.log"
echo "preflight: switch start $(date +%T)"

# Prove resetprop can WRITE and DELETE a persist prop, not only read one (the
# preflight only read). Without this the snapshot below is useless and the
# return could not restore One UI's props: on some KernelSU/APatch builds
# resetprop cannot rewrite /data/property or rejects -p --delete, and that only
# showed up at return time. Its own throwaway prop, deleted again; a failure
# here is before the snapshot, so One UI is untouched.
if ! "$RP" -p persist.oneos.probe 1 2>/dev/null || [ "$("$RP" persist.oneos.probe 2>/dev/null)" != 1 ] ||
   ! "$RP" -p --delete persist.oneos.probe 2>/dev/null; then
    "$RP" -p --delete persist.oneos.probe 2>/dev/null
    echo "ERROR: resetprop cannot write persist props on this phone; not switching (One UI's props could not be restored on return)."
    exit 1
fi
# Snapshot the host's persist.* props before anything below or the guest can
# change them; return_to_oneui.sh puts them back (see guest_props.sh). This is
# the first change to the phone: if it fails, nothing else is done.
if ! /system/bin/sh "$STAGE/guest_props.sh" snapshot-persist; then
    echo "ERROR: One UI's persist.* props could not be saved; not switching."
    exit 1
fi
echo "preflight: persist snapshot done $(date +%T)"
setprop oneos.guest.powerctl "" 2>/dev/null
# "Back to One UI" in the guest's OneOS app (app-android/guest) is a file in
# that app's own data folder: /data/user/0/com.fahadali.oneos.guest/files/
# oneos_return in the guest, whose /data is $STAGE/data. The watcher below acts
# on it like on the keys; one left from an earlier session must not end this
# one as soon as it starts.
GUEST_RETURN_REQ="$STAGE/data/user/0/com.fahadali.oneos.guest/files/oneos_return"
GUEST_RESTART_REQ="$STAGE/data/user/0/com.fahadali.oneos.guest/files/oneos_restart"
# 0.5.17 (owner: full logs off by default, "can they enable them from guest app inside the OS and then
# it starts?"): Record full logs from now in the guest's OneOS app is a third request file there; the
# watcher below starts the session's full capture on it and says so in /data/oneos_bootui/full_logs.
GUEST_FULLLOGS_REQ="$STAGE/data/user/0/com.fahadali.oneos.guest/files/oneos_full_logs"
FULLLOGS_STATE="$STAGE/data/oneos_bootui/full_logs"
# 0.5.32 (owner, A36 ColorOS: level 3 "is better ... add a toggle in OneOS guest app"): Lighter animations in the
# guest's OneOS app is a fourth request file ("1" or "3"): the watcher sets ColorOS's persist.sys.oplus.anim_level,
# restarts its launcher and SystemUI, keeps the choice in data/oneos_anim_level for the next starts
# (guest_props.sh) and answers in /data/oneos_bootui/anim_level.
GUEST_ANIM_REQ="$STAGE/data/user/0/com.fahadali.oneos.guest/files/oneos_anim_level"
ANIM_STATE="$STAGE/data/oneos_bootui/anim_level"
rm -f "$GUEST_RETURN_REQ" "$GUEST_RESTART_REQ" "$GUEST_FULLLOGS_REQ" "$GUEST_ANIM_REQ"
# 12-20: the in-guest agent's state from an earlier session (guest_agent.sh, which guest_prepare.sh starts):
# the guest OneOS app's requests and the zips handed to it, the agent's answers (an old agent.info would show
# Share logs before this session's agent runs), the agent's root-only work folder in the stage's tmp, and the
# live fixes' host-only state and copies. A session that ended in a hard reset leaves them all; the OneOS app has
# read $STAGE/live before this launch. The guest's /data is checked for links first (a link there would point
# these deletions at One UI's own files).
rm -rf "$STAGE/live" "$STAGE/tmp/guest_agent"
if [ -d "$STAGE/data" ] && [ ! -L "$STAGE/data" ]; then
    rm -rf "$STAGE/data/oneos_live" "$STAGE/data/oneos_guest_agent"
    [ -d "$STAGE/data/oneos_bootui" ] && [ ! -L "$STAGE/data/oneos_bootui" ] && rm -rf "$STAGE/data/oneos_bootui/agent"
fi
# An earlier session's mark (it would make this session's report look like full logs were on).
rm -f "$STAGE/full_logs_mid.log" "$STAGE/full_logs_keep" "$STAGE/logcat_cut"
# One UI's protected state, recorded now and compared by return_to_oneui.sh:
# the FRP partition, gatekeeper's files and the APEX state. The guest is kept
# off all three (patches/guest_no_gatekeeper.py, guest_pdb_readonly.py,
# guest_no_apex_installs.py); a difference means a path the guards missed.
# Read only; it only logs.
host_state() {
    # One UI's FRP partition: the session points ro.frp.pst at the guest's own block (guest_props.sh).
    f=$(cat "$STAGE/host_frp_pst" 2>/dev/null); [ -n "$f" ] || f=$(getprop ro.frp.pst)
    f=$(readlink -f "$f" 2>/dev/null)
    [ -b "$f" ] && echo "frp $(sha256sum "$f" 2>/dev/null | cut -d' ' -f1)"
    for p in /data/misc/gatekeeper /data/apex/active /data/apex/sessions; do
        [ -d "$p" ] && find "$p" -type f -exec stat -c '%n %s %Y' {} + 2>/dev/null | sort
    done
}
echo "preflight: host state start $(date +%T)"
host_state > "$STAGE/host_state.before"
echo "preflight: host state done $(date +%T)"
# A Wi-Fi capture from an earlier session must not be pulled as this one's.
# Nor a fold test or a display capture: run 43's diag_fold was run 41's (lid
# events at 04:17, nothing cleared it), and its HALF_OPENED after a flat
# unfold nearly decided the run-44 posture fix. Nor the rounds (mkdir -p and
# overwrite: a file a round skips this time, such as a stack of an app that is
# not running, would be the last session's) and the return's capture.
rm -rf "$STAGE/diag_wifi" "$STAGE/diag_fold" "$STAGE/diag_display" "$STAGE/diag_pages" \
       "$STAGE/diag_20" "$STAGE/diag_40" "$STAGE/diag_90" "$STAGE/diag_final" "$STAGE/diag_return"
echo "Host state recorded: $(wc -l < "$STAGE/host_state.before") entries"
# This phone's camera hole, while One UI's display service still runs, for
# guest_props.sh (bar phones): the image's ro.oplus.display.screenhole.positon
# is its own phone's. The S25 (1080 px) got the Find X9 Ultra's 679..762
# (1440 px): left of it past the middle (540) is HOLE_RIGHT_TYPE in
# OplusStatusBarUtils.isHoleType, so the status icons ended next to the camera
# with the right half of the bar empty. The top bounding rect of the one
# default-capable internal display (S25: 511,0:569,103), or nothing.
# The rect is in the size One UI runs the panel at, which a guest may not:
# the S25 Ultra at One UI's FHD+ (1080 of its 1440 px) gave 521,0:560,72, and
# ColorOS, on the whole 1440 px panel, took that for a hole left of the
# middle (HOLE_LEFT_TYPE, session e98f44ff): the clock started right of it,
# next to the real camera. Scaled to the panel's physical width
# (cutoutPathParserInfo physicalDisplayWidth / displayWidth); see host_holes below.
# Where a guest runs the panel at another width, guest_panel_fit.sh (written
# before the guest starts, see there) places the property again for that width.
# One UI's display details (modes, cutout, density, render intent, color mode)
# are read in the background: they are needed before guest_prepare.sh builds the
# guest, but not before the rest of the preflight. One dumpsys in here has
# blocked for 10 s on this phone (see the probes), and nothing below needs the
# result, so the wait is just before [1/6].
# The Galaxy Tab S9 FE (pull request #371): defined before the background display
# subshell so the UI activator and setup-wizard checks inherit it too.
HOST_TAB_S9_FE=0
case "${ONEOS_PROFILE:-}:$(getprop ro.product.model)" in tab-s9-fe:*|tab-s9-fe-5g:*|*:SM-X51*) HOST_TAB_S9_FE=1 ;; esac
(
# cut_after <text> <marker> <end>: R = what follows the first <marker> in <text>, up to
# the first <end>; nothing when the text has no such marker. (A bare ${text#*marker}
# hands back the whole text then, and a panel without a cutout has no
# CutoutPathParserInfo: its width has to come out empty for the fallbacks below.)
cut_after() { case "$1" in *"$2"*) R=${1#*"$2"}; R=${R%%"$3"*} ;; *) R= ;; esac; }
rm -f "$STAGE/host_screenhole" "$STAGE/host_cover_screenhole" "$STAGE/host_holes"
# The display modes as One UI's SurfaceFlinger has them, while it is alive (a
# .log in the stage goes into the session's logs): HyperOS's SurfaceFlinger
# aborts at the first display connect on the S24 Ultra, S23 and Z Flip5 ("No
# matching frame rate modes" with an unrestricted policy) before it logs any.
timeout 10 dumpsys SurfaceFlinger --display-id > "$STAGE/display_modes_host.log" 2>&1
echo "preflight: display id done $(date +%T)"
# Each mode as SurfaceFlinger made it: hwc id, vsync, dpi, group and the VRR
# config (minFrameIntervalNs) the composer reports, and the peak rate taken
# from it. The S24 Ultra's 0.4.33 sessions showed One UI's 21 modes and the
# composer answering, yet HyperOS's SurfaceFlinger found no mode in an
# unrestricted policy; what it takes the peak rate from is the open question.
timeout 15 dumpsys SurfaceFlinger 2>/dev/null > "$STAGE/display_sf_host.txt"
grep -E 'activeMode=|[{]id=[0-9]+, hwcId=|peakRefreshRate=' "$STAGE/display_sf_host.txt" | head -n 120 | cut -c1-400 >> "$STAGE/display_modes_host.log"
echo "preflight: display sf done $(date +%T)"
timeout 10 dumpsys display 2>/dev/null > "$STAGE/display_host.txt"
timeout 5 dumpsys vibrator_manager 2>/dev/null > "$STAGE/vibrator_host.txt"
# Lines cut at 3000 characters; a longer DisplayDeviceInfo keeps its panel port and
# brightnessMaximum at the end, which guest_props.sh and guest_prepare.sh read (0.5.11:
# the S23 Ultra's 21 modes put them past 6000, and every system got the Fold's
# brightness scale instead of this panel's: a dim screen, report 049dac7b).
grep -E 'mSupportedModes|mActiveModeId|mDefaultModeId|DisplayModeRecord|mUserPreferredModeId|mDisplayModeSpecs|DisplayDeviceInfo\{' "$STAGE/display_host.txt" |
    awk 'length($0) <= 3000 || index($0, "DisplayDeviceInfo{") == 0 { print substr($0, 1, 3000); next }
        { t = ""
          if (match($0, /port=[0-9]+[},]/)) t = t " " substr($0, RSTART, RLENGTH)
          if (match($0, /brightnessMaximum [0-9.]+/)) t = t " " substr($0, RSTART, RLENGTH)
          print substr($0, 1, 3000) " ..." t }' >> "$STAGE/display_modes_host.log"
echo "preflight: display modes done $(date +%T)"
# 0.5.35 adaptive refresh (owner, A36 PixelOS: "how do we have adaptive proper refresh rate like OneUi does";
# 120 Hz all the time "will kill the battery for all devices"). Guests without ColorOS's own refresh logic are
# pinned at their top rate through SurfaceFlinger's backdoor (guest_start.sh), for the VRR panels' 1 Hz
# freezes and the panel left at 24 Hz (0.4.38-0.4.55). On a panel whose modes are separate seamless rates at
# or under 120 Hz (the A36: 120 and 60, no VRR config) the pin keeps the panel at its top mode but lets
# rendering go down to the lower mode's rate on a still screen (oneos_sf_kick.sh, render range), with
# SurfaceFlinger's content detection off (guest_props.sh), so whatever moves renders at the top rate.
# The panel itself stays at its top rate: letting DisplayManager switch the panel's modes is what the
# A36's optical fingerprint did not take (test 9: captures rejected until the panel was pinned again).
# Every internal display must qualify (One UI's SurfaceFlinger dump); VRR and single-mode panels keep
# [top, top]. ONEOS_GUEST_ADAPTIVE=0 keeps [top, top] everywhere.
ONEOS_GUEST_ADAPTIVE_PANEL=0
if [ "${ONEOS_GUEST_ADAPTIVE:-1}" = 1 ]; then
    ADP=$(awk '/^Display [0-9]+$/ { d = $2; ds[d] = 1; next } /^Display / { d = "" }
        d != "" && /^ *activeMode=\{id=[0-9]+,/ { r = $0; sub(/.*resolution=/, "", r); sub(/,.*/, "", r); act[d] = r }
        d != "" && /^ *\{id=[0-9]+, hwcId=/ { rr = $0; sub(/.*resolution=/, "", rr); sub(/,.*/, "", rr)
            v = $0; if (!sub(/.*vsyncRate=/, "", v)) v = 0; v = int(v + 0.5)
            vr = $0; if (sub(/.*vrrConfig=/, "", vr)) { sub(/[,}].*/, "", vr) } else vr = "N/A"
            k++; md[k] = d; mr[k] = rr; mv[k] = v; mvr[k] = vr }
        END { n = 0; ok = 1
            for (d in ds) { n++; c = 0; delete seen
                for (i = 1; i <= k; i++) if (md[i] == d && mr[i] == act[d]) {
                    if (mv[i] > 120 || mvr[i] != "N/A") ok = 0
                    if (mv[i] >= 48 && !(mv[i] in seen)) { seen[mv[i]] = 1; c++ } }
                if (c < 2) ok = 0 }
            print (n > 0 && ok) ? 1 : 0 }' "$STAGE/display_sf_host.txt" 2>/dev/null)
    [ "$ADP" = 1 ] && ONEOS_GUEST_ADAPTIVE_PANEL=1
fi
export ONEOS_GUEST_ADAPTIVE_PANEL
# The switch's later steps run in another process: the decision goes through the stage.
echo "$ONEOS_GUEST_ADAPTIVE_PANEL" > "$STAGE/adaptive_panel" 2>/dev/null
echo "preflight: adaptive refresh $ONEOS_GUEST_ADAPTIVE_PANEL (1: seamless modes at or under 120 Hz on every panel; ONEOS_GUEST_ADAPTIVE=${ONEOS_GUEST_ADAPTIVE:-1})"
for p in /sys/class/lcd/panel /sys/class/lcd/panel1; do
    [ -d "$p" ] || continue
    for n in vrr vrr_lfd; do echo "$p/$n (One UI): $(cat "$p/$n" 2>&1 | tr '\n' ' ' | cut -c1-600)"; done
done >> "$STAGE/display_modes_host.log"
# One UI's Privacy Display panel state ("on level"), set back at the return
# (return_to_oneui.sh): a HyperOS guest writes the same node
# (patches/hyperos_privacy_panel.py, docs/hyperos-privacy-display.md).
rm -f "$STAGE/screen_mode.host"
[ -r /sys/class/lcd/panel/screen_mode ] && head -c 16 /sys/class/lcd/panel/screen_mode > "$STAGE/screen_mode.host" 2>/dev/null
# HyperOS's partial privacy regions nearer the panel's edge (hyperos_sf_privacy_regions, docs/hyperos-privacy-display.md):
# Samsung's composer removes a region nearer to an edge than its offsets (2 px) plus the DimmingWidth of
# /vendor/etc/display/privacy_regions_offsets.xml (12 on the S26 Ultra: the width the panel fades the area's border
# over), so the guest's SurfaceFlinger kept 16 px free and a notification that ran off the screen left a readable
# strip there (owner, 2026-12-03: "doesnt go till the edge like the notif"). Off unless ONEOS_PD_EDGE=1: Samsung's
# file stays, and the strip with it. It ran in two sessions on that phone, with width 0 (the area reached 2 px from
# the edge, its border hard everywhere: "cover shape is too instant looks off") together with other changes to the
# regions that the owner did not keep; width 6 has not run. With ONEOS_PD_EDGE=1, for the session a copy with a
# smaller DimmingWidth is bound over the file in init's mount namespace, before the composer is restarted for the
# guest (guest_start.sh; it reads the file when it starts); the return takes it away before One UI's composer comes
# back (return_to_oneui.sh), and a reboot drops it anyway. The width is ONEOS_PD_FADE, 6 unless set: the border
# fades over 6 px and the area stops 8 px from the edge; 0 is the hard border, 2 px from the edge. guest_props.sh
# then gives the guest's SurfaceFlinger that width + 2 instead of 16 (debug.oneos.pd_edge), from the width in
# $STAGE/pd_edge_bound. Only for a HyperOS set whose SurfaceFlinger carries the regions patch, on a composer with
# privacy areas on (1 or 2); never wider than Samsung's own.
PDO=/vendor/etc/display/privacy_regions_offsets.xml
PDF=${ONEOS_PD_FADE:-6}
case "$PDF" in ''|*[!0-9]*) PDF=6 ;; esac
[ "$PDF" -le 12 ] || PDF=12
rm -f "$STAGE/pd_edge_bound"
# A copy an earlier session left bound (a return that did not finish) goes first, also with the step off: this
# session starts from Samsung's own file.
if [ -f "$PDO" ] && $BB awk -v m="$PDO" '$5 == m { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null; then
    $BB nsenter -t 1 -m -- $BB umount -l "$PDO" 2>/dev/null
    echo "preflight: privacy regions: a copy an earlier session left over $PDO taken away"
fi
case "$(getprop vendor.display.enable_privacy_layers)" in 1|2) PDL=1 ;; *) PDL=0 ;; esac
if [ "${ONEOS_PD_EDGE:-0}" = 1 ] && [ $PDL = 1 ] && [ -e /sys/class/lcd/panel/screen_mode ] && [ -f "$PDO" ] &&
   [ -f "$STAGE/miui-services_patched.jar" ] && [ -f "$STAGE/libsurfaceflinger_patched.so" ] && [ ! -L "$STAGE/libsurfaceflinger_patched.so" ] &&
   grep -q -a -F debug.oneos.pd_edge "$STAGE/libsurfaceflinger_patched.so"; then
    pd_width() { $BB nsenter -t 1 -m -- grep -o '<DimmingWidth>[0-9]*</DimmingWidth>' "$PDO" 2>/dev/null | head -n 1 | tr -cd '0-9'; }
    PDW=$(pd_width)
    case "$PDW" in
        '') echo "preflight: privacy regions: $PDO names no DimmingWidth; left as it is" ;;
        *)
            if [ "$PDW" -le "$PDF" ]; then
                echo "preflight: privacy regions: $PDO already has DimmingWidth $PDW"
                echo "$PDW" > "$STAGE/pd_edge_bound"
            else
                rm -f "$STAGE/privacy_regions_offsets.xml"
                $BB nsenter -t 1 -m -- sed "s|<DimmingWidth>[0-9]*</DimmingWidth>|<DimmingWidth>$PDF</DimmingWidth>|" "$PDO" > "$STAGE/privacy_regions_offsets.xml" &&
                    chown 0:0 "$STAGE/privacy_regions_offsets.xml" && chmod 644 "$STAGE/privacy_regions_offsets.xml" &&
                    chcon u:object_r:vendor_configs_file:s0 "$STAGE/privacy_regions_offsets.xml" &&
                    $BB nsenter -t 1 -m -- $BB mount --bind "$STAGE/privacy_regions_offsets.xml" "$PDO" &&
                    [ "$(pd_width)" = "$PDF" ] && echo "$PDF" > "$STAGE/pd_edge_bound"
                if [ -f "$STAGE/pd_edge_bound" ]; then echo "preflight: privacy regions: DimmingWidth $PDF (Samsung's $PDW) bound over $PDO for the session"
                else echo "preflight: privacy regions: could not bind a DimmingWidth $PDF copy over $PDO; regions keep 16 px from the edges"; fi
            fi ;;
    esac
fi
HLINE=$(grep 'DisplayDeviceInfo{' "$STAGE/display_host.txt" | grep 'type INTERNAL' | grep 'FLAG_ALLOWED_TO_BE_DEFAULT_DISPLAY')
echo "preflight: display hline done $(date +%T)"
# Shell globs, not sed: a greedy .* regex over the 6,849-byte DisplayDeviceInfo
# line took 3-5 s per parse on the phones (S25 Ultra, 0.4.73), which is what the
# display preflight's 10 s was.
cut_after "$HLINE" 'CutoutPathParserInfo{displayWidth=' ' '; HDW=$R
cut_after "$HLINE" 'physicalDisplayWidth=' ' '; HPW=$R
# 0.5.17: the height One UI runs the panel at (the Nothing power key's position, in the UI activator).
cut_after "$HLINE" 'CutoutPathParserInfo{displayWidth=' '}'; HDH=${R#*displayHeight=}; HDH=${HDH%% *}
case "$HDH" in ''|*[!0-9]*) HDH='' ;; esac
# Each panel's camera on the whole panel (the guests in the reports run every
# panel at its full size; guest_panel_fit.sh for one that does not), one line
# per internal panel with a top cutout, in host_holes:
#   <main|cover> <uniqueId> <panel px> <rect> <lens>|<rect spec px>|<lens spec px>|<One UI's rect> at <px>
# main is the largest panel (a bar phone's only one, a fold's or flip's inner
# one); host_screenhole gets its lens, host_cover_screenhole the cover's.
# - Size. One UI's rect is in the size One UI runs the panel at, and an Ultra's
#   One UI scales a @dp spec twice below full size: the S25 Ultra gave
#   521,0:560,72 at FHD+ (1080 of 1440 px; 695,0:747,96 scaled once, report
#   1b63fc7a) and 685,0:755,128 at QHD+ (4933a41d), the S24 Ultra the same
#   521,0:560,72 and 686,0:754,128. Scaled once it is 3/4 of the camera: 52 px,
#   2.7 mm at 498 ppi, where the S25 shows the same front camera as 58 px =
#   3.5 mm at 416 ppi (QHD+: 70 px = 3.6 mm). Distances from a centred @dp
#   spec's top centre scale by (physical / display width)^2, others by the ratio.
# - The lens. One UI's rect runs from the top edge to about the status bar's
#   bottom (S25 103/103 px, S23 98/98, S24 Ultra 128/129), the lens inside it.
#   ColorOS reads ro.oplus.display.screenhole.positon as the lens's own box (the
#   Find X9 Ultra's 679,40:762,123: 83 x 83, centred in its 0..160 framework
#   rect): StatusBarPaddingProvider.updatePaddingTopBottom centres the icons on
#   it, and SystemUIPlugin's capsule (seedling.base.k.b()) is the box's height
#   + 4 dp: One UI's 0..128 rect gave the S25 Ultra a 139 px capsule on a 128 px
#   bar (4933a41d: "calculatePosition: 128 Rect(685, 0 - 755, 128) Rect(685,
#   3 - 755, 142)", "config is error! 128 128 139"). A rect from the top edge
#   more than 15% taller than wide holds a round lens of its width, centred in
#   it; ONEOS_GUEST_HOLE_Y=bottom puts the lens at the rect's bottom, =rect keeps
#   One UI's rect. A spec that is the lens already (A56: a circle, 24..92) stays:
#   a circle spec (an arc, " a ") is the lens, the circle of the rect's width at
#   its bottom. Some builds start its bounds at the spec's M 0,0 above the circle
#   (A53 findings: 512,0:568,88 for "M 0,0 M 0,11.43 a 9.9,9.9 ...", the lens at
#   32..88; one A36 build 505,0:575,92 for the A56's circle at 24..92).
HOLES=$(printf '%s\n' "$HLINE" | awk -v ym="${ONEOS_GUEST_HOLE_Y:-center}" '
    match($0, /uniqueId="local:[0-9]+", [0-9]+ x [0-9]+/) {
        t = substr($0, RSTART + 10, RLENGTH - 10); id = t; sub(/".*/, "", id)
        sub(/^[^"]*", /, "", t); split(t, wh, / x /)
        if (id in area) next
        area[id] = wh[1] * wh[2]; if (area[id] > maxa) maxa = area[id]
        if (!match($0, /boundingRect=\{Bounds=\[Rect\(-?[0-9]+, -?[0-9]+ - -?[0-9]+, -?[0-9]+\), Rect\([0-9]+, [0-9]+ - [0-9]+, [0-9]+\)/)) next
        r = substr($0, RSTART, RLENGTH); sub(/.*Rect\(/, "", r); gsub(/[^0-9]+/, " ", r); split(r, b, " ")
        if (b[3] <= b[1] || b[4] <= b[2]) next
        dw = wh[1]; pw = wh[1]
        if (match($0, /CutoutPathParserInfo\{displayWidth=[0-9]+ displayHeight=[0-9]+ physicalDisplayWidth=[0-9]+/)) {
            c = substr($0, RSTART, RLENGTH); gsub(/[^0-9]+/, " ", c); split(c, cc, " "); dw = cc[1]; pw = cc[3]
        }
        if (dw <= 0 || pw <= 0) next
        sp = ""; if (match($0, /cutoutSpec=\{[^}]*\}/)) sp = substr($0, RSTART, RLENGTH)
        k = pw / dw; if (sp ~ /@dp/ && sp !~ /@left|@right|@bottom|@center_vertical/) k = k * k
        cx = pw / 2 + ((b[1] + b[3]) / 2 - dw / 2) * k; hw = (b[3] - b[1]) / 2 * k
        L = int(cx - hw + 0.5); R = int(cx + hw + 0.5); T = int(b[2] * k + 0.5); B = int(b[4] * k + 0.5)
        hl = L; hr = R; ht = T; hb = B
        if (sp ~ / a /) {
            if (B - T > R - L) { ht = B - (R - L); hb = B }
        } else if (ym != "rect" && T == 0 && B * 20 > (R - L) * 23) {
            ht = (ym == "bottom") ? B - (R - L) : int((B - (R - L)) / 2 + 0.5); hb = ht + R - L
        }
        d = hr - hl; if (hb - ht < d) d = hb - ht
        line[id] = sprintf("%s %d %d,%d:%d,%d %d,%d:%d,%d|M %g,%d L %g,%d L %g,%d L %g,%d Z|M %g,%g a %g,%g 0 1,0 0,%g a %g,%g 0 1,0 0,-%g Z|%d,%d:%d,%d at %d",
            id, pw, L, T, R, B, hl, ht, hr, hb, L - pw / 2, T, L - pw / 2, B, R - pw / 2, B, R - pw / 2, T,
            (hl + hr) / 2 - pw / 2, ht + (hb - ht - d) / 2, d / 2, d / 2, d, d / 2, d / 2, d, b[1], b[2], b[3], b[4], dw)
    }
    END { for (id in line) print ((area[id] == maxa) ? "main " : "cover ") line[id] }')
if [ -n "$HOLES" ]; then
    printf '%s\n' "$HOLES" > "$STAGE/host_holes"
    printf '%s\n' "$HOLES" | while IFS='|' read -r f rs ls raw; do
        set -- $f
        echo "Host camera hole: $1 panel $2 ($3 px): One UI's $raw px; rect $4, lens $5 (spec '$ls')"
    done
    HM=$(printf '%s\n' "$HOLES" | sed -n 's/^main [^ ]* [0-9]* [0-9,:]* \([0-9]*,[0-9]*:[0-9]*,[0-9]*\)|.*/\1/p' | head -n 1)
    HC=$(printf '%s\n' "$HOLES" | sed -n 's/^cover [^ ]* [0-9]* [0-9,:]* \([0-9]*,[0-9]*:[0-9]*,[0-9]*\)|.*/\1/p' | head -n 1)
    [ -n "$HM" ] && echo "$HM" > "$STAGE/host_screenhole"
    [ -n "$HC" ] && echo "$HC" > "$STAGE/host_cover_screenhole"
else
    echo "Host camera hole: not read (no internal panel with a top cutout)"
fi
# This phone's cutout and status bar height, for the UI activator's overlays in a
# Pixel guest (a Galaxy S26 Ultra user, 0.4.17: Pixel's bar far taller than the
# camera hole). The image's own device overlays (product, above OneOS's /oem
# ones) give it the Pixel's cutout and status bar height. One UI's cutout spec
# (cutoutSpec, "@dp", so the same at any resolution) and its status bar's height
# (the statusBars inset at One UI's resolution, scaled to the panel's like the
# hole), from a phone with one default-capable internal display only (a fold's
# two panels are left alone).
rm -f "$STAGE/host_statusbar" "$STAGE/host_no_cutout"
if [ "$(printf '%s\n' "$HLINE" | grep -c .)" = 1 ]; then
    cut_after "$HLINE" 'cutoutSpec={' '}'; HCS=$R
    HSB=$(timeout 10 dumpsys window 2>/dev/null | sed -n "s/.*type=statusBars frame=\[0,0\]\[$HDW,\([0-9]*\)\].*/\1/p" | head -n 1)
    echo "preflight: display statusbar done $(date +%T)"
    # The panel's corner radius (RoundedCorner{position=TopLeft, radius=<px>, ...}
    # at One UI's resolution): an image's own corners are its phone's (Infinity-X
    # on the S25 Ultra: radius 0, so SystemUI kept no clear of the curved corners).
    cut_after "$HLINE" 'RoundedCorner{position=TopLeft, radius=' ','; HRC=$R
    echo "preflight: display radius done $(date +%T)"
    # 0.5.35: One UI's status bar window is not always there to read (A36, 13:32: "height not read", the
    # status bar overlays then missing in PixelOS, owner: "what happened to statusbar"; every other session of
    # the day read 101 px). The last height read at this panel width stands in.
    if [ -n "$HSB" ] && [ -n "$HDW" ]; then
        echo "$HDW $HSB" > "$STAGE/host_statusbar_height.last"
    elif [ -n "$HDW" ] && [ -f "$STAGE/host_statusbar_height.last" ] && [ ! -L "$STAGE/host_statusbar_height.last" ]; then
        set -- $(head -c 32 "$STAGE/host_statusbar_height.last")
        if [ "${1:-}" = "$HDW" ]; then
            case "${2:-}" in [1-9][0-9]|[1-9][0-9][0-9]) HSB=$2; echo "Host status bar: not on screen now; the height read last time at $HDW px, $HSB px" ;; esac
        fi
    fi
    case "$HDW:$HPW:$HSB" in
        *[!0-9:]*|:*|*::*|*:) HSB='' ;;
        *) [ "$HDW" -gt 0 ] && HSB=$(( (HSB * HPW + HDW / 2) / HDW )) || HSB='' ;;
    esac
    case "$HDW:$HPW:$HRC" in
        *[!0-9:]*|:*|*::*|*:) HRC='' ;;
        *) [ "$HDW" -gt 0 ] && [ "$HRC" -gt 0 ] && HRC=$(( (HRC * HPW + HDW / 2) / HDW )) || HRC='' ;;
    esac
    case "$HCS" in *[!-0-9A-Za-z._,@\ ]*) HCS='' ;; esac
    echo "preflight: display cases done $(date +%T)"
    # The main panel's lens and One UI's rect as pixel specs of the whole panel
    # (host_holes above), for the UI activator: One UI's @dp spec, worked out in
    # a guest at the shared ro.sf.lcd_density (an Ultra's FHD+ 450) on the full
    # 1440 px panel, is 3/4 of the camera there (S24 Ultra, Nothing OS 3066a57c:
    # the guest's 695,0:746,96 for One UI's 686,0:754,128).
    HMP=$(printf '%s\n' "$HOLES" | sed -n 's/^main //p' | head -n 1)
    echo "preflight: display hmp done $(date +%T)"
    if [ -n "$HCS$HSB$HRC" ]; then
        { echo "spec=$HCS"; echo "height=$HSB"; echo "radius=$HRC"
          [ -n "$HMP" ] && printf '%s\n' "$HMP" | awk -F'|' '{ split($1, f, " "); print "hole=" f[4]; print "rect_px=" $2; print "hole_px=" $3 }'
        } > "$STAGE/host_statusbar"
        echo "Host status bar: cutout '${HCS:-none}', height ${HSB:-not read} px, corner radius ${HRC:-not read} px on the $HPW px panel; $(grep -E '^(hole|rect_px|hole_px)=' "$STAGE/host_statusbar" | tr '\n' ' ')"
    elif [ "$HOST_TAB_S9_FE" = 1 ] && [ -z "$HOLES" ] && [ -z "$HCS" ]; then
        : > "$STAGE/host_no_cutout"
    fi
fi
echo "preflight: display statusbar block done $(date +%T)"
# The panels' corner radius, for the guests the block above leaves out (0.4.76):
# ColorOS on any phone and every guest on a Fold. An image has its own phone's
# corners: the Find N6's 77 px in ColorOS 17 on the owner's Fold, whose panels
# are 15 px in One UI (11-10: "each time i open any app it shows rounded cutout
# before showing full page", Circle to Search's frame the same). The radius of
# every default-capable internal panel, each at its panel's resolution like the
# one above; the smallest, since one value serves both panels of a Fold and a
# corner cut too small only hides under the panel's own.
rm -f "$STAGE/host_corner_radius"
HCR=$(printf '%s\n' "$HLINE" | awk '
    function num(re,   t) { if (!match($0, re)) return ""; t = substr($0, RSTART, RLENGTH); sub(/.*=/, "", t); return t }
    { r = num("RoundedCorner[{]position=TopLeft, radius=[0-9]+"); if (r == "") { bad = 1; next }
      dw = num("CutoutPathParserInfo[{]displayWidth=[0-9]+"); pw = num("physicalDisplayWidth=[0-9]+")
      r += 0; if (dw + 0 > 0 && pw + 0 > 0) r = int((r * pw + dw / 2) / dw)
      n++; if (n == 1 || r < min) min = r }
    END { if (n > 0 && !bad && min > 0 && min <= 400) print min }')
case "$HCR" in
    ''|*[!0-9]*) echo "Host corner radius: not read ($(printf '%s\n' "$HLINE" | grep -c .) internal panels)" ;;
    *) echo "$HCR" > "$STAGE/host_corner_radius"
       echo "Host corner radius: $HCR px (the smallest of $(printf '%s\n' "$HLINE" | grep -c .) internal panels)" ;;
esac
# One UI's scale, for the guest's density (UI activator; standing rule: right on
# every phone and image): the density One UI runs its main panel at (Screen zoom
# included) and the width it runs it at. An Ultra's One UI runs its 1440 px panel
# at FHD+ (1080) with the shared ro.sf.lcd_density 450 (384 dp wide); the guest
# always runs the whole panel, so at that density it was 512 dp wide, a third too
# small (S24/S25 Ultra reports), and One UI's cutout spec (@dp) missed the camera.
# The main panel is the largest internal one: a bar phone's only panel, a flip's
# inner one. Recorded only while it is One UI's display 0 (dumpsys display's
# DisplayInfo: the active mode's width and the override density), so a flip
# switched shut leaves the guest at the base density.
# 0.5.59: One UI's own Dolby setting, while its audioserver still runs (S24 Ultra PixelOS 3ac668b3: One UI had Dolby
# off, OneOS turned it on with the Auto profile in the guest and short videos "pumped"). guest_start.sh follows it.
rm -f "$STAGE/data/oneos_host_dolby"
HDOLBY=$(timeout 10 dumpsys media.audio_flinger 2>/dev/null | grep -Eo 'dolby_(enable|profile)=[0-9]*' | tail -n 2 | tr '\n' ' ')
case "$HDOLBY" in *dolby_enable=*) [ -d "$STAGE/data" ] && echo "$HDOLBY" > "$STAGE/data/oneos_host_dolby"; echo "One UI's Dolby: $HDOLBY" ;; *) echo "One UI's Dolby: not read (the guest keeps Dolby on, Auto)" ;; esac
rm -f "$STAGE/host_display"
echo "preflight: display reset done $(date +%T)"
MLINE=$(printf '%s\n' "$HLINE" | while IFS= read -r l; do
            s=$(echo "$l" | sed -n 's/.*uniqueId="local:[0-9]*", \([0-9]*\) x \([0-9]*\), .*/\1 \2/p')
            [ -n "$s" ] && echo "$(echo "$s" | awk '{ print $1 * $2 }') $l"
        done | sort -n | tail -n 1 | cut -d' ' -f2-)
echo "preflight: display mline done $(date +%T)"
cut_after "$MLINE" 'uniqueId="local:' ' x '; cut_after "$R" '", ' ' x '; MW=$R
cut_after "$MLINE" 'CutoutPathParserInfo{displayWidth=' ' '; MDW=$R
cut_after "$MLINE" 'physicalDisplayWidth=' ' '; MPW=$R
# A panel without a cutout: One UI runs it at the size it reports.
[ -n "$MDW" ] || MDW=$MW
[ -n "$MPW" ] || MPW=$MW
# The main panel's full size in pixels, for guest_prepare.sh (the stable display
# size of an image made for another panel, 0.4.81).
MPH=$(printf '%s\n' "$MLINE" | sed -n 's/.*physicalDisplayWidth=[0-9]* physicalDisplayHeight=\([0-9]*\) .*/\1/p')
[ -n "$MPH" ] || MPH=$(printf '%s\n' "$MLINE" | sed -n 's/.*uniqueId="local:[0-9]*", [0-9]* x \([0-9]*\), .*/\1/p')
rm -f "$STAGE/host_panel_size"
case "$MPW:$MPH" in *[!0-9:]*|:*|*:) ;; *) [ "$MPW" -ge 320 ] && [ "$MPH" -ge 320 ] && echo "$MPW $MPH" > "$STAGE/host_panel_size" ;; esac
B0=$(grep -m1 'mBaseDisplayInfo=DisplayInfo{' "$STAGE/display_host.txt")
cut_after "$B0" ' mode ' ','; MODE0=$R
# The active mode's own entry, then its width: One UI 9 prints
# "{id=3, parentModeId=-1, sfModeId=0, flags=, width=1080, ...}", older ones "{id=3, width=1080, ...}".
cut_after "$B0" "{id=$MODE0, " '}'; cut_after "$R" 'width=' ','; H0W=$R
echo "preflight: display base done $(date +%T)"
echo "preflight: display size done $(date +%T)"
BOV=$(grep -m1 'mOverrideDisplayInfo=DisplayInfo{' "$STAGE/display_host.txt")
HUD=$(printf '%s\n' "$BOV" | sed -n 's/.* density \([0-9][0-9]*\) .*/\1/p' | head -n 1)
[ -n "$HUD" ] || HUD=$(printf '%s\n' "$B0" | sed -n 's/.* density \([0-9][0-9]*\) .*/\1/p' | head -n 1)
echo "preflight: display density done $(date +%T)"
case "$HUD:$MDW:$MPW:$H0W" in
    *[!0-9:]*|:*|*::*|*:) echo "Host display scale: not read (density '${HUD}', width '${MDW}' of '${MPW}' px, display 0 '${H0W}' px)" ;;
    *) if [ "$H0W" != "$MPW" ] && [ "$H0W" != "$MDW" ] && [ "$H0W" != "$MW" ]; then
           echo "Host display scale: One UI's display 0 ($H0W px) is not the main panel ($MPW px), not recorded"
       elif [ "$HUD" -gt 0 ] && [ "$MDW" -gt 0 ]; then
           echo "density=$HUD width=$MDW physical=$MPW" > "$STAGE/host_display"
           echo "Host display scale: density $HUD at $MDW of the $MPW px main panel ($((MDW * 160 / HUD)) dp wide)"
       fi ;;
esac
echo "preflight: display scale done $(date +%T)"
# The main panel's installOrientation (0..3, multiples of 90 deg), for guest_props.sh:
# tablets such as the Galaxy Tab S12 Ultra (SM-X940, MT6993) expose a landscape HWC
# mode (2960x1848) with a portrait touchscreen (1848x2960) and host SurfaceFlinger
# installOrientation 3 (ORIENTATION_270). Phone guest images default to ORIENTATION_0
# when ro.surface_flinger.primary_display_orientation is unset, leaving both screen
# and touch rotated/skewed.
rm -f "$STAGE/host_install_orientation"
HIO=$(printf '%s\n' "$MLINE" | sed -n 's/.*installOrientation \([0-3]\)[,} ].*/\1/p')
case "$HIO" in
    1|2|3) echo "$HIO" > "$STAGE/host_install_orientation"
           echo "Host install orientation: $HIO (panel installed rotated $((HIO * 90)) deg)" ;;
esac
# The cover panel of a fold, for guest_prepare.sh (ColorOS cover density): the
# smaller of the two default-capable internal displays, as
# "<uniqueId> <port> <width> <height> <xdpi>". The guest's SurfaceFlinger
# gives the panels the same ids (local:<id>) and ports as One UI's.
rm -f "$STAGE/host_cover_display"
if [ "${ONEOS_GUEST_FORM:-fold}" = fold ]; then
    # One record per panel (a dump may list a panel more than once).
    CVDS=$(printf '%s\n' "$HLINE" | while IFS= read -r l; do
        u=$(echo "$l" | sed -n 's/.*uniqueId="\(local:[0-9]*\)", \([0-9]*\) x \([0-9]*\), .*/\1 \2 \3/p')
        p=$(echo "$l" | sed -n 's/.*address [A-Za-z]*{[^}]*port=\([0-9]*\)[,}].*/\1/p')
        x=$(echo "$l" | sed -n 's/.*, density [0-9]*, \([0-9]*\)[.0-9]* x [.0-9]* dpi.*/\1/p')
        set -- $u
        [ -n "$3" ] && [ -n "$p" ] && [ -n "$x" ] && echo "$(($2 * $3)) $1 $p $2 $3 $x"
    done | sort -u)
    CVD=""
    [ "$(printf '%s\n' "$CVDS" | awk 'NF { print $2 }' | sort -u | wc -l)" = 2 ] &&
        CVD=$(printf '%s\n' "$CVDS" | sort -n | head -n 1 | cut -d' ' -f2-)
    if [ "$(echo "$CVD" | wc -w)" = 5 ]; then
        echo "$CVD" > "$STAGE/host_cover_display" && echo "Host cover display: $CVD"
    else
        echo "Host cover display: not read"
    fi
fi
# One UI's screen mode (Vivid) is a vendor render intent its composer applies
# (F8U: DisplayRenderIntent 258, renderIntent=0x102 on both panels); a guest's
# own SurfaceFlinger asks for COLORIMETRIC and every panel looked dull (0.4.38,
# ColorOS cover screen). The UI activator asks the guest's for the same one.
# Read here, while One UI's surfaceflinger still runs (never after [4b/6]).
rm -f "$STAGE/host_render_intent"
HRI=$(sed -n 's/^DisplayRenderIntent: \([0-9][0-9]*\)$/\1/p' "$STAGE/display_sf_host.txt" 2>/dev/null | head -n 1)
if [ -n "$HRI" ] && [ "$HRI" -ge 256 ] 2>/dev/null && [ "$HRI" -le 65535 ]; then
    echo "$HRI" > "$STAGE/host_render_intent" && echo "Host render intent: $HRI (One UI's screen mode, a vendor intent)"
else
    echo "Host render intent: ${HRI:-not read} (not a vendor intent; the guest keeps its own)"
fi
echo "preflight: render intent done $(date +%T)"
# One UI's color mode (F8U: SRGB, 7, on both panels, whatever is on screen). A
# Pixel guest's SurfaceFlinger moved the panels between SRGB and DISPLAY_P3
# every second or so while the camera or a photo was on screen (session
# 9455098f: 22 switches in 20 s; a visible flash each time). guest_props.sh
# and the UI activator keep the guest on One UI's mode (persist.sys.sf.color_mode,
# the composition color mode of transaction 1023).
rm -f "$STAGE/host_color_mode"
HCM=$(sed -n 's/^ *Current color mode: ColorMode::[A-Z0-9_]* (\([0-9][0-9]*\))$/\1/p' "$STAGE/display_sf_host.txt" 2>/dev/null | head -n 1)
case "$HCM" in
    [1-9]|[1-9][0-9]) echo "$HCM" > "$STAGE/host_color_mode" && echo "Host color mode: $HCM (the guest keeps it)" ;;
    *) echo "Host color mode: ${HCM:-not read} (the guest picks its own)" ;;
esac
echo "preflight: color mode done $(date +%T)"
echo "preflight: display reads done $(date +%T)"
) &
DISPLAY_READS=$!
# One UI's staged installs (Google Play system updates): 0.4.39 test2 returned in
# place with a train pending, and One UI's own system_server rebooted 5 s after
# it started ("Rollback staged install"). Logged for the next such return.
STG=$(timeout 10 pm list staged-sessions 2>/dev/null | grep -c 'sessionId')
[ "${STG:-0}" -gt 0 ] && echo "One UI has $STG staged install session(s): $(timeout 10 pm list staged-sessions 2>/dev/null | sed -n 's/.*appPackageName = \([^;]*\); isStaged = true; isReady = \([a-z]*\); isApplied = \([a-z]*\).*/\1(ready \2, applied \3)/p' | tr '\n' ' ')"
# KernelSU's manager inside the guest (0.4.39): the kernel knows the manager by
# the app id One UI gave it, so the guest's package manager gives the same
# package that id (patches/guest_ksu_manager_appid.py reads these two props) and
# the UI activator installs One UI's own copy of the app. Only a KernelSU manager
# (its kernel checks the uid) with an id below 15000 (no guest app has one).
# Off by default since 0.4.39 (owner): root grants for guest apps and Zygisk are
# not done yet; ONEOS_GUEST_KSU_MANAGER=1 turns it on. Off, nothing is staged and
# the UI activator removes a manager an earlier session installed in the guest.
echo "preflight: staged sessions done $(date +%T)"
setprop oneos.ksu.mgr_pkg "" 2>/dev/null
setprop oneos.ksu.mgr_appid "" 2>/dev/null
KSU_DIR="$STAGE/data/oneos_ksu"
rm -f "$KSU_DIR/manager" "$KSU_DIR/manager.apk" 2>/dev/null
if [ -x /data/adb/ksud ] && [ "${ONEOS_GUEST_KSU_MANAGER:-0}" = 1 ]; then
    KSU_PKG="" KSU_ID=""
    for p in me.weishu.kernelsu com.rifsxd.ksunext com.sukisu.ultra app.kitsusu.manager; do
        u=$(awk -v p="$p" '$1 == p { print $2 }' /data/system/packages.list 2>/dev/null)
        [ -n "$u" ] && { KSU_PKG=$p KSU_ID=$u; break; }
    done
    KSU_APK=$(timeout 10 pm path "$KSU_PKG" 2>/dev/null | sed -n 's/^package://p' | grep '/base\.apk$' | head -n 1)
    case "$KSU_ID" in
        1[0-4][0-9][0-9][0-9]) ;;
        *) KSU_ID="" ;;
    esac
    if [ -n "$KSU_PKG" ] && [ -n "$KSU_ID" ] && [ -f "$KSU_APK" ] && mkdir -p "$KSU_DIR" &&
       cp -f "$KSU_APK" "$KSU_DIR/manager.apk.new" && mv -f "$KSU_DIR/manager.apk.new" "$KSU_DIR/manager.apk"; then
        chmod 755 "$KSU_DIR"; chmod 644 "$KSU_DIR/manager.apk"
        echo "$KSU_PKG $KSU_ID" > "$KSU_DIR/manager"
        setprop oneos.ksu.mgr_pkg "$KSU_PKG"
        setprop oneos.ksu.mgr_appid "$KSU_ID"
        echo "KernelSU manager for the guest: $KSU_PKG, One UI's app id $KSU_ID ($(stat -c %s "$KSU_DIR/manager.apk") bytes staged)"
    else
        rm -f "$KSU_DIR/manager" "$KSU_DIR/manager.apk"
        echo "KernelSU manager for the guest: none (package '${KSU_PKG:-none}', app id '${KSU_ID:-none}', apk '${KSU_APK:-none}')"
    fi
fi

# What a return without a reboot compares against (return_to_oneui.sh): One
# UI's APEX devices, props, SELinux mode and the servicemanager names it keeps,
# recorded while One UI is still whole. Read only; without it the return reboots.
echo "preflight: return baseline start $(date +%T)"
/system/bin/sh "$STAGE/return_to_oneui.sh" baseline
echo "preflight: return baseline done $(date +%T)"
echo "preflight: guest baseline start $(date +%T)"
STAGE="$STAGE" /system/bin/sh "$STAGE/guest_runtime.sh" baseline || {
    echo 'Guest root baseline failed before stopping One UI; switch cancelled'
    exit 3
}
echo "preflight: guest baseline done $(date +%T)"

# Full logcat of the session (host and guest share logd) for pull-run-logs.sh.
# Started here so no session runs without it: run 31 was launched without the
# separate capture, and the reboot back to One UI emptied the buffers. A
# capture that is already running (started by hand) is kept; otherwise the
# previous session's files move to oneos_logs.prev. ONEOS_LOGCAT=0 skips it.
# Size (run 44): 24 rotated files of 32 MiB and the current one, 800 MiB at
# most (the app's free-space gate counts 1 GiB for logs). Run 44 wrote 56 MiB
# in 8 minutes after a 45 MiB dump of One UI's history: about 1.7 h at its
# average rate, 1 h at its peak; with 11 x 20 MiB the rotation would have
# started dropping the oldest files (One UI's history, then the switch and the
# guest's boot) after about 26 minutes. The watcher's 90 s round also keeps
# the files of the boot in $LOGS/head (hard links, below).
LOGS=/data/local/tmp/oneos_logs
# LOGCAT_HEAD=1 only for a capture this session starts: a capture already
# running (by hand, or the last session's within the 120 s before
# return_to_oneui.sh stops it) keeps its head/, which may hold the boot of an
# earlier session that its rotation has dropped since.
LOGCAT_HEAD=0
# ONEOS_FULL_LOGS=0 (Full session logs off in the app): no capture, so no head/ either
# (LOGCAT_HEAD stays 0 and the 90 s round skips its links); the reports then have the
# stage logs, sound_watch.log and the diag snapshots only. A capture already running
# (by hand, or the last session's before its stop) is left alone.
if [ "${ONEOS_LOGCAT:-1}" = 1 ] && [ "${ONEOS_FULL_LOGS:-1}" != 1 ]; then
    # An earlier session's files move to oneos_logs.prev, as a new capture does, so this
    # session's report never carries them as its own.
    if ! pgrep -f "^logcat .*$LOGS/boot.log" >/dev/null 2>&1; then
        rm -rf "$LOGS.prev"; [ -d "$LOGS" ] && mv "$LOGS" "$LOGS.prev"
    fi
    echo "Logcat capture: off (Full session logs off in the app)"
    if [ -d "$STAGE/data/oneos_bootui" ]; then echo 0 > "$FULLLOGS_STATE" && chmod 644 "$FULLLOGS_STATE"; fi
elif [ "${ONEOS_LOGCAT:-1}" = 1 ]; then
    # pgrep -f matches the same "^logcat ... boot.log" command line in one
    # process. The loop it replaces forked tr and grep for each of ~1100 pids:
    # 1.6 s with One UI idle (measured 22 Oct, pgrep 49 ms), and it runs before
    # the gap splash below, which in run 33 reached ActivityTaskManager 6 s
    # after the switch started (adbd 14:40:51.03, START 14:40:57.03).
    lp=$(pgrep -f "^logcat .*$LOGS/boot.log" 2>/dev/null | head -1)
    if [ -n "$lp" ]; then
        # The last return stops its capture two minutes after One UI is up
        # (return_to_oneui.sh) unless its token is gone: this session keeps it.
        rm -f "$LOGS/logcat.stop"
        echo "Logcat capture already running (pid $lp): kept, its head/ left as it is"
    else
        rm -rf "$LOGS.prev"; [ -d "$LOGS" ] && mv "$LOGS" "$LOGS.prev"
        mkdir -p "$LOGS"
        # 0.5.20: through a small script that logs the end of the capture with its exit status (several Galaxy
        # S24+/S24 FE sessions with full logs on had no capture at all, "0 files of the boot kept": the process had
        # gone and nothing said when or why); the watcher's rounds start it again if it ended early (see there).
        # 0.5.28: on a Galaxy S24 FE (report e15e83eb, full logs on) "logcat -b all" ended at once with exit 2,
        # every time the watcher started it again, so the report had no logcat. Its error now goes to
        # auto_return.log, and a capture that ends that way within 5 s runs again on the standard buffers.
        # 0.5.32: the error's first lines, not its last two (S24+ 1c280b57: the fallback failed the same way and
        # the log kept only logcat's closing "For more information, try '--help'.").
        printf '%s\n' '#!/system/bin/sh' \
            "t=\$(date +%s)" \
            "logcat -b all -v threadtime -f $LOGS/boot.log -r 32768 -n 24 2>$STAGE/logcat_capture.err" \
            "s=\$?" \
            "echo \"\$(date) logcat capture ended: exit \$s (\$(ls $LOGS 2>/dev/null | wc -l) files in $LOGS) \$(grep -v '^ *\$' $STAGE/logcat_capture.err 2>/dev/null | head -n 3 | tr '\\n' ' ')\" >> $STAGE/auto_return.log" \
            "[ \$s != 0 ] && [ \$((\$(date +%s) - t)) -lt 5 ] || exit 0" \
            "echo \"\$(date) logcat capture: again on the main, system, crash, events and radio buffers\" >> $STAGE/auto_return.log" \
            "logcat -b main,system,crash,events,radio -v threadtime -f $LOGS/boot.log -r 32768 -n 24 2>$STAGE/logcat_capture.err" \
            "s=\$?" \
            "echo \"\$(date) logcat capture ended: exit \$s (\$(ls $LOGS 2>/dev/null | wc -l) files in $LOGS) \$(grep -v '^ *\$' $STAGE/logcat_capture.err 2>/dev/null | head -n 3 | tr '\\n' ' ')\" >> $STAGE/auto_return.log" \
            > "$STAGE/logcat_capture.sh"
        $BB setsid sh "$STAGE/logcat_capture.sh" </dev/null >/dev/null 2>&1 &
        LOGCAT_HEAD=1
        echo "Logcat capture: $LOGS/boot.log"
    fi
    if [ -d "$STAGE/data/oneos_bootui" ]; then echo 1 > "$FULLLOGS_STATE" && chmod 644 "$FULLLOGS_STATE"; fi
fi
# Sound and vibration watch (0.4.58): rings, vibrations, audio effects and
# crashes of the session in a small log of its own ($STAGE/sound_watch.log,
# collected with the other stage logs). The capture above keeps the start and
# the end of a session; the rings in the middle of report 4933a41d ("the
# vibration style for call is not strong": rings at 12:51 and 13:07 of a
# 12:29-13:24 session) and the notification tone crash of report
# findingssms918b20261104 were in no report. Tags only, 2 MiB at most; it ends
# itself after two hours (no process walk at the return), and the next
# session ends an earlier one by its pid. ONEOS_LOGCAT=0 skips it.
# 0.4.74: also the audio HAL's, AudioFlinger's, the policy manager's and the
# Bluetooth A2DP stack's warnings and errors. Media "bad", Bluetooth connected
# without sound and a game's endless static (A56 da7379d6, M55s 0e73a8d6) all
# fell in the gap between the capture's head and its end (A56: 13:48-15:35);
# this log had the whole A56 session but none of those tags.
# 0.5.51 (owner: "Disable all logs when we are talking live"): off with Full session logs off as well.
if [ "${ONEOS_LOGCAT:-1}" = 1 ] && [ "${ONEOS_FULL_LOGS:-1}" = 1 ]; then
    # Every earlier one, by its command line (0.5.20): the saved pid missed some, and the two-hour
    # timeout does not count while the phone sleeps, so readers from earlier sessions piled up (A36
    # ColorOS 11-17: five at once, logd at 100 % CPU and the guest sluggish).
    for swp in $(pgrep -f "^logcat .*$STAGE/sound_watch.log" 2>/dev/null) $(pgrep -f "timeout 7200 logca[t] .*$STAGE/sound_watch.log" 2>/dev/null); do
        kill "$swp" 2>/dev/null
    done
    [ -f "$STAGE/sound_watch.log" ] && mv -f "$STAGE/sound_watch.log" "$STAGE/sound_watch.prev"
    $BB setsid $BB timeout 7200 logcat -b main,system,crash -v threadtime -f "$STAGE/sound_watch.log" -r 2048 -n 1 -s \
        AndroidRuntime:E DEBUG:F Telecom:I Telecom_INCOMING_RINGING:V Ringtone:V RingtoneManager:V \
        VibratorManagerService:V VibratorManagerServiceExtImpl:V VibrationThread:V VibrationScaler:V \
        SecVibrator-HAL-AIDL-CORE:V AHAL_StreamOut_QTI:D EffectOffloadImpl:V AHAL_EffectFactoryQti:V \
        AHAL_DlbSpatializerEffectImpl:V DlbDap2Process:V \
        AudioFlinger:W APM_AudioPolicyManager:W AHAL:W AHAL_ModulePrimary:W AHAL_StreamPrimary_exynos:W \
        audio_hw_primary:W audio_hw_proxy2:E bluetooth-a2dp:W A2dpStateMachine:I A2dpService:I \
        BTAudioProviderStub_2_1:I BTAudioProviderA2dpSoftware:W </dev/null >/dev/null 2>&1 &
    echo $! > "$STAGE/sound_watch.pid"
    echo "Sound watch: $STAGE/sound_watch.log"
fi
# Play Store and Google sign-in watch: no longer live. Test builds 3 to 6 ran
# a logcat -e watch here (store_watch.log); its regex runs on every line of the
# main, system and crash buffers, and it took 65% of a core all session and two
# hours after it (measured in One UI after a Pixel session, 11-06; owner: "the
# device gets super hot" on Pixel, which logs the most). The return now takes
# the same lines from the session's capture once, at the lowest priority
# (return_to_oneui.sh). A watch an earlier session left running ends here,
# and so does that extraction while it still waits (0.4.74: its grep took a
# core for the whole next session, S26 2f97ffa9, S22 Ultra acd15d4c).
stp=$(cat "$STAGE/store_watch.pid" 2>/dev/null)
case "$stp" in
    ""|*[!0-9]*) ;;
    *) tr '\0' ' ' < "/proc/$stp/cmdline" 2>/dev/null | grep -q "store_watch.log" && kill "$stp" 2>/dev/null ;;
esac
rm -f "$STAGE/store_watch.pid"
# Charging (charge_watch.log, collected with the other stage logs): one line a
# minute with the charger's own view, whichever system runs. Samsung's direct
# charger (super fast charging, PPS) is chosen by the kernel and the charger IC,
# not by the framework; direct_charging_status=1 and the current show it is on
# (the owner asked whether Pixel charges at 45 W). Read-only sysfs reads; two
# hours at most like the other watches, and the next session ends an earlier one.
CHB=/sys/class/power_supply/battery
if [ -r "$CHB/current_now" ]; then
    chp=$(cat "$STAGE/charge_watch.pid" 2>/dev/null)
    case "$chp" in
        ""|*[!0-9]*) ;;
        *) tr '\0' ' ' < "/proc/$chp/cmdline" 2>/dev/null | grep -q "charge_watch" && kill "$chp" 2>/dev/null ;;
    esac
    if [ -f "$STAGE/charge_watch.log" ] && [ "$(stat -c %s "$STAGE/charge_watch.log" 2>/dev/null || echo 0)" -gt 262144 ]; then
        tail -n 200 "$STAGE/charge_watch.log" > "$STAGE/charge_watch.log.tmp" 2>/dev/null && mv -f "$STAGE/charge_watch.log.tmp" "$STAGE/charge_watch.log" 2>/dev/null || true
    fi
    CHB="$CHB" FULL="${ONEOS_FULL_LOGS:-0}" $BB setsid $BB timeout 7200 $BB sh -c '
        echo "=== $(date "+%F %T") session (charge_watch): status charging_type direct current(mA) voltage(mV) temp"
        while :; do
            st=$(cat "$CHB/status" 2>/dev/null); ty=$(cat "$CHB/charging_type" 2>/dev/null)
            dc=$(cat "$CHB/direct_charging_status" 2>/dev/null); cu=$(cat "$CHB/current_now" 2>/dev/null)
            vo=$(cat "$CHB/voltage_now" 2>/dev/null); te=$(cat "$CHB/temp" 2>/dev/null)
            echo "$(date +%T) $st ${ty:-?} direct=${dc:-?} $(( ${cu:-0} / 1000 )) $(( ${vo:-0} / 1000 )) ${te:-?}"
            if [ "${FULL:-0}" != 1 ] && [ "$st" = Discharging ]; then
                sleep 180
            else
                sleep 60
            fi
        done' charge_watch </dev/null >> "$STAGE/charge_watch.log" 2>&1 &
    echo $! > "$STAGE/charge_watch.pid"
    echo "Charge watch: $STAGE/charge_watch.log"
fi

# --- GAP SPLASH ---
# A still OneOS screen for the black gap at the start of the switch. Run 32
# (all.log): One UI's surfaceflinger was killed in [4b/6] at 13:09:24.55 (the
# composer destroyed its client and blanked the panel: NullCommit) and the
# guest's ColorOS boot animation drew its first frame at 13:09:56.18, so 31.6 s
# of black, 23 s of it guest_prepare.sh. Samsung's bootanimation only plays
# QMG files, and nothing of the guest can draw before its own SurfaceFlinger
# runs. So a splash activity (the OneOS app's GapSplashActivity, before that
# the switcher's SplashActivity; $SPLASH_COMPONENT, see the preflight) puts the
# OneOS wordmark on screen while One UI still runs, and [4b/6] freezes One
# UI's surfaceflinger (SIGSTOP) on that frame instead of killing it: its
# composer client stays, so nothing presents or blanks the panel.
# guest_start.sh kills it right before it restarts the composer (run 32: ~4 s
# before ColorOS's animation, which is unchanged). Started here in the
# background so the switch does not wait for it; [4b/6] waits 3 s at most and
# kills surfaceflinger as before when the splash is not up (no 'Status: ok'
# from am start, e.g. the component is not installed).
# ONEOS_GAP_SPLASH=0: the black gap of run 32.
. "$STAGE/boot_status.sh"
GAP_SPLASH_LOG="$STAGE/gap_splash.log"
rm -f "$GAP_SPLASH_LOG" "$STAGE/data/oneos_host_sf_frozen"
if [ "${ONEOS_GAP_SPLASH:-1}" = 1 ]; then
    # settled = 0.6 s after the first frame, once the system bars slid out.
    # The times (inner shell's date) date the splash against the switch: run
    # 33's log had none, and its splash came 6 s after the switch started.
    /system/bin/sh -c "echo start \$(date +%T.%N); am start -W --activity-no-animation -n $SPLASH_COMPONENT; sleep 0.6; echo settled \$(date +%T.%N)" </dev/null >"$GAP_SPLASH_LOG" 2>&1 &
fi

# Put SELinux in permissive mode for the duration of the takeover. The guest
# userspace is a foreign, unlabelled-for-this-policy userspace: its
# system_server runs as u:r:system_server:s0 against Samsung's policy, and MAC
# denials there surface as confusing EACCES/ENOENT deep inside system_server
# (e.g. settings.db "doesn't exist", users/0.xml EACCES). guest_prepare.sh
# relabels the staged /data properly, but permissive is the safety net that
# keeps the rest of the guest boot from tripping over labels we cannot predict.
# return_to_oneui.sh restores enforcing.
setenforce 0 2>/dev/null || true
echo "preflight: logs and watches done $(date +%T)"
echo "SELinux mode: $(getenforce 2>/dev/null || echo unknown)"
oneos_boot_begin enter

# --- IMS / SMS REGISTRATION GATE -----------------------------------------
# The guest has no ImsService of its own, so the modem's IMS registration is
# owned by One UI's imsd and survives the takeover. That registration is what
# makes SMS behave: with it, T-Mobile delivers inbound SMS promptly (Samsung's
# RIL hands SMSoIP messages to the framework as normal SMS) and the modem
# accepts mobile-originated SMS. Without it, voice sits OUT_OF_SERVICE, sends
# fail with RESULT_ERROR_NO_SERVICE and inbound codes fall back to the SMSC
# retry schedule, arriving 20-40 minutes late - and every radio nudge then
# appears to "magically" deliver them.
# So: make sure imsd is up, and give the modem a moment to (re)register before
# the pivot. Never stop imsd afterwards; killing it was what degraded SMS.
if ! pidof imsd >/dev/null 2>&1; then
    setprop ctl.start imsd 2>/dev/null || true
fi
ims_i=0
ims_st=1
# 0.5.15: no wait without a SIM that could register (none READY/LOADED in gsm.sim.state, or airplane mode),
# and 30 s at most otherwise (was 90 s). The gate runs behind the handoff splash, which takes every touch: on a
# phone with no SIM in service it only ever timed out, and owners took the 90 s for a hang and forced a restart
# (0.5.14: S23 OxygenOS dfff02e3, voice out of service throughout; A17 5G LineageOS a3fa601d).
ims_max=15
case "$(getprop gsm.sim.state)" in *READY*|*LOADED*) ;; *) ims_max=0; echo "IMS gate: skipped (no SIM ready: $(getprop gsm.sim.state))" ;; esac
[ "$(settings get global airplane_mode_on 2>/dev/null)" = 1 ] && { ims_max=0; echo "IMS gate: skipped (airplane mode)"; }
while [ "$ims_i" -lt "$ims_max" ]; do
    if dumpsys telephony.registry 2>/dev/null | grep -q 'mVoiceRegState=0'; then
        ims_st=0
        break
    fi
    ims_i=$((ims_i + 1))
    sleep 2
done
echo "IMS gate: voiceRegState=$ims_st after $((ims_i * 2))s, imsd=${ims_pid:-$(pidof imsd)}"
echo "preflight: ims gate done $(date +%T)"

# --- ADB WATCHDOG ---------------------------------------------------------
# adb is the only way into the phone while the guest is up (until wifi is
# configured), and the host adbd occasionally dies or loses the adb function
# when the container's system_server touches the USB configuration. init does
# not reliably restart it, which is the "adb randomly stopped working" symptom.
# Keep it supervised from the host namespace for the whole session; the watchdog
# is stopped again by return_to_oneui.sh.
# OneOS: only when One UI has USB debugging on (read while its framework still
# runs). A phone without it gets no adb watchdog, and guest_prepare.sh then
# neither copies the host's adb_keys into the guest nor turns the guest's
# adb_enabled on ($STAGE/host_adb_on).
case "$(settings get global adb_enabled 2>/dev/null)" in
    1) HOST_ADB=1 ;;
    *) case "$(getprop persist.sys.usb.config)" in *adb*) HOST_ADB=1 ;; *) HOST_ADB=0 ;; esac ;;
esac
echo "$HOST_ADB" > "$STAGE/host_adb_on"
echo "Host USB debugging: $([ "$HOST_ADB" = 1 ] && echo on || echo off)"
if [ "$HOST_ADB" = 1 ] && ! ps -ef 2>/dev/null | grep -v grep | grep -q "adb_watchdog.sh"; then
    cat > /data/local/tmp/adb_watchdog.sh <<'ADBW'
#!/system/bin/sh
# Watchdog for the host adbd, which is the only way into the phone while the guest
# is up. Two failure modes are handled:
#   1. adbd simply died -> ask init to start it again.
#   2. adbd is alive but the USB gadget lost the adb function. The guest's own
#      UsbService rewrites sys.usb.config during boot, and a plain setprop is a
#      no-op in that state, so the gadget has to be re-applied by toggling it.
LOG=/data/local/tmp/adb_watchdog.log
last_toggle=0
while true; do
    sleep 10
    st=$(getprop init.svc.adbd)
    usb=$(getprop sys.usb.state)
    cfg=$(getprop sys.usb.config)
    if [ "$st" != "running" ]; then
        setprop ctl.start adbd 2>/dev/null
        echo "$(date) restarted adbd (was: $st, usb.state=$usb, usb.config=$cfg)" >> "$LOG"
    fi
    case "$cfg" in
        *adb*) ;;
        *)
            setprop sys.usb.config "$cfg,adb" 2>/dev/null
            echo "$(date) added adb to usb.config (was: $cfg)" >> "$LOG"
            ;;
    esac
    case "$usb" in
        *adb*) ;;
        "")
            ;;
        *)
            now=$(date +%s 2>/dev/null || echo 0)
            if [ $((now - last_toggle)) -gt 300 ]; then
                last_toggle=$now
                echo "$(date) gadget lost adb, toggling (state: $usb, config: $cfg)" >> "$LOG"
                setprop sys.usb.config none 2>/dev/null
                sleep 1
                setprop sys.usb.config rndis,adb 2>/dev/null
                sleep 2
                setprop ctl.start adbd 2>/dev/null
            fi
            ;;
    esac
done
ADBW
    chmod 755 /data/local/tmp/adb_watchdog.sh
    if command -v setsid >/dev/null 2>&1; then
        setsid /system/bin/sh /data/local/tmp/adb_watchdog.sh </dev/null >/dev/null 2>&1 &
    else
        nohup /system/bin/sh /data/local/tmp/adb_watchdog.sh </dev/null >/dev/null 2>&1 &
    fi
    echo "adbd watchdog started (log: /data/local/tmp/adb_watchdog.log)"
fi

# --- IMS KEEPALIVE --------------------------------------------------------
# imsd is the daemon holding the modem's IMS registration (see the IMS gate
# above). init does not always bring it back if it dies, and a dead imsd means
# SMS quietly degrades to "arrives whenever the SMSC next retries", so keep it
# supervised for the whole guest session.
if ! ps -ef 2>/dev/null | grep -v grep | grep -q "ims_watchdog.sh"; then
    cat > /data/local/tmp/ims_watchdog.sh <<'IMSW'
#!/system/bin/sh
LOG=/data/local/tmp/ims_watchdog.log
while true; do
    sleep 60
    if ! pidof imsd >/dev/null 2>&1; then
        setprop ctl.start imsd 2>/dev/null
        echo "$(date) restarted imsd (was missing)" >> "$LOG"
    fi
done
IMSW
    chmod 755 /data/local/tmp/ims_watchdog.sh
    if command -v setsid >/dev/null 2>&1; then
        setsid /system/bin/sh /data/local/tmp/ims_watchdog.sh </dev/null >/dev/null 2>&1 &
    else
        nohup /system/bin/sh /data/local/tmp/ims_watchdog.sh </dev/null >/dev/null 2>&1 &
    fi
    echo "imsd keepalive started (log: /data/local/tmp/ims_watchdog.log)"
fi

# The display reads from the start of the preflight must be complete before
# guest_prepare.sh builds anything.
if [ -n "$DISPLAY_READS" ]; then
    wait "$DISPLAY_READS"
    echo "preflight: display reads joined $(date +%T)"
fi

# Set permissive privapp permissions to avoid Signature|privileged fatal exceptions
set_prop ro.control_privapp_permissions log

# --- ONEUI PROTECTION & RESCUEPARTY DISABLE ---
echo "=== [1/6] $(date +%T) Protecting OneUI Home Screen and Disabling RescueParty ==="
set_prop persist.sys.disable_rescue true
set_prop sys.rescue_boot_count 0
# Android 16+ counts boots for its boot-loop check in crashrecovery.* (0.4.47): the guest's
# system_server starts from 0 too. The property area is One UI's, so the return puts these back.
set_prop crashrecovery.rescue_boot_count 0
[ "$(getprop persist.sys.disable_rescue)" = true ] ||
    echo "!!! persist.sys.disable_rescue did not take (property space: $(pa_free "$PA_FILE") bytes left); guest_start.sh will not start the guest"
# OneOS: no snapshot of One UI Home's databases any more. OneLineage copied
# them to /data/local/tmp/lineage_backups here and back over the live ones on
# the way back: the only intended write into One UI's app data, never emptied.

# --- AUDIO LOW LATENCY TUNING ---
# Deep buffer must stay OFF. Tested live: with audio.deep_buffer.media=true the
# deep-buffer output opens but never consumes, and an AudioTrack write blocks
# forever (app_process hung in futex_wait). The 20 ms normal path is the one
# that actually works; a streamed tone on it is clean (0 underruns, 0 late
# writes). Offload stays off: no working vendor DSP session in the container.
echo "=== [2/6] $(date +%T) Configuring Low-Latency Audio ==="
set_prop audio.offload.disable 1
set_prop audio.deep_buffer.media false
set_prop audio.offload.video false
set_prop vendor.audio.offload.track.enable false

# --- NETWORK BPF FIREWALL & DNS BYPASS ---
echo "=== [3/6] $(date +%T) Configuring Network BPF Filters ==="
bpftool map update pinned /sys/fs/bpf/netd_shared/map_netd_configuration_map key hex 00 00 00 00 value hex 00 00 00 00 2>/dev/null || true
chmod 666 /dev/socket/dnsproxyd 2>/dev/null || true

# --- VERIFY STAGING ENVIRONMENT ---
echo "=== [4/6] $(date +%T) Verifying Staging Environment ==="
# system.raw and the staged files were checked in the preflight, before the
# first change to the phone.
mkdir -p "$STAGE/data"
# OneOS: the staged scripts are the ones scripts/deploy-phone.sh pushed. They are
# no longer replaced by the switcher app's bundled copies, which can be older
# (an older APK would bring back scripts without the storage protections).
chmod 755 "$STAGE"/*.sh "$STAGE/zygote_exec" 2>/dev/null || true
# A namespace id left by a session that never returned (phone rebooted) must
# not make a failed switch's return kill whatever owns that id now.
rm -f "$STAGE/guest_mntns" "$STAGE/guest_rootdev"
# The return-key readers are armed last (below). Clear any set left by an
# earlier boot now, before any early return (a dry run, a guest_prepare
# failure): return_to_oneui.sh kills the PIDs listed there, which after a
# reboot are recycled and belong to other processes (run: a stale pids file
# signalled vold/apexd or the return script itself).
# A reader a return did not stop (its shell acts on SIGTERM only after getevent
# ends) ends by itself on its next key event, once the session file below is
# not its own. Never walked or killed from here: 0.4.38's pgrep cleanup at this
# spot hung the switch behind the splash (and in the return, behind the frozen
# composer).
rm -rf "$STAGE/return_keys"

# OneOS: persist.sys.assert.panic=true enables OPPO's engineering trace mode
# (Debug.getCallers(10) stack walks on every SurfaceControl.setMatrix frame and
# WindowManager transition, driving logd CPU burn and stalling Launcher's UI
# thread on ColorOS 17). Off by default; ONEOS_GUEST_ASSERT_PANIC=1 enables it
# for debug sessions. guest_props.sh restore-persist restores One UI on return.
if [ "${ONEOS_GUEST_ASSERT_PANIC:-0}" = 1 ]; then
    setprop persist.sys.assert.panic true 2>/dev/null
elif [ "$(getprop persist.sys.assert.panic 2>/dev/null)" = true ]; then
    setprop persist.sys.assert.panic false 2>/dev/null
fi
# An app that crashes three times is moved to OPPO's zygote_ocomp, which nothing
# starts in the container: system_server then polled its socket for 62 s and no
# app could start (run 28, black home). oplus_boot_hangs.py blocks it as well.
setprop persist.sys.oplus.aotcrash_controller_enabled false 2>/dev/null
# The guest's own language, saved on the last return (guest_props.sh). The
# property is shared: One UI's value comes back with restore-persist. Only a
# language tag (en-US, zh-Hans-CN): the file may come from an older stage.
# Without one (a fresh stage): One UI's current language, its system_locales.
# persist.sys.locale is only One UI's boot default and can differ: run 41 got
# another language (the guest booted in it) while One UI showed en-GB,en-US. One UI's
# framework still runs here, so settings answers.
GL=$(head -n 1 "$STAGE/guest_locale" 2>/dev/null) GLW="saved guest locale"
case "$GL" in
    ''|-*|*[!A-Za-z0-9-]*) [ -n "$GL" ] && echo "Guest locale '$GL' in $STAGE/guest_locale is not a language tag; not used"; GL="" ;;
esac
if [ -z "$GL" ]; then
    GL=$(settings get system system_locales 2>/dev/null | head -n 1 | cut -d, -f1) GLW="One UI's language"
    case "$GL" in ''|null|-*|*[!A-Za-z0-9-]*) GL="" ;; esac
fi
if [ -n "$GL" ] && [ ${#GL} -le 35 ] && setprop persist.sys.locale "$GL" 2>/dev/null; then
    echo "Guest locale: $GL ($GLW)"
else
    echo "Guest locale: left at $(getprop persist.sys.locale) (no saved guest locale, One UI's language not readable)"
fi

# --- STOP THE HOST FRAMEWORK ---
# OneOS: before guest_prepare.sh, not after it. guest_prepare bind-mounts the
# guest's trees over the host's /data/app, /data/user, /data/user_de, ...; with
# One UI still running, its apps suddenly could not load their own APKs
# (1.2 million "ResourcesManager: failed to preload asset path" lines in a
# minute) and One UI's PackageManager saw its packages vanish.
# OneOS: silence the guest-session log storms (~30k lines/s in run 23: the
# host audioserver's "protected data in Parcel", the guest's CaptureStateTracker
# "Audio policy service died" retry spin, ResourcesManager). They pushed the
# SurfaceFlinger failures out of every tail-based check and can make logd drop
# lines. log.tag.* is not persistent; return_to_oneui.sh clears them.
# Run 32 (about 36k of 787k lines in the last 10 min, all from OPPO HALs and
# kernel nodes this phone does not have): PerformanceManager and ProjectManager
# log a full NullPointerException stack per call (1083 and 250 calls, on
# WindowManager and power key paths), SchedAssist "mSharedBinderUxFd=-1 is
# invalid" per binder call, GestureLog_OplusPenGestureManager per touch event,
# HoraeHelper "Cannot connect to HoraeService", OsenseResManagerService and
# OLC's postman "heap ... too small".
# Run 34 (678k lines in the 880 s after boot; the tags above logged 0): the
# guest system_server's UserAwareMgr logs every OPPO resource request and
# release (8684 lines, about 10/s; its urcc HAL is not declared here), and
# OplusUIFirst_TS "Failed to connect bpf bin" (396).
for t in CaptureStateTracker libbinder.Parcel Parcel ResourcesManager MediaCodecList AString BOOTPROF GED \
         PerformanceManager ProjectManager SchedAssist GestureLog_OplusPenGestureManager HoraeHelper OsenseResManagerService postman \
         UserAwareMgr OplusUIFirst_TS ANDR-PERF-CLIENT-SYS URCCFramework-lib-vendor UrccFramework-lib-vendor OplusBatteryServiceFeature \
         UAH-UahAdaptHelper OplusGcSupressionHelper OplusOptimizeRUSHelper QosScheduler AEC.AudioxService OplusUIFirst OplusUIFirst_TPD OplusUIFirst_FBA \
         NullBinder HoraeProxyUtil OplusGcSupressionExtImpl \
         DatabaseUtils System.err SemCarrierFeature OplusStorageManagerFeature OplusGtxController OplusTrafficStats; do
    setprop "log.tag.$t" SILENT 2>/dev/null
done
# 0.5.57: the guest inherits every log.tag.<tag> the phone's firmware set, and an AOSP framework at D or V for
# input logs much more than One UI does. S23 (SM-S911U) LineageOS 0555f583: on every finger-down the guest's
# InputReader wrote a 600-line dump before passing the touch on, 0.64 s each, all 23 touches ("Touchscreen has a
# delay"); InputTransport, SQLiteTime and others at D/V too, logd saturated. Every log.tag.* key at V or D goes to
# I for the session; guest_props.sh sets the few it needs afterwards, and the return puts One UI's values back
# (return_to_oneui.sh put_back, from the baseline above). ONEOS_KEEP_DEBUG_TAGS=1 leaves them.
if [ "${ONEOS_KEEP_DEBUG_TAGS:-0}" != 1 ]; then
    n=0
    for k in $(getprop | sed -nE 's/^\[(log\.tag\.[A-Za-z0-9_.-]+)\]: \[(V|D|VERBOSE|DEBUG)\]$/\1/p'); do
        setprop "$k" I 2>/dev/null && n=$((n + 1))
    done
    echo "Log levels: $n of One UI's log.tag keys at D/V set to I for the session"
    # 0.5.64 (S23 Infinity-X 8d9c330a, 0.5.61: the six keys were reset and the guest's InputReader still logged every
    # raw touch event at D, 674 lines in 90 s; the only key left was One UI's global persist.log.tag=V): liblog reads
    # log.tag before persist.log.tag, so a session log.tag=I overrides it. return_to_oneui.sh puts log.tag back.
    case "$(getprop persist.log.tag)" in
        V|D|v|d|VERBOSE|DEBUG)
            if [ -z "$(getprop log.tag)" ]; then
                setprop log.tag I 2>/dev/null && echo "Log levels: One UI's persist.log.tag=$(getprop persist.log.tag) overridden by log.tag=I for the session"
            fi ;;
    esac
    # 0.5.59 (S23 LineageOS bf53646b on 0.5.58: six keys reset, InputReader still dumped at D on every touch):
    # what is still at a debug level (persist.log.tag.*, the global log.tag, lower case) goes in the log.
    left=$(getprop | grep -iE '^\[(persist\.)?log\.tag[^]]*\]: \[(v|d|verbose|debug)\]$' | head -n 30 | tr '\n' ' ')
    [ -z "$left" ] || echo "Log levels still at debug after the reset: $left"
fi

# Wifi handover, recorded while One UI still runs. The guest's WifiService gets
# the supplicant (ISupplicant/default) from the shared servicemanager, which
# asks this init to start it; One UI's supplicant quits as soon as One UI's
# framework stops ("Client died. Terminating..."). The UI activator turns the
# guest's Wi-Fi on if One UI had it on. (Never print supplicant configs.)
case "$(settings get global wifi_on 2>/dev/null)" in 1|2) echo 1 ;; *) echo 0 ;; esac > "$STAGE/host_wifi_on"
# One UI's device name (About, Bluetooth, Quick Share), for the UI activator: a guest
# image kept its own default (F8U 12-03: "Galaxy S26 Ultra" from the 9.5 image).
# Only while One UI's framework runs; one line, nothing when unset.
HDN=$(timeout 3 settings get global device_name 2>/dev/null | head -n 1)
rm -f "$STAGE/host_device_name"
[ -n "$HDN" ] && [ "$HDN" != null ] && printf '%s\n' "$HDN" > "$STAGE/host_device_name"

# One UI's mobile data switch, for guest_prepare.sh (guest mobile data): it
# can only be read while One UI's framework runs.
HMD=$(settings get global mobile_data 2>/dev/null)
# With two SIM slots Android keeps the switch per subscription (mobile_data<sub id>, DataSettingsManager) and the
# plain key can be stale: A34 HyperOS c11d22dfefd314f4-2c384ccd logged "One UI: 0" with data on in One UI, so the
# guest left mobile data off on the data SIM. One UI's data subscription's own switch decides when it is 1.
HDDS=$(settings get global multi_sim_data_call 2>/dev/null)
case "$HDDS" in
    [0-9]*) [ "$(settings get global "mobile_data$HDDS" 2>/dev/null)" = 1 ] && HMD=1 ;;
esac
case "$HMD" in 0|1) echo "$HMD" ;; *) echo "" ;; esac > "$STAGE/host_mobile_data"
# One UI's preferred (attach) APN per SIM slot, for guest_prepare.sh (guest
# attach APN, a Pixel guest only: guards.txt without oplus-services_patched.jar).
# Runs 41 and 42: SIM 2 attached with the carrier's web1 in the guest and fell to 3G;
# One UI uses web2. Read only, from One UI's telephony provider (root's content
# queries): one "slot mcc mnc apn" line per SIM that has one, nothing when the
# provider gives no answer (the guest then keeps its own). ONEOS_GUEST_APN=0
# skips it.
rm -f "$STAGE/host_pref_apn"
if [ "${ONEOS_GUEST_APN:-1}" = 1 ] && ! grep -q ' oplus-services_patched.jar$' "$STAGE/guards.txt" 2>/dev/null; then
    # <row> <column>: the value of one column in a "Row: N a=1, b=2" line.
    row_val() { printf '%s\n' "$1" | tr ',' '\n' | sed -n "s/^ *\(Row: [0-9]* \)\{0,1\}$2=//p" | head -n 1; }
    timeout 10 content query --uri content://telephony/siminfo --projection _id:sim_id --where "sim_id>=0" 2>/dev/null |
        grep '^Row: ' | while IFS= read -r row; do
            sub=$(row_val "$row" _id); slot=$(row_val "$row" sim_id)
            case "$sub:$slot" in *[!0-9:]*|:*|*:) continue ;; esac
            prow=$(timeout 10 content query --uri "content://telephony/carriers/preferapn/subId/$sub" --projection apn:mcc:mnc 2>/dev/null | grep -m 1 '^Row: ')
            [ -n "$prow" ] || continue
            echo "$slot $(row_val "$prow" mcc) $(row_val "$prow" mnc) $(row_val "$prow" apn)"
        done | awk 'NF == 4 && $1 ~ /^[0-7]$/ && $2 ~ /^[0-9][0-9][0-9]$/ && $3 ~ /^[0-9][0-9][0-9]?$/ &&
                    $4 ~ /^[A-Za-z0-9._-]+$/ && !seen[$1]++' > "$STAGE/host_pref_apn"
    PA=$(tr '\n' ';' < "$STAGE/host_pref_apn" | sed 's/;$//; s/;/; /g')
    echo "One UI's preferred APNs (slot mcc mnc apn): ${PA:-none read}"
fi
SUPP_SVC=$(getprop | sed -n 's/^\[init\.svc\.\([^]]*supplicant[^]]*\)\]: .*/\1/p' | grep -v mainline | head -1)
echo "$SUPP_SVC" > "$STAGE/host_supplicant_svc"
echo "Host wifi_on: $(cat "$STAGE/host_wifi_on"), supplicant service: ${SUPP_SVC:-none} ($(getprop "init.svc.$SUPP_SVC"))"

# CPU caps and heat around the stop (run 44): One UI's thermal control (SIOP,
# in its system_server) had capped both CPU clusters at 2.112 GHz a second
# before the stop, and nothing lifted that cap for the whole session. Each
# cpufreq policy's scaling_max_freq/cpuinfo_max_freq, and the skin
# temperature from the thermal service (One UI's before the stop, none after)
# and from the vendor thermal daemon's log (Samsung: "thermal_core: pivot(AP)
# : 539, skin : 436", tenths of a degree). Read only.
cpu_caps() {
    caps=""
    for p in /sys/devices/system/cpu/cpufreq/policy*; do
        [ -r "$p/scaling_max_freq" ] || continue
        caps="$caps ${p##*/} $(cat "$p/scaling_max_freq" 2>/dev/null)/$(cat "$p/cpuinfo_max_freq" 2>/dev/null)"
    done
    echo "${caps# }"
}
skin_temp() {
    ts=$(timeout 5 dumpsys thermalservice 2>/dev/null | sed -n '/^Current temperatures from HAL/,/^[^[:space:]]/p' |
        sed -n 's/.*mValue=\([-0-9.]*\), mType=[0-9]*, mName=SKIN,.*/\1/p' | head -n 1)
    tc=$(timeout 5 logcat -d -t 4000 -s thermal_core 2>/dev/null | sed -n 's/.* skin : \([0-9][0-9]*\).*/\1/p' | tail -n 1)
    if [ -n "$ts" ]; then ts="$ts C"; else ts="none"; fi
    if [ -n "$tc" ]; then tc="$((tc / 10)).$((tc % 10)) C"; else tc="none logged"; fi
    echo "thermal service $ts, thermal_core $tc"
}
STAGE="$STAGE" BB="$BB" /system/bin/sh "$STAGE/fold8_coloros.sh" performance-snapshot || refuse "Performance limit snapshot failed"
# Samsung's own CPU ceiling (cpufreq_limit/cpufreq_max_limit, SSRM's vote)
# outlives One UI's framework: a 2.2 of 3.5 GHz vote from before the switch
# held the whole HyperOS session on the S25 Ultra, and One UI after the return
# until power saving was turned on and off (0.4.34 report bdbb0509); the heat
# cap's full clock on scaling_max_freq does not lift it. The heat cap releases
# it (-1) when power saving was off here, and the return releases it again for
# One UI's new SSRM to vote afresh. Read now: settings needs the framework.
HOST_LOW_POWER=$(timeout 3 settings get global low_power 2>/dev/null)
echo "Before the stop: power saving ${HOST_LOW_POWER:-unknown}, cpufreq_max_limit $(cat /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit 2>/dev/null || echo none)"
rm -f "$STAGE/host_tsp_state" "$STAGE/data/oneos_tsp_desired" "$STAGE/data/oneos_tsp_host_state"
HOST_TOUCH_GLOVE=""
HOST_REFRESH_MODE=""
if [ "${ONEOS_GUEST_TSP_OPT:-1}" = 1 ]; then
    HOST_TOUCH_GLOVE=$(timeout 3 settings get system auto_adjust_touch 2>/dev/null | $BB tr -d '\r\n ')
    case "$HOST_TOUCH_GLOVE" in 1) HOST_TOUCH_GLOVE=1 ;; *) HOST_TOUCH_GLOVE=0 ;; esac
    HOST_REFRESH_MODE=$(timeout 3 settings get secure refresh_rate_mode 2>/dev/null | $BB tr -d '\r\n ')
    case "$HOST_REFRESH_MODE" in 0) HOST_REFRESH_MODE=0 ;; 1|2) HOST_REFRESH_MODE=1 ;; *) HOST_REFRESH_MODE="" ;; esac
    printf 'glove=%s\nrefresh=%s\n' "$HOST_TOUCH_GLOVE" "$HOST_REFRESH_MODE" > "$STAGE/host_tsp_state"
fi
echo "=== [4b/6] $(date +%T) Stopping the One UI framework ==="
echo "Before the stop: CPU max/hw kHz: $(cpu_caps); skin: $(skin_temp)"
pkill -f "while true; do [ \"\$(getprop init.svc.zygote)\"" 2>/dev/null || true
pkill -f "while true; do for p in \\\$(pidof audioserver cameraserver)" 2>/dev/null || true
# Gap splash (see the top): once SplashActivity is on screen, freeze One UI's
# surfaceflinger on it before anything below removes a window (the deaths of
# system_server and the app would make it compose a frame without them). The
# pid goes to the guest's /data for guest_start.sh, and the loop below leaves
# surfaceflinger alone while that file exists.
SF_FROZEN=""
if [ "${ONEOS_GAP_SPLASH:-1}" = 1 ]; then
    n=0
    while [ $n -lt 15 ] && ! grep -q '^settled' "$GAP_SPLASH_LOG" 2>/dev/null; do n=$((n + 1)); sleep 0.2; done
    if [ "${ONEOS_VERBOSE_BOOT:-0}" = 1 ]; then
        if oneos_boot_wait_ready 5; then
            echo "Verbose boot: live renderer posted its first frame at $(date +%T)"
        else
            echo "Verbose boot: live renderer not ready after 5 s; retaining static fallback"
        fi
    fi
    SFP=$(pidof surfaceflinger)
    if grep -q '^Status: ok' "$GAP_SPLASH_LOG" 2>/dev/null && grep -q '^settled' "$GAP_SPLASH_LOG" &&
       [ -n "$SFP" ] && [ "$SFP" = "${SFP%% *}" ] && echo "$SFP" > "$STAGE/data/oneos_host_sf_frozen"; then
        if [ "${ONEOS_VERBOSE_BOOT:-0}" = 1 ] && oneos_boot_ready; then
            # Keep the compositor live for the root status layer, with the same
            # guest_start/safety-net cleanup as the ordinary frozen frame.
            SF_FROZEN=$SFP
            echo "Verbose boot: surfaceflinger $SFP kept live for status updates"
        elif kill -STOP "$SFP" 2>/dev/null; then SF_FROZEN=$SFP; else rm -f "$STAGE/data/oneos_host_sf_frozen"; fi
    fi
    if [ "${ONEOS_VERBOSE_BOOT:-0}" = 1 ] && oneos_boot_ready; then
        echo "Gap splash: live process status on surfaceflinger ${SF_FROZEN:-unavailable}"
    else
        echo "Gap splash: $(grep -E '^(Status|LaunchState|TotalTime|Error)' "$GAP_SPLASH_LOG" 2>/dev/null | tr '\n' ' ')waited $((n / 5)).$((n % 5 * 2))s; One UI's surfaceflinger ${SF_FROZEN:-not frozen, black gap}${SF_FROZEN:+ frozen on it at $(date +%T)}"
    fi
fi
setprop ctl.stop zygote
# zygote64_32 phones (Galaxy S23): One UI's 32-bit zygote is a service of its
# own, and stopping zygote leaves it running. The guest's system_server then
# asked it to preload (SecondaryZygotePreload, as the phone lists 32-bit ABIs):
# One UI's idmap2 rewrote the framework overlay idmaps in /data/resource-cache,
# the stage's through the bridge, under the guest's mapped copies, and the
# guest's system_server died in IdmapResMap::Lookup 0.4 s later, every session
# (699602d7). Stopped with zygote, kept stopped below, started on the return.
[ -n "$(getprop init.svc.zygote_secondary)" ] && setprop ctl.stop zygote_secondary
# Android 17's zygote_next (native-only processes, app zygotes) stays One UI's
# for now: the image's own, started by guest_start.sh in 0.4.25-hyperos, forked
# children that exited at once ("Failed to poll client socket: EBADF"), an app
# zygote never came up, system_server's process starts waited on it and it
# died after two minutes (HyperOS run 12, docs/hyperos.md).
[ -n "$SF_FROZEN" ] || setprop ctl.stop surfaceflinger
# audioserver/cameraserver are deliberately left running. The guest shares this
# binder namespace, and its AudioService.<init> -> AudioDeviceBroker.init ->
# AudioSystem::addAudioPortCallback waits on media.audiopolicy with no timeout:
# with no audio policy service registered, system_server's main thread hangs
# (~2 min watchdog stall, boot stuck on the animation). Freezing them with
# kill -STOP is the worst of both worlds - the binder registration survives
# while the process can never answer.
# The watchdog device One UI's system_server keeps open: Samsung's software
# watchdog, fed by its WatchdogSoftdog. Its node differs per phone (/dev/watchdog,
# /dev/softdog -> watchdog1 on the MediaTek A16 4G and A17, /dev/watchdog1 on the
# S24 Exynos, where /dev/watchdog is the kernel's and busy: 0.4.54 3bb18528
# panicked "Software Watchdog Timer expired 100s" with persist.vendor.softdog=off
# set). Recorded from its open files before it stops; closed with "V" below and
# kicked by the feeder (guest_prepare.sh) for the session.
rm -f "$STAGE/host_softdog_nodes"
for p in $(pidof system_server); do
    for fd in /proc/$p/fd/*; do
        t=$(readlink "$fd" 2>/dev/null)
        case "$t" in /dev/watchdog*|/dev/softdog*) echo "$t" ;; esac
    done
done 2>/dev/null | sort -u > "$STAGE/host_softdog_nodes"
# Not every phone's system_server holds it open at this moment: the Galaxy A17 5G
# (Exynos 1330, 0.4.64 78f6e716) recorded nothing and panicked "Software Watchdog
# Timer expired 100s" about 100 s into the session, with persist.vendor.softdog=off
# set; its nodes were /dev/watchdog 0:0 (busy, init's watchdogd), /dev/watchdog0
# 0:0 and /dev/watchdog1 0:1000. Samsung's ueventd gives its software watchdog to
# the system group for system_server; the kernel's hardware watchdog stays root's.
# So a watchdog node of group system (1000) is taken as the softdog too (0.4.66).
# Only a node beside /dev/watchdog and /dev/softdog: those two get their own "V"
# below and the feeder's every 2 s. The S23 and S25 series (Snapdragon) have
# /dev/watchdog 0:1000 itself; listing it made the 0.4.66/0.4.67 feeder exit
# after its first kick (its node loop left the counter n=/dev/watchdog), and
# ColorOS panicked "Software Watchdog Timer expired 100s" minutes later (0.4.67
# S9360 e92bad4f, S931B 96af0d7b, S938B a0b8383f). There nothing is recorded
# here again, as in 0.4.65.
for n in /dev/watchdog* /dev/softdog*; do
    case "$n" in /dev/watchdog|/dev/softdog) continue ;; esac
    [ -c "$n" ] || continue
    [ "$(stat -c %g "$n" 2>/dev/null)" = 1000 ] && echo "$n"
done 2>/dev/null >> "$STAGE/host_softdog_nodes"
sort -u -o "$STAGE/host_softdog_nodes" "$STAGE/host_softdog_nodes" 2>/dev/null
[ -s "$STAGE/host_softdog_nodes" ] || rm -f "$STAGE/host_softdog_nodes"
[ -n "$SF_FROZEN" ] || kill -9 $(pidof surfaceflinger) 2>/dev/null || true
kill -9 $(pidof bootanimation) 2>/dev/null || true
kill -9 $(pidof app_process64) 2>/dev/null || true
kill -9 $(pidof zygote_exec) 2>/dev/null || true
kill -9 $(pidof zygote64) 2>/dev/null || true
kill -9 $(pidof zygote_secondary) 2>/dev/null || true
kill -9 $(pidof system_server) 2>/dev/null || true
rm -f "$STAGE/hyper_reset" "$STAGE/perfsdk_stopped"
if [ "${ONEOS_GUEST_RESET_SAMSUNG_HYPER:-1}" = 1 ]; then
    if [ "$(getprop init.svc.vendor.samsung.hardware.hyper-default)" = running ]; then
        setprop ctl.restart vendor.samsung.hardware.hyper-default 2>/dev/null || true
        : > "$STAGE/hyper_reset"
        echo "HyPer: restarted vendor.samsung.hardware.hyper-default (cleared stale One UI locks)"
    fi
    if [ "$(getprop init.svc.vendor.samsung.power-default)" = running ]; then
        setprop ctl.restart vendor.samsung.power-default 2>/dev/null || true
        : > "$STAGE/hyper_reset"
        echo "Power HAL: restarted vendor.samsung.power-default"
    fi
    if [ "$(getprop init.svc.perfsdkserver)" = running ]; then
        setprop ctl.stop perfsdkserver 2>/dev/null || true
        : > "$STAGE/perfsdk_stopped"
        echo "PerfSDK: stopped perfsdkserver while One UI is down"
    fi
fi
# Suppress the host zygote, so Samsung init does not resurrect it. OneOS: and
# the host surfaceflinger: guest_start.sh restarts the vendor composer, whose
# rc has "onrestart restart surfaceflinger", and the revived Samsung
# surfaceflinger then answered the guest's private SurfaceFlinger calls
# (ColorOS's OPlusRefreshRateConfigs got a SecurityException and took
# system_server down). init.svc.* only covers init's services, never the
# guest's own surfaceflinger. return_to_oneui.sh kills this loop by matching
# "ctl.stop zygote".
# A guest_audio.flag from an earlier session must not make the loop below stop
# Samsung's audioserver in a session that keeps it (ONEOS_GUEST_AUDIO=0).
# One UI's dumpstate and bugreport services too (0.4.71): a guest's ctl.start reaches One UI's init,
# whose dumpstate dumps every service, One UI's vold among them. vold's DUMP permission check waited
# 47 s for the guest's permission service, and init rebooted the phone right after ("reboot,vold-failed",
# 0.4.69 A15 c2da41ee: dumpstate pid 10916, "Check passed after 47063ms", shutdown 0.3 s later).
rm -f "$STAGE/data/guest_audio.flag" "$STAGE/guest_boot_done"
# 0.5.18 (owner, A36: Nothing OS sluggish): 9 getprop processes every 0.2 s were about 9 % of a core all session.
# Zygote and surfaceflinger still every 0.2 s; bootanim, audioserver and the dump services every second.
# zygote64_32 phones (11-19 report 9edcee1b, S23 Ultra on Nothing OS, 0.5.24): One UI's 32-bit zygote
# came back during the switch and, with ro.product.cpu.abilist32 blank for the session
# (guest_props.sh), aborted at once ("app_process: Unable to determine ABI list from property
# ro.product.cpu.abilist32"), 9 times in 40 s. It is an updatable service: init ran
# flags_health_check UPDATABLE_CRASHING and the return ended in "reboot,rollback_staged_install
# (zygote_secondary)". Checked once a second while "running" only, it was missed between crashes
# (init's state is "restarting" there). Now every 0.2 s, "restarting" too, on phones that have it.
ZS2=0; [ -n "$(getprop init.svc.zygote_secondary)" ] && ZS2=1
PSDK=0; [ "${ONEOS_GUEST_RESET_SAMSUNG_HYPER:-1}" = 1 ] && [ -n "$(getprop init.svc.perfsdkserver)" ] && PSDK=1
# Adaptive throttle (0.5.61 + screen-off deep sleep reduction): every 0.2 s while booting and for 30 s after
# guest_boot_done (or on any stopped hit), then 1 s screen-on / 3 s screen-off to avoid unnecessary getprop forks.
nohup $BB sh -c "ticks=0; n=0; while true; do hit=0; case \"\$(getprop init.svc.zygote)\" in running|restarting) setprop ctl.stop zygote; hit=1 ;; esac; if [ $ZS2 = 1 ]; then case \"\$(getprop init.svc.zygote_secondary)\" in running|restarting) setprop ctl.stop zygote_secondary; hit=1 ;; esac; fi; [ ! -f $STAGE/data/oneos_host_sf_frozen ] && [ \"\$(getprop init.svc.surfaceflinger)\" = \"running\" ] && { setprop ctl.stop surfaceflinger; hit=1; }; [ \$hit = 1 ] && ticks=0; n=\$((n + 1)); if [ \$ticks -ge 150 ] || [ \$n -ge 5 ]; then n=0; [ \"\$(getprop init.svc.bootanim)\" = \"running\" ] && setprop ctl.stop bootanim; [ -f $STAGE/data/guest_audio.flag ] && [ \"\$(getprop init.svc.audioserver)\" = \"running\" ] && setprop ctl.stop audioserver; for s in dumpstate dumpstatez bugreport bugreportd; do [ \"\$(getprop init.svc.\$s)\" = \"running\" ] && setprop ctl.stop \$s; done; if [ $PSDK = 1 ]; then case \"\$(getprop init.svc.perfsdkserver)\" in running|restarting) setprop ctl.stop perfsdkserver; : > $STAGE/perfsdk_stopped ;; esac; fi; fi; if [ ! -f $STAGE/guest_boot_done ]; then ticks=0; sleep 0.2; elif [ \$ticks -lt 150 ]; then ticks=\$((ticks + 1)); sleep 0.2; else on=0; for b in /sys/class/backlight/*/brightness; do [ -r \"\$b\" ] || continue; bv=0; read -r bv < \"\$b\" 2>/dev/null; case \"\$bv\" in ''|0|*[!0-9]*) ;; *) on=1; break ;; esac; done; if [ \$on = 1 ]; then sleep 1; else sleep 3; fi; fi; done" </dev/null >/dev/null 2>&1 &
sleep 1
if [ "${ONEOS_GUEST_RESET_SAMSUNG_HYPER:-1}" = 1 ]; then
    [ -w /sys/devices/system/cpu/cpufreq_limit/cpufreq_min_limit ] && echo -1 > /sys/devices/system/cpu/cpufreq_limit/cpufreq_min_limit 2>/dev/null || true
    if [ "${HOST_LOW_POWER:-0}" != 1 ]; then
        for cl in /sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit /sys/devices/system/cpu/cpufreq_limit/over_limit; do
            [ -w "$cl" ] || continue
            cl_v=$(cat "$cl" 2>/dev/null)
            case "$cl_v" in ''|-1) ;; *) echo -1 > "$cl" 2>/dev/null && echo "HyPer: cleared ${cl##*/} ($cl_v -> -1)" ;; esac
        done
    fi
fi
# The session's own copy of One UI's property store, now that One UI's
# framework is down (guest_props.sh store-on): the guest's persist settings
# never reach One UI's /data/property, and the return reuses their slots.
/system/bin/sh "$STAGE/guest_props.sh" store-on
# One UI's system_server kept Samsung's softdog (/dev/watchdog, 100 s) and is
# gone: its magic close now, before guest_prepare.sh's feeder takes over (see
# there; the Exynos phones panicked when nothing fed it).
SOFTDOG_V=0
if e=$(printf V 2>&1 > /dev/watchdog); then echo "Softdog: /dev/watchdog closed with V (One UI's system_server stopped)"; SOFTDOG_V=1
else echo "Softdog: /dev/watchdog not written ($e)"; fi
# The Galaxy A16 4G (MediaTek, 0.4.55 64e7f7da) panicked about 100 s into every
# session (softdog_fire, KP): there Samsung's softdog is /dev/softdog, a link to
# /dev/watchdog1, and /dev/watchdog is another device, which took the "V" above,
# so the off switch below was skipped. A /dev/softdog gets the magic close too,
# and the off switch.
SOFTDOG_DEV=0
# The node(s) One UI's system_server held (recorded above): the magic close, and
# the off switch below too.
if [ -f "$STAGE/host_softdog_nodes" ]; then
    while read -r n; do
        case "$n" in /dev/watchdog|/dev/softdog) continue ;; esac
        [ -c "$n" ] || continue
        SOFTDOG_DEV=1
        if e=$(printf V 2>&1 > "$n"); then echo "Softdog: $n (One UI's system_server had it open, or of group system) closed with V"
        else echo "Softdog: $n (One UI's system_server had it open, or of group system) not written ($e)"; fi
    done < "$STAGE/host_softdog_nodes"
fi
if [ -c /dev/softdog ]; then
    SOFTDOG_DEV=1
    if e=$(printf V 2>&1 > /dev/softdog); then echo "Softdog: /dev/softdog ($(readlink /dev/softdog 2>/dev/null || echo node)) closed with V"
    else echo "Softdog: /dev/softdog not written ($e)"; fi
fi
# The Exynos phones (S26+ 756047eb, Z Flip7 aaeea148, both 0.4.20) still
# panicked, "Software Watchdog Timer expired 100s" about 100 s after One UI's
# system_server stopped: /dev/watchdog is busy there (init's watchdogd) and
# neither has /dev/softdog, which 0.4.20 fed. Samsung's init owns the softdog
# (init.sysfw.rc: softdog init / settimeout 100 / disable): it disables it when
# zygote stops, which fired on both (resetreason restarted) and still did not
# hold, most likely because One UI's system_server kicked it again before it
# died. Its own off switch, persist.vendor.softdog=off ("softdog disable";
# Samsung sets it on unlocked and GSI phones, and One UI's system_server then
# leaves the softdog alone), now that system_server is gone. Only where the "V"
# above could not reach it; the snapshot taken before the switch puts the
# property back on the return (restore-persist), and after a hard reset too
# (recover). With a /dev/softdog too (the A16 4G above).
if { [ "$SOFTDOG_V" = 0 ] || [ "$SOFTDOG_DEV" = 1 ]; } && grep -q '^on property:persist\.vendor\.softdog=off' /system/etc/init/init.sysfw.rc 2>/dev/null; then
    sd=$(getprop persist.vendor.softdog)
    if [ "$sd" = off ]; then echo "Softdog: persist.vendor.softdog already off"
    else
        setprop persist.vendor.softdog off
        echo "Softdog: persist.vendor.softdog off for the session (was ${sd:-unset}): Samsung's init disables its software watchdog"
    fi
fi
echo "After the stop: CPU max/hw kHz: $(cpu_caps); skin: $(skin_temp)"

# --- MOUNT PREPARATION ---
# OneOS safeguards: One UI's /apex mounts must look the same after the
# container setup, and its APEXes on /data must still read back cleanly.
# (Field 5 of mountinfo is the mount point; matching anywhere in the line
# also caught binds whose *source* was under /apex.)
awk '$5 ~ /^\/apex(\/|$)/ {print $5, $10}' /proc/1/mountinfo | sort > "$STAGE/host_apex.before"
/system/bin/sh "$STAGE/check_host_apex.sh" before-setup
# The device states, display layouts and touch-port associations the guest's
# framework finds on the host, copied for the logs (pull-run-logs.sh takes
# $S/diag_*). toybox grep has no \| in basic regexps, which left the summary
# line empty in run 30 (takeover_app.log:15): use -E.
mkdir -p "$STAGE/diag_host"
for f in /odm/etc/devicestate/device_state_configuration_private.xml /odm/etc/devicestate/device_state_configuration.xml /vendor/etc/devicestate/device_state_configuration.xml; do
    [ -f "$f" ] || continue
    echo "Device states for the guest from $f: $(tr -d ' \t\r\n' < "$f" | grep -o -E '<identifier>[0-9]+</identifier>|<name>[^<]*</name>|PROPERTY_[A-Z_]+' | sed 's/<[^>]*>//g' | tr '\n' ' ')"
    break
done
for f in /vendor/etc/devicestate/device_state_configuration.xml /vendor/etc/displayconfig/display_layout_configuration.xml /vendor/etc/input-port-associations.xml /vendor/odm/etc/input-port-associations.xml; do
    [ -f "$f" ] && cp "$f" "$STAGE/diag_host/$(echo "${f#/}" | tr / _)"
done
ls -l /vendor/etc/displayconfig /vendor/odm/etc/displayconfig /vendor/odm/etc/devicestate > "$STAGE/diag_host/displayconfig_ls.txt" 2>&1
# Samsung switches each panel's touch IC from One UI's framework through its
# sysinput HAL ("enabled@<display state>,<event>", "set_fold_state"; run 30
# all.log 10:13:06). In the guest only the activator's fold monitor does it, for
# the cover IC: record where the nodes are.
{ for d in /sys/class/sec/tsp*; do
      echo "== $d"; ls "$d" "$d/input" 2>&1
      echo "input/enabled: $(cat "$d/input/enabled" 2>&1)"
  done
  for b in /vendor/bin/hw/*sysinput*; do
      echo "== $b"; strings -a "$b" 2>/dev/null | grep -E '^/sys/|enabled|fold_state' | head -40
  done
} > "$STAGE/diag_host/touch_nodes.txt" 2>&1
# oneui8test13: One UI 8's camera binder numbering, for the logs. The other systems' camera patches carry One
# UI 9.0's and 9.5's (switcher/patches/host_camera*.txt, from firmware); One UI 8's was never read, so the
# camera stays off for One UI 9.5 on a One UI 8 phone. The Stub and Proxy classes of the four camera
# interfaces from One UI's own framework.jar (ART's dexdump, in the background; scripts/aidl-table.py reads
# the file). Only on Android 16 phones and once per phone build (kept in data/ across sessions). "# 2" (0.5.50):
# also CameraCompatibilityInfo, whose field count differs between One UI versions (S23 FE 39aa3131: One UI 8.5
# still answered every camera call with a NullPointerException after framework_patched_oneui85.jar). "# 3"
# (0.5.51): AttributionSourceState too, and the code (dexdump -d): One UI 8.5's CameraCompatibilityInfo and
# getCameraCharacteristics match the guest's (103432ce), so the caller's AttributionSourceState layout is next.
CTD="$STAGE/data/oneos_host_camera_dexdump.txt"
if [ "$(getprop ro.build.version.sdk)" = 36 ] && [ -x /apex/com.android.art/bin/dexdump ] &&
   [ "$(head -n 1 "$CTD" 2>/dev/null)" != "# 3 $(getprop ro.build.fingerprint)" ]; then
    ( t="$STAGE/camdex.tmp"; rm -rf "$t"; mkdir -p "$t" "$STAGE/data" || exit 0
      echo "# 3 $(getprop ro.build.fingerprint)" > "$CTD.new"
      for e in $(unzip -l /system/framework/framework.jar 2>/dev/null | awk '$NF ~ /^classes[0-9]*\.dex$/ {print $NF}'); do
          unzip -p /system/framework/framework.jar "$e" > "$t/x.dex" 2>/dev/null || continue
          grep -a -q -e 'Landroid/hardware/ICameraService$Stub;' -e 'Landroid/content/res/CameraCompatibilityInfo;' -e 'Landroid/content/AttributionSourceState;' "$t/x.dex" 2>/dev/null || continue
          echo "# $e" >> "$CTD.new"
          # 0.5.57: the class's descriptor is the line right after its "Class #" header, so only that header is
          # held and a kept class streams out. The old filter appended every line of every class to one string
          # (quadratic on the big classes of a -d dump): an awk at 100 % of a core for the whole guest boot on
          # the A06, A35 and S25 FE (A06 02847e30, cpu_top), on phones that had no core to spare.
          nice -n 19 /apex/com.android.art/bin/dexdump -d "$t/x.dex" 2>/dev/null | nice -n 19 awk '
              /^Class #[0-9]+/ { hdr = $0; keep = 0; next }
              /Class descriptor  : / && hdr != "" {
                  keep = ($0 ~ /Class descriptor  : .L(android\/hardware\/(ICameraService|ICameraServiceListener|camera2\/ICameraDeviceCallbacks|camera2\/ICameraDeviceUser)\$Stub(\$Proxy)?|android\/content\/res\/CameraCompatibilityInfo|android\/content\/AttributionSourceState);/)
                  if (keep) print hdr
                  hdr = ""
              }
              keep' >> "$CTD.new"
      done
      rm -rf "$t"
      grep -q "TRANSACTION_" "$CTD.new" && mv -f "$CTD.new" "$CTD" && cp -f "$CTD" "$STAGE/diag_host/camera_dexdump.txt" ||
          rm -f "$CTD.new" ) </dev/null >/dev/null 2>&1 &
fi
[ -f "$CTD" ] && cp -f "$CTD" "$STAGE/diag_host/camera_dexdump.txt" 2>/dev/null
# The panel's local HBM (in-house optical fingerprint spot, Galaxy A/S with an optical sensor): One UI's fingerprint
# service leaves it at 1 (on, source off) while its keyguard waits for a finger, and the panel then draws its own
# glowing circle over whatever is shown (A36, fresh Nothing OS, 0.5.18: from the guest's boot animation on, owner:
# "glowing like hell"). One UI's service is stopped now: the panel starts the guest with it off.
LHBM=/sys/class/lcd/panel/local_hbm
if [ -w "$LHBM" ]; then
    v=$(cat "$LHBM" 2>/dev/null)
    case "$v" in 0|'') ;; *) echo 0 > "$LHBM" 2>/dev/null; echo "Panel local HBM was $v at the switch (One UI's fingerprint wait): now $(cat "$LHBM" 2>/dev/null)" ;; esac
fi
# 0.5.73: the guest's system_server (OneOSSehTouch, uid 1000) lights the spot. One UI 9 makes the node system:system 660
# (A36); on the S23 FE (One UI 8) it is not the system user's, every write failed (EACCES), the spot never lit and the
# optical sensor never read a finger (R3037). Given to system for the session; return_to_oneui.sh puts it back.
# 0.5.75: only where the panel has local HBM (SEC_FLOATING_FEATURE_LCD_CONFIG_LOCAL_HBM 1, as guest_prepare.sh decides).
# The S23 FE's panel has the node but no local HBM: with the node the system user's, OneOSSehTouch's write of 2 was
# accepted, it took the spot as lit and skipped the white circle (S23 FE 0.5.74 R3281 and 0.5.73 R3166: no circle in
# either session, every enrolment touch in the dark). Left as One UI has it there, the write fails and the white circle
# and full brightness take over, as on the A34. ONEOS_LHBM_HANDOVER=1 gives it over anyway.
rm -f "$STAGE/host_lhbm_owner"
LHBM_PANEL=0
grep -q '<SEC_FLOATING_FEATURE_LCD_CONFIG_LOCAL_HBM>1</SEC_FLOATING_FEATURE_LCD_CONFIG_LOCAL_HBM>' /system/etc/floating_feature.xml 2>/dev/null && LHBM_PANEL=1
[ "${ONEOS_LHBM_HANDOVER:-0}" = 1 ] && LHBM_PANEL=1
[ "$LHBM_PANEL" = 0 ] && [ -f "$LHBM" ] && echo "Panel local HBM: node present but the panel has no local HBM, left to One UI's owner (the white circle lights the sensor)"
if [ "$LHBM_PANEL" = 1 ] && [ -f "$LHBM" ] && [ ! -L "$LHBM" ]; then
    o=$($BB stat -L -c '%u:%g %a' "$LHBM" 2>/dev/null)
    case "$o" in
        1000:*|'') ;;
        *) echo "$o" > "$STAGE/host_lhbm_owner"
           chown 1000:1000 "$LHBM" 2>/dev/null && chmod u+rw "$LHBM" 2>/dev/null
           echo "Panel local HBM: owner/mode $o, the system user's for the session (now $($BB stat -L -c '%u:%g %a' "$LHBM" 2>/dev/null))" ;;
    esac
fi
# 0.5.73: the panel's fingerprint light circle (Samsung self-mask panels without local HBM, S23 FE): the guest's
# OneOSSehTouch draws it at each touch (guest_prepare.sh oneos_fp_green), so the same hand-over as local HBM.
GREEN=/sys/class/lcd/panel/fp_green_circle
rm -f "$STAGE/host_green_owner"
if [ -f "$STAGE/data/system/oneos_fp_green" ] && [ -f "$GREEN" ] && [ ! -L "$GREEN" ]; then
    o=$($BB stat -L -c '%u:%g %a' "$GREEN" 2>/dev/null)
    case "$o" in
        1000:*|'') ;;
        *) echo "$o" > "$STAGE/host_green_owner"
           chown 1000:1000 "$GREEN" 2>/dev/null && chmod u+rw "$GREEN" 2>/dev/null
           echo "Panel light circle: owner/mode $o, the system user's for the session (now $($BB stat -L -c '%u:%g %a' "$GREEN" 2>/dev/null))" ;;
    esac
fi
# Samsung's in-kernel touch booster (input_booster: each touch raises the CPU clocks for a few hundred ms). One UI
# turns it on through its own services; a guest has none of them, so a session ran without it (enable_event 0):
# ColorOS on the A36, 0.5.20, frames at 14-18 ms median at 120 Hz, 8 ms with it on (owner: "slightly better").
# On for the session; return_to_oneui.sh puts One UI's value back. ONEOS_TOUCH_BOOST=0 leaves it.
IB=/sys/class/input_booster/enable_event
rm -f "$STAGE/host_input_booster"
if [ "${ONEOS_TOUCH_BOOST:-1}" = 1 ] && [ -w "$IB" ]; then
    v=$(cat "$IB" 2>/dev/null)
    case "$v" in
        0) echo "$v" > "$STAGE/host_input_booster"; echo 1 > "$IB" 2>/dev/null
           echo "Touch booster: on for the session (One UI had $v): now $(cat "$IB" 2>/dev/null)" ;;
        *) echo "Touch booster: already on ($v)" ;;
    esac
fi
if [ "${ONEOS_GUEST_TSP_OPT:-1}" = 1 ]; then
    HOST_HIGH_RR=0
    grep -qE 'fps=(9[0-9]|1[0-9][0-9]|2[0-9][0-9])\.' "$STAGE/display_host.txt" 2>/dev/null && HOST_HIGH_RR=1
    TSP_OPT_TARGETS=""
    for d in /sys/class/sec/tsp*; do
        [ -d "$d" ] && [ -w "$d/cmd" ] && [ -r "$d/cmd_list" ] && TSP_OPT_TARGETS="${TSP_OPT_TARGETS:+$TSP_OPT_TARGETS }$d"
    done
    if [ -n "$TSP_OPT_TARGETS" ]; then
        mkdir -p "$STAGE/data"
        printf 'high_rr=%s\nglove=%s\n' "$HOST_HIGH_RR" "${HOST_TOUCH_GLOVE:-0}" > "$STAGE/data/oneos_tsp_host_state" &&
            chmod 644 "$STAGE/data/oneos_tsp_host_state"
        printf 'low_sensitivity_mode_enable,0\nglove_mode,%s\nrefresh_rate_mode,%s\nset_game_mode,0\nset_fast_response,0\n' "${HOST_TOUCH_GLOVE:-0}" "$HOST_HIGH_RR" > "$STAGE/data/oneos_tsp_desired.tmp" &&
            mv -f "$STAGE/data/oneos_tsp_desired.tmp" "$STAGE/data/oneos_tsp_desired" &&
            chmod 644 "$STAGE/data/oneos_tsp_desired"
        for d in $TSP_OPT_TARGETS; do
            while IFS= read -r _tc || [ -n "$_tc" ]; do
                [ -n "$_tc" ] || continue
                grep -qxF "${_tc%%,*}" "$d/cmd_list" 2>/dev/null && printf '%s\n' "$_tc" > "$d/cmd" 2>/dev/null || true
            done < "$STAGE/data/oneos_tsp_desired"
        done
        echo "Touch IC opt: init (high_rr=$HOST_HIGH_RR glove=${HOST_TOUCH_GLOVE:-0} low_sens=0 game=0; One UI had refresh=${HOST_REFRESH_MODE:-unknown} glove=${HOST_TOUCH_GLOVE:-0})"
    fi
fi
echo "=== [5/6] $(date +%T) Executing Mount Hierarchy Preparation ==="
/system/bin/sh "$STAGE/guest_prepare.sh"
PREP_RET=$?
if [ $PREP_RET -ne 0 ]; then
    echo "ERROR: guest_prepare.sh failed (code $PREP_RET)! Returning to One UI."
    # The One UI framework is already stopped; never leave the phone like that.
    /system/bin/sh "$STAGE/return_to_oneui.sh"
    exit 1
fi
awk '$5 ~ /^\/apex(\/|$)/ {print $5, $10}' /proc/1/mountinfo | sort > "$STAGE/host_apex.after"
# 0.5.79 test 12: the one change made on purpose. On the S22s (kernel 5.10) guest_prepare.sh binds a patched
# copy of the tethering module's libnetd_updatable.so over One UI's own for the session (One UI's netd serves the
# guest; return_to_oneui.sh takes it off first) and lists each bind in netd_k510_host.binds. Those mount points,
# exactly, are left out of the comparison; test 11 aborted every such start here (abhera R3850, S22 Ultra).
if [ -s "$STAGE/netd_k510_host.binds" ]; then
    awk 'NR == FNR { skip[$0] = 1; next } !($1 in skip)' "$STAGE/netd_k510_host.binds" "$STAGE/host_apex.after" \
        > "$STAGE/host_apex.after.tmp" && mv -f "$STAGE/host_apex.after.tmp" "$STAGE/host_apex.after"
    echo "One UI's /apex mounts: the session's netd library binds left out of the check ($(tr '\n' ' ' < "$STAGE/netd_k510_host.binds"))"
fi
if ! cmp -s "$STAGE/host_apex.before" "$STAGE/host_apex.after"; then
    echo "ERROR: the container setup changed One UI's /apex mounts:"
    diff "$STAGE/host_apex.before" "$STAGE/host_apex.after" | head -20
    echo "Aborting and returning to One UI."
    /system/bin/sh "$STAGE/return_to_oneui.sh"
    exit 1
fi
echo "One UI's /apex mounts unchanged by the container setup"
echo "Host mounts under $STAGE (outside the rootfs): $(awk -v s="$STAGE/" -v r="$STAGE/rootfs" 'index($2, s) == 1 && index($2, r) != 1 {print $2}' /proc/mounts | tr '\n' ' ')"
if ! /system/bin/sh "$STAGE/check_host_apex.sh" after-setup; then
    echo "ERROR: One UI's APEXes no longer read back after the container setup."
    echo "Aborting and returning to One UI."
    /system/bin/sh "$STAGE/return_to_oneui.sh"
    exit 1
fi
if [ "${ONEOS_PREPARE_ONLY:-0}" = "1" ]; then
    echo "ONEOS_PREPARE_ONLY=1: container prepared and checked, returning to One UI without starting the guest."
    /system/bin/sh "$STAGE/return_to_oneui.sh"
    /system/bin/sh "$STAGE/check_host_apex.sh" after-return
    exit 0
fi

# OneOS: keep the network usable while the guest boots. With One UI's
# ConnectivityService gone nothing maintains the routes, so the phone dropped
# off the network (and the adb tunnel with it) until the guest finished
# booting, which for a broken guest is never. Run guest_prepare's net_fix.sh
# from the host side for the whole session, and log what the network looked
# like, so a drop that routing cannot fix (wifi itself going away) shows up.
# 0.5.56 (A35 battery report: this loop's CPU with the screen off): every 10 s
# for the first 3 minutes (the boot, where it matters), then every 60 s, and the
# APEX check every 5 minutes. net_fix.sh itself stops early when nothing changed,
# and the guest's app loop runs it every 10 s once the guest has booted.
NETFIX="$STAGE/data/local/tmp/net_fix.sh"
for _wl in "$STAGE/net_watch.log" "$STAGE/apex_watch.log"; do
    if [ -f "$_wl" ] && [ "$(stat -c %s "$_wl" 2>/dev/null || echo 0)" -gt 524288 ]; then
        tail -n 200 "$_wl" > "$_wl.tmp" 2>/dev/null && mv -f "$_wl.tmp" "$_wl" 2>/dev/null || true
    fi
done
$BB sh -c "
    n=0; prev_net=''; prev_apex=''
    while [ -f $STAGE/rootfs/system/build.prop ]; do
        n=\$((n + 1))
        /system/bin/sh $NETFIX 2>&1 | sed \"s/^/\$(date +%T) /\"
        gw=\$(ip route show table 4242 2>/dev/null | awk '/default/{print \$3; exit}')
        net_cur=\$(
            ip -4 -o addr show wlan0 2>&1 | awk '{print \$4}'
            ip rule show 2>&1 | awk 'NR <= 6 || /^1499[89]:/ || / iif [^l][^ ]* lookup /'
            ip route show table 4242 2>&1
            [ -d /sys/class/net/swlan0 ] && echo \"swlan0: \$(ip -4 -o addr show swlan0 2>/dev/null | awk '{print \$4}'), ip_forward \$(cat /proc/sys/net/ipv4/ip_forward 2>/dev/null)\"
        )
        if [ \"\$net_cur\" != \"\$prev_net\" ] || [ \$n -le 18 ] || [ \$((n % 10)) -eq 0 ]; then
            echo \"--- \$(date +%T)\"
            [ -n \"\$net_cur\" ] && printf '%s\\n' \"\$net_cur\"
            if [ -n \"\$gw\" ] && { [ \"\$net_cur\" != \"\$prev_net\" ] || [ \$n -le 18 ]; }; then
                ping -c 1 -W 2 \"\$gw\" >/dev/null 2>&1 && echo gateway: ok || echo gateway: unreachable
            fi
            prev_net=\$net_cur
        fi
        # Watch One UI's APEX backing files: after earlier sessions One UI's
        # decompressed APEXes read back with dm-verity I/O errors.
        if [ \$n -le 18 ] || [ \$((n % 5)) -eq 0 ]; then
            apex_cur=\$({
                ls -l /data/apex/decompressed/ 2>&1 | awk '{print \$5, \$6, \$7, \$NF}'
                $BB grep -H '^/data/apex/' /sys/block/loop*/loop/backing_file 2>/dev/null | $BB sed 's|^/sys/block/\([^/]*\)/loop/backing_file:|\1: |'
            } 2>&1)
            if [ \"\$apex_cur\" != \"\$prev_apex\" ] || [ \$((n % 10)) -eq 0 ]; then
                {
                    echo \"--- \$(date +%T) apex\"
                    [ -n \"\$apex_cur\" ] && printf '%s\\n' \"\$apex_cur\"
                } >> $STAGE/apex_watch.log 2>&1
                prev_apex=\$apex_cur
            fi
        fi
        if [ \$n -le 18 ]; then sleep 10; else sleep 60; fi
    done
" </dev/null >>"$STAGE/net_watch.log" 2>&1 &

# The camera hole where the guest runs the panel at another size than its whole
# one (0.4.90). guest_props.sh places ro.oplus.display.screenhole.positon for
# the panel's physical width (host_screenhole), and ColorOS's status bar
# compares it raw with the width of its display ("isHoleType
# stableDisplayWidth: 1440, holeLeftPosition 686,holeRightPosition 754": the
# display's own width in every ColorOS report, on a Fold the panel in use). A
# Galaxy S24+ (Exynos, 1440 px) showed HOLE_RIGHT_TYPE's picture in ColorOS:
# clock and icons in the left half, nothing right of the camera. That is the
# 1440 px hole (about 686..756) on a display 1080 px wide: the guest ran the
# panel in One UI's FHD+ mode. No log of that phone yet; the Snapdragon phones
# in the reports run the whole panel whatever One UI was set to.
# guest_panel_fit.sh <width> <height> [late] places the hole for the size the
# guest has: the switch asks the guest's window manager as soon as it answers
# (fit_guest_panel below, before SystemUI starts) and the UI activator once
# more. Only the main panel's shape (not a flip's cover), only over a value
# OneOS placed itself (ONEOS_GUEST_INNER_HOLE=image and the no-hole value
# stay), and nothing at all where the guest has the whole panel. The property
# is the session's (guest_props.sh removes it on the return); guest_hole_width
# is the width it was last placed for.
rm -f "$STAGE/guest_hole_width" "$STAGE/guest_panel_fit.sh"
cat > "$STAGE/guest_panel_fit.sh" <<'FIT'
#!/system/bin/sh
# Written by oneos_switch.sh at every start; see there. Needs STAGE, BB and RP.
KEY=ro.oplus.display.screenhole.positon
W=$1; H=$2
num() { case "$1" in ''|*[!0-9]*|??????*) return 1 ;; esac; [ "$1" -gt 0 ]; }
num "$W" && num "$H" || exit 0
PS=$(cat "$STAGE/host_panel_size" 2>/dev/null)
case "$PS" in *' '*) ;; *) exit 0 ;; esac
PW=${PS% *}; PH=${PS#* }
num "$PW" && num "$PH" || exit 0
# The main panel's own shape (within 1 %), or it is not this panel.
same=$($BB awk -v w="$W" -v h="$H" -v pw="$PW" -v ph="$PH" 'BEGIN { d = w * ph - h * pw; if (d < 0) d = -d; print (d * 100 <= h * pw) ? 1 : 0 }')
[ "$same" = 1 ] || exit 0
h0=$(cat "$STAGE/host_screenhole" 2>/dev/null)
echo "$h0" | grep -qx '[0-9]\{1,5\},[0-9]\{1,5\}:[0-9]\{1,5\},[0-9]\{1,5\}' || exit 0
# at <width>: the hole as it lies on the panel run <width> px wide.
at() { echo "$h0" | $BB awk -F '[:,]' -v w="$1" -v p="$PW" '{ printf "%d,%d:%d,%d", int($1 * w / p + 0.5), int($2 * w / p + 0.5), int($3 * w / p + 0.5), int($4 * w / p + 0.5) }'; }
cur=$(getprop "$KEY")
[ -n "$cur" ] || exit 0
LAST=$(cat "$STAGE/guest_hole_width" 2>/dev/null)
num "$LAST" || LAST=$PW
if [ "$cur" = "$h0" ]; then
    LAST=$PW
    rm -f "$STAGE/guest_hole_width"
elif [ "$cur" != "$(at "$LAST")" ]; then
    echo "guest_panel_fit: $KEY is $cur, not a value OneOS placed: left alone (the guest's display is ${W}x${H})"
    exit 0
fi
[ "$W" != "$LAST" ] || exit 0
new=$(at "$W")
echo "$new" | grep -qx '[0-9]\{1,5\},[0-9]\{1,5\}:[0-9]\{1,5\},[0-9]\{1,5\}' || exit 0
[ "$new" != "$cur" ] || exit 0
note=""
[ "$3" != late ] || note="; SystemUI was up already and may keep the earlier value until its status bar starts again"
"$RP" -n "$KEY" "$new"
if [ "$(getprop "$KEY")" = "$new" ]; then
    echo "$W" > "$STAGE/guest_hole_width"
    echo "guest_panel_fit: the guest runs the ${PW}x${PH} panel at ${W}x${H}: $KEY=$new, the camera hole at that size (was $cur)$note"
else
    echo "!!! guest_panel_fit: $KEY not set to $new for the guest's ${W}x${H} (it is $(getprop "$KEY"))"
fi
FIT
chmod 755 "$STAGE/guest_panel_fit.sh"

# The guest's own build props (ro.oplus.* etc.), now that its rootfs is mounted.
# 0.5.35: guest_start.sh and the UI activator read the adaptive refresh decision (preflight) from the guest's /data.
rm -f "$STAGE/data/oneos_adaptive"
# Not on a phone with an in-display fingerprint sensor (guest_prepare.sh wrote its place to data/system/oneos_udfps):
# the A36's optical sensor captured slowly and then not at all on back-to-back touches while rendering could drop
# to 60 Hz on the still screen (test 10, owner: "stopped recognizing after 1st attempt"); with rendering at
# 120 Hz it matched every time. One UI also runs the panel at its top rate for the sensor.
# 0.5.77 (owner, A36 OriginOS 12-15: "same sluggish UI"): not for OriginOS. With the pin released to its DisplayManager
# (oneos_dm_refresh) vivo's SurfaceFlinger kept the backdoor flag and a 60 Hz policy (default mode 60 Hz, render 60-60)
# while DisplayManager asked 120-120: the whole session at 60 Hz. Pinned at [120, 120] it ran at 120.
# ONEOS_GUEST_VIVO_ADAPTIVE=1 gives OriginOS adaptive refresh again.
VIVO_ADAPTIVE_OFF=0
[ -f "$STAGE/rootfs/system/framework/vivo-services.jar" ] && [ "${ONEOS_GUEST_VIVO_ADAPTIVE:-0}" != 1 ] && VIVO_ADAPTIVE_OFF=1
if [ "$VIVO_ADAPTIVE_OFF" = 1 ]; then
    rm -f "$STAGE/data/oneos_dm_refresh"
    echo "Adaptive refresh: off for OriginOS (the panel pinned at its top rate; ONEOS_GUEST_VIVO_ADAPTIVE=1 turns it on)"
elif [ "$(cat "$STAGE/adaptive_panel" 2>/dev/null)" = 1 ] && [ "${ONEOS_GUEST_ADAPTIVE:-1}" = 1 ] && [ -d "$STAGE/data" ] && [ ! -L "$STAGE/data" ]; then
    # 0.5.56 (owner, A36 Evolution X, 11-30): with the local HBM armed while the fingerprint overlay is up
    # (guest_seh_arm.py) the optical sensor matches every time with rendering at 60-120 Hz ("Works fine"; and
    # "extremely smooth"), so a phone with an in-display sensor takes adaptive rendering too.
    # ONEOS_GUEST_ADAPTIVE_UDFPS=0 keeps such a phone at its top rate as before.
    if [ -s "$STAGE/data/system/oneos_udfps" ] && [ "${ONEOS_GUEST_ADAPTIVE_UDFPS:-1}" = 0 ]; then
        echo "Adaptive refresh: off (an in-display fingerprint sensor, ONEOS_GUEST_ADAPTIVE_UDFPS=0)"
    else
        : > "$STAGE/data/oneos_adaptive"
        echo "Adaptive refresh: on (the panel at its top rate, rendering down to the lower mode's on a still screen)"
        # 0.5.56: the panel's own modes switched by the guest's DisplayManager (guest_start.sh oneos_sf_kick.sh), for the
        # systems whose framework default OneOSDefaultRefresh.apk sets (guest_prepare.sh stages it for AOSP-based
        # images: no ColorOS, HyperOS or One UI framework).
        rm -f "$STAGE/data/oneos_dm_refresh"
        if [ "${ONEOS_GUEST_DM_REFRESH:-1}" = 1 ] && [ -f "$STAGE/oem/overlay/OneOSDefaultRefresh.apk" ]; then
            : > "$STAGE/data/oneos_dm_refresh"
            echo "Adaptive refresh: the panel switched by the guest's DisplayManager (its Screen refresh rate settings)"
        fi
    fi
fi
/system/bin/sh "$STAGE/guest_props.sh" add "$STAGE/rootfs"
if [ -f "$STAGE/data/oneos_root/enabled" ]; then
    # Bounded, each part timed. Galaxy S24 Ultra ColorOS report 0756b014
    # (0.4.72, HARD_RESET, "stuck on Starting Zygote"): the last line of the
    # switch was guest_props.sh's, then nothing from either part below and
    # no [6/6] for seven minutes, until the phone was force-restarted with
    # the keys (reset reason MPON, "User press reset keys for 7 sec"); the
    # auto-return is armed only at [6/6]. A part that does not finish now
    # ends the session like a failed one. Their own output:
    # data/oneos_root/adb/oneos/run/session.log (in the session logs).
    echo "Guest runtime: $(date +%T) module installers (oneos_runtime.sh install)"
    timeout 240 "$BB" chroot "$STAGE/rootfs" /system/bin/sh /data/oneos_runtime.sh install
    GR_RC=$?
    if [ "$GR_RC" = 0 ]; then
        echo "Guest runtime: $(date +%T) modules onto the tree (guest_modules.sh)"
        BB="$BB" timeout 120 /system/bin/sh "$STAGE/tmp/guest_modules.sh"
        GR_RC=$?
    fi
    if [ "$GR_RC" != 0 ]; then
        [ "$GR_RC" = 124 ] && echo "Guest runtime: $(date +%T) that part did not finish in time and was stopped"
        echo "Guest module installation failed (exit $GR_RC); returning to One UI"
        /system/bin/sh "$STAGE/return_to_oneui.sh"
        exit 1
    fi
    echo "Guest runtime: $(date +%T) modules ready"
fi

# --- STOP HOST DAEMONS & LAUNCH CONTAINER ---
echo "=== [6/6] $(date +%T) Launching the guest takeover daemon ==="

# Stop the HOST media codec stack. The guest's libmedia binds `media.codec` from
# the shared servicemanager, i.e. Samsung's mediaserver - whose IMediaCodecList
# AIDL hash differs from the GSI's. The reply parcel is then parsed as garbage
# ("enforceInterface() expected 'android.gui.IGraphicBufferProducer' but read
# 'android.media.IMediaCodecList'", "AString: ctor got NULL"), which yields a
# codec list with a bogus length, so findCodecForFormat -> codecHandlesFormat
# spins ~2M times inside both system_server and SystemUI, round-tripping to
# mediaserver each iteration. That is the 125% CPU / constant overheating / GB
# of logcat. With no media.codec registered the lookup fails fast and the list
# is empty. Audio is unaffected (audioserver is its own process and is kept).
# mediaserver must stay UP even though the codec list is unusable: apps play
# short sounds with MediaPlayer, and MediaPlayer.setDataSource blocks in
# IMediaDeathNotifier::getMediaPlayerService when "media.player" is missing.
# That is a 5 s main-thread stall -> ANR -> force-close: Messaging died on every
# send because of its "sent" sound (playSentSound), and any app doing the same
# would die too. Keep only the codec processes down, which is what causes the
# spin described above.
#
# OneOS: on Android 17 there is no media.codec service any more (codecs go
# through the Codec2 HAL stores directly), yet guests still overheat talking to
# Samsung's modified mediaserver/mediaextractor/mediametrics. So by default the
# host's copies are stopped and guest_start.sh starts the GUEST's own, which
# share the guest framework's AIDL. The Codec2 HALs (vendor-qti-media-c2-hal,
# media.swcodec) stay on the host: they are stable versioned AIDL either way.
# Set ONEOS_GUEST_MEDIA=0 to get the old behaviour back.
if [ "${ONEOS_GUEST_MEDIA:-1}" = "1" ]; then
    for svc in media mediaextractor mediametrics media.codec media.metrics; do
        setprop ctl.stop $svc 2>/dev/null || true
    done
    kill -9 $(pidof mediaserver) $(pidof mediaextractor) $(pidof media.metrics) $(pidof media.codec) 2>/dev/null || true
    touch "$STAGE/data/guest_media.flag"
else
    rm -f "$STAGE/data/guest_media.flag"
    setprop ctl.start media 2>/dev/null || true
    for svc in media.codec media.metrics; do
        setprop ctl.stop $svc 2>/dev/null || true
    done
    kill -9 $(pidof media.codec) $(pidof media.metrics) 2>/dev/null || true
fi

# Audio handover (run 29): ColorOS's IAudioPolicyService numbering is not
# Samsung's (listAudioProductStrategies -61, setStreamVolumeIndex -22,
# getDevicesForAttributes arrived as an AudioFlinger-only call) and Samsung's
# AudioFlinger refused every app stream. Stop the host audioserver;
# guest_start.sh starts the GUEST's, which drives Samsung's audio HAL through
# the stable android.hardware.audio.core AIDL like a GSI, and falls back to
# Samsung's if it does not register. The HAL is stopped and started so the
# guest's gets it fresh. ONEOS_GUEST_AUDIO=0 keeps Samsung's audioserver.
if [ "${ONEOS_GUEST_AUDIO:-1}" = "1" ]; then
    touch "$STAGE/data/guest_audio.flag"
    AHAL=$(getprop | sed -n 's/^\[init\.svc\.\(vendor\.audio-hal[^]]*\)\]: \[running\]$/\1/p' | tr '\n' ' ')
    # Snapshot other running audio companion services (e.g. Exynos AIDL
    # Audio_ParameterParser_exynos / ISecAudioHal / audio-effect services) before
    # stopping host audioserver: Samsung's init.rc stops companion services on
    # init.svc.audioserver=stopped, and restarting only vendor.audio-hal* left
    # IHalAdapterVendorExtension/default stopped for the entire guest session.
    AUDIO_COMP_BEFORE=$(getprop | sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | grep -iE 'audio|param|parser|vendorext|hal-adapter' | grep -vxF 'audioserver' | grep -ivE 'bluetooth|btaudio|bt_audio' | tr '\n' ' ')
    echo "$AHAL" > "$STAGE/host_audio_hal_svcs"
    # Mounted BEFORE the HAL is stopped (0.5.62 pr456test5, A36): between ctl.stop and ctl.start a client asked
    # servicemanager for the effect factory, init started the HAL on demand 2 s before the mounts, the ctl.start
    # below was a no-op and the guest had no SoundBoosterPlus (create failed -3). The running host HAL already
    # read its configuration, so mounting under it changes nothing for it; every start after the stop sees ours.
    # Samsung's speaker tuning for a guest on a Qualcomm Galaxy (0.5.62). There One UI's own audioserver runs
    # SoundBoosterPlus in-process (libcorefx -> liblegacyeffects -> /system/lib64/libsamsungSoundbooster_plus_legacy.so,
    # SoundBoosterPlus logs in pid audioserver on the A36); the vendor effect HAL (audiohalservice.qti) loads AIDL
    # effects only and Samsung lists no SoundBooster in audio_effects_config_sec.xml. A guest's audioserver got Dolby at
    # most: OneOSSoundFx "create SoundBoosterPlus failed: -3", untuned speakers (owner, A36 ColorOS 12-07: speakers and
    # ringtones "super shit"). liboneos_sbaidl.so (switcher/native/sbaidl) is the vendor's own legacy SoundBoosterPlus
    # (/vendor/lib64/soundfx/libsamsungSoundbooster_plus.so) as an AIDL effect: put next to it by a read-only overlay
    # (its layer in /dev: overlayfs refuses the casefolded /data) and listed in a bound copy of the effect
    # configuration, both before the HAL starts, so OneOSSoundFx's SoundBoosterPlus (type ee8aeac0) is created on the
    # guest's speaker outputs. Probe through the wrapper on the A36 (-23 dB tones): 60 Hz -12 dB, 150 Hz +13.6 dB,
    # 1 kHz +0.7 dB, 6 kHz +8 dB, left and right speakers apart. return_to_oneui.sh takes both mounts away before One
    # UI's HAL restarts. ONEOS_GUEST_QTI_SOUNDBOOSTER=0: off.
    QSB_XML=/vendor/etc/audio_effects_config_sec.xml
    QSB_FX=/vendor/lib64/soundfx
    QSB_L=/dev/oneos_sbfx
    QSB_UUID=50de45f0-5d4c-11e5-a837-0800200c9a66
    rm -f "$STAGE/qti_sb_mounts"
    if [ "${ONEOS_GUEST_QTI_SOUNDBOOSTER:-1}" = 1 ] && [ -f "$STAGE/liboneos_sbaidl.so" ] && [ -f "$QSB_XML" ] &&
       [ -f "$QSB_FX/libsamsungSoundbooster_plus.so" ] && [ ! -e "$QSB_FX/liboneos_sbaidl.so" ] &&
       [ -f /vendor/lib64/android.hardware.audio.effect-V2-ndk.so ] && [ -f /vendor/lib64/android.media.audio.common.types-V3-ndk.so ] &&
       grep -q '<libraries>' "$QSB_XML" && grep -q '<effects>' "$QSB_XML" && ! grep -qi "$QSB_UUID" "$QSB_XML"; then
        rm -rf "$QSB_L"
        awk -v u="$QSB_UUID" '{ print }
            /<libraries>/ && !l { print "        <library name=\"oneos_soundbooster\" path=\"liboneos_sbaidl.so\"/>"; l = 1 }
            /<effects>/ && !e { print "        <effect name=\"soundbooster_plus\" library=\"oneos_soundbooster\" uuid=\"" u "\"/>"; e = 1 }' \
            "$QSB_XML" > "$STAGE/qti_sb_effects.xml"
        if [ "$(grep -c 'oneos_soundbooster' "$STAGE/qti_sb_effects.xml" 2>/dev/null)" = 2 ] &&
           mkdir -p "$QSB_L" && cp "$STAGE/liboneos_sbaidl.so" "$QSB_L/liboneos_sbaidl.so" &&
           chmod 755 "$QSB_L" && chmod 644 "$QSB_L/liboneos_sbaidl.so" "$STAGE/qti_sb_effects.xml" &&
           chcon u:object_r:vendor_file:s0 "$QSB_L" "$QSB_L/liboneos_sbaidl.so" &&
           chcon u:object_r:vendor_configs_file:s0 "$STAGE/qti_sb_effects.xml" &&
           mount -t overlay overlay -o "ro,lowerdir=$QSB_L:$QSB_FX" "$QSB_FX"; then
            if mount -o bind,ro "$STAGE/qti_sb_effects.xml" "$QSB_XML"; then
                printf '%s\n%s\n' "$QSB_XML" "$QSB_FX" > "$STAGE/qti_sb_mounts"
                echo "Audio effects (Qualcomm): Samsung SoundBoosterPlus for the guest (liboneos_sbaidl.so in $QSB_FX, listed in $QSB_XML)"
            else
                umount -l "$QSB_FX" 2>/dev/null
                rm -rf "$QSB_L"
                echo "!!! Audio effects (Qualcomm): could not bind the effect configuration; no SoundBoosterPlus"
            fi
        else
            rm -rf "$QSB_L"
            echo "!!! Audio effects (Qualcomm): could not add liboneos_sbaidl.so to $QSB_FX; no SoundBoosterPlus"
        fi
    fi
    setprop ctl.stop audioserver
    n=0
    while [ $n -lt 25 ] && pidof audioserver >/dev/null; do n=$((n + 1)); sleep 0.2; done
    kill -9 $(pidof audioserver) 2>/dev/null || true
    for s in $AHAL; do setprop ctl.stop $s; done
    sleep 1
    EX_PRI_XML=/vendor/etc/primary_audio_policy_configuration_sec_on_gsi.xml
    rm -f "$STAGE/exynos_a2dp_sw_xml"
    [ -e "$EX_PRI_XML" ] && $BB umount -l "$EX_PRI_XML" 2>/dev/null || true
    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] &&
       [ "$(cat "$STAGE/guest_bt_sw" 2>/dev/null)" = exynos_aidl ] &&
       [ -s "$STAGE/oneos_primary_a2dp_sw.xml" ] && [ -f "$EX_PRI_XML" ]; then
        chmod 644 "$STAGE/oneos_primary_a2dp_sw.xml"
        chcon u:object_r:vendor_configs_file:s0 "$STAGE/oneos_primary_a2dp_sw.xml" 2>/dev/null || true
        if $BB mount -o bind,ro "$STAGE/oneos_primary_a2dp_sw.xml" "$EX_PRI_XML"; then
            echo "$EX_PRI_XML" > "$STAGE/exynos_a2dp_sw_xml"
            echo "Audio policy (Exynos AIDL): bound A2DP-free primary GSI config over $EX_PRI_XML (A2DP routes via IModule/bluetooth software datapath)"
        else
            echo "!!! WARNING: Audio policy (Exynos AIDL): could not bind $STAGE/oneos_primary_a2dp_sw.xml over $EX_PRI_XML"
        fi
    fi
    # 0.5.79 test 4: Qualcomm AIDL phones on software A2DP (guest_props.sh qti_nocap: the S25 family, S24 Ultra).
    # Turning offload off in the guest's Bluetooth stack was not enough: Qualcomm's HAL builds its "default" module
    # from audio_module_config_primary*.xml, whose BT A2DP Out/Headphones/Speaker ports (connection bt-a2dp) are the
    # hardware-offload path, and the guest's policy still routed music there (S25+ ColorOS R3692, mohammeddtariqq:
    # "setAudioPatch [deep_buffer -> BT A2DP Out]", offload session not active, silence). Copies without those ports
    # and their routes are bound over every such file that exists (plain, _sec_on_gsi, the SKU's) while the HAL is
    # down, so A2DP goes to IModule/bluetooth (btaudio_sw) as on Exynos. Recorded in exynos_a2dp_sw_xml, one path a
    # line; return_to_oneui.sh unbinds them before One UI's HAL restarts. ONEOS_GUEST_BT_OFFLOAD=1 skips it.
    if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ "$(cat "$STAGE/guest_bt_sw" 2>/dev/null)" = qti_nocap ]; then
        QSKU=$(getprop ro.boot.product.vendor.sku)
        qn=0
        for QX in /vendor/etc/audio/audio_module_config_primary.xml /vendor/etc/audio/audio_module_config_primary_sec_on_gsi.xml \
                  ${QSKU:+/vendor/etc/audio/sku_$QSKU/audio_module_config_primary.xml /vendor/etc/audio/sku_$QSKU/audio_module_config_primary_sec_on_gsi.xml}; do
            [ -f "$QX" ] && [ ! -L "$QX" ] || continue
            $BB umount -l "$QX" 2>/dev/null || true
            qn=$((qn + 1))
            QS="$STAGE/oneos_primary_a2dp_sw_$qn.xml"
            if $BB awk 'function flush_dp(  tn) {
    if (blk ~ /connection="bt-a2dp"/ && blk ~ /role="sink"/) {
        if (match(blk, /tagName="[^"]*"/)) { tn = substr(blk, RSTART + 9, RLENGTH - 10); drop[tn] = 1 }
        n++
    } else printf "%s", blk
    blk = ""; st = 0
}
function flush_rt(  sn) {
    sn = ""
    if (match(blk, /sink="[^"]*"/)) sn = substr(blk, RSTART + 6, RLENGTH - 7)
    if (!(sn in drop)) printf "%s", blk
    blk = ""; st = 0
}
{
    line = $0 "\n"
    if (st == 0) {
        if ($0 ~ /<devicePort([ \t>]|$)/) {
            blk = line
            if ($0 ~ /<\/devicePort>/ || $0 ~ /\/>[ \t\r]*$/) flush_dp(); else st = 1
            next
        }
        if ($0 ~ /<route([ \t>]|$)/) {
            blk = line
            if ($0 ~ /\/>[ \t\r]*$/ || $0 ~ /<\/route>/) flush_rt(); else st = 3
            next
        }
        printf "%s", line
    } else if (st == 1) {
        blk = blk line
        if ($0 ~ /<\/devicePort>/) flush_dp()
    } else {
        blk = blk line
        if ($0 ~ /\/>[ \t\r]*$/ || $0 ~ /<\/route>/) flush_rt()
    }
}
END { if (blk != "") printf "%s", blk; exit (n > 0 ? 0 : 1) }' "$QX" > "$QS" && [ -s "$QS" ] && $BB grep -qs '</module>' "$QS" &&
               $BB grep -qs 'OUT_SPEAKER' "$QS" && ! $BB grep -qs 'connection="bt-a2dp"[^>]*role="sink"' "$QS" &&
               ! $BB grep -qs 'sink="BT A2DP' "$QS"; then
                chmod 644 "$QS"
                chcon u:object_r:vendor_configs_file:s0 "$QS" 2>/dev/null || true
                if $BB mount -o bind,ro "$QS" "$QX"; then
                    echo "$QX" >> "$STAGE/exynos_a2dp_sw_xml"
                    echo "Audio policy (Qualcomm AIDL): bound $QX without its bt-a2dp offload ports (A2DP through IModule/bluetooth)"
                else
                    rm -f "$QS"
                    echo "!!! WARNING: Audio policy (Qualcomm AIDL): could not bind an A2DP-free copy over $QX"
                fi
            else
                rm -f "$QS"
                echo "Audio policy (Qualcomm AIDL): $QX has no bt-a2dp offload ports to take out, left as it is"
            fi
        done
    fi
    for s in $AHAL; do setprop ctl.start $s; done
    AUDIO_COMP_RESTARTED=""
    for s in $AUDIO_COMP_BEFORE; do
        case " $AHAL " in *" $s "*) continue ;; esac
        case "$(getprop "init.svc.$s")" in
            stopped|stopping)
                setprop ctl.start "$s"
                AUDIO_COMP_RESTARTED="$AUDIO_COMP_RESTARTED$s " ;;
        esac
    done
    # Also start any stopped audio parameter-parser / vendor-extension service
    # (e.g. if it was already stopped before the switch or stopped asynchronously).
    for s in $(getprop | sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[stopped\]$/\1/p' | grep -iE 'param|parser|vendorext|hal-adapter' | grep -i 'audio' | tr '\n' ' '); do
        case " $AHAL $AUDIO_COMP_RESTARTED " in *" $s "*) continue ;; esac
        setprop ctl.start "$s"
        AUDIO_COMP_RESTARTED="$AUDIO_COMP_RESTARTED$s "
    done
    echo "Host audioserver: $(getprop init.svc.audioserver); audio HAL services restarted: ${AHAL:-none found}${AUDIO_COMP_RESTARTED:+; companions restarted: $AUDIO_COMP_RESTARTED}"
    # The audio HAL adapter's vendor extension. Some phones (S25 QTI, S24 FE HIDL)
    # set ro.audio.ihaladaptervendorextension_enabled=true while no standalone
    # IHalAdapterVendorExtension/default runs once One UI's audioserver is stopped
    # (forcing false prevents guest audioserver from waiting forever). Conversely,
    # Exynos AIDL phones such as Galaxy A56 run Audio_ParameterParser_exynos as a
    # standalone vendor service while leaving the property unset: libaudiohal@aidl.so
    # defaults property_get_bool(..., false) and drops every vendor setParameters call
    # (Dolby KVPs, amp temperature, stereo earpiece amp, A2DP offload connect/format).
    # Probe (and wake if lazy via PING_TRANSACTION) IHalAdapterVendorExtension/default
    # after HAL/companion restart, align the session property to match reality, and
    # record the host state for clean restore on return.
    AVX=ro.audio.ihaladaptervendorextension_enabled
    if [ -n "$RP" ]; then
        avx_cur=$(getprop "$AVX")
        avx_decl=0
        if [ -x "$STAGE/oneos_btaudio" ] && [ "$("$STAGE/oneos_btaudio" --declared android.media.audio.IHalAdapterVendorExtension/default 2>/dev/null)" = 1 ]; then
            avx_decl=1
        elif grep -rqs 'IHalAdapterVendorExtension' /vendor/etc/vintf/ /odm/etc/vintf/ /system_ext/etc/vintf/ /apex/*/etc/vintf/ 2>/dev/null; then
            avx_decl=1
        fi
        avx_found=0
        if timeout 3 service check android.media.audio.IHalAdapterVendorExtension/default 2>/dev/null | grep -q ": found"; then
            avx_found=1
        fi
        # service check never wakes a lazy HAL; service call uses getService() and
        # wakes lazy services on AIDL/declared phones with a 2 s cap (INTERFACE = 1598968902).
        if [ "$avx_found" = 0 ]; then
            avx_try_wake=0
            if [ "$avx_decl" = 1 ] || [ "$avx_cur" = true ] || [ -n "$AUDIO_COMP_RESTARTED" ]; then
                avx_try_wake=1
            else
                case "$AHAL" in *aidl*) avx_try_wake=1 ;; esac
            fi
            if [ "$avx_try_wake" = 1 ]; then
                timeout 2 service call android.media.audio.IHalAdapterVendorExtension/default 1598968902 >/dev/null 2>&1 || true
            fi
        fi
        avx_max=10
        if [ "$avx_cur" != true ]; then
            case "$AHAL" in *aidl*) avx_max=6 ;; *) avx_max=1 ;; esac
        fi
        n=0
        while [ "$avx_found" = 0 ] && [ $n -lt $avx_max ]; do
            if timeout 5 service check android.media.audio.IHalAdapterVendorExtension/default 2>/dev/null | grep -q ": found"; then
                avx_found=1; break
            fi
            n=$((n + 1))
            [ $n -lt $avx_max ] && sleep 0.5
        done
        if [ "$avx_found" = 1 ] && [ "$avx_cur" != true ]; then
            if [ -n "$avx_cur" ]; then
                grep -q "^$AVX=" "$STAGE/guest_props.overridden" 2>/dev/null || echo "$AVX=$avx_cur" >> "$STAGE/guest_props.overridden"
            else
                grep -qxF "$AVX" "$STAGE/guest_props.added" 2>/dev/null || echo "$AVX" >> "$STAGE/guest_props.added"
            fi
            "$RP" -n "$AVX" true 2>/dev/null &&
                echo "Audio: $AVX=true for the session (IHalAdapterVendorExtension/default found after HAL restart; host had '${avx_cur:-unset}', declared=$avx_decl)"
        elif [ "$avx_found" = 0 ] && [ "$avx_cur" = true ]; then
            grep -q "^$AVX=" "$STAGE/guest_props.overridden" 2>/dev/null || echo "$AVX=true" >> "$STAGE/guest_props.overridden"
            "$RP" -n "$AVX" false 2>/dev/null &&
                echo "Audio: $AVX=false for the session (no IHalAdapterVendorExtension with One UI's audioserver stopped; declared=$avx_decl)"
        else
            case "$AHAL" in *aidl*)
                echo "Audio: $AVX kept at '${avx_cur:-unset}' (IHalAdapterVendorExtension found=$avx_found, declared=$avx_decl)" ;;
            esac
        fi
    fi
else
    rm -f "$STAGE/data/guest_audio.flag" "$STAGE/host_audio_hal_svcs"
    setprop ctl.start audioserver
    n=0; while [ $n -lt 25 ] && ! service check media.audio_policy 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.2; done
    echo "Host audioserver kept: $(getprop init.svc.audioserver)"
fi

# Bluetooth audio on a phone with only Samsung's Bluetooth audio HAL (0.4.33).
# The SM8750 and older Galaxies register vendor.samsung.hardware.bluetooth.audio.
# ISehBluetoothAudioProviderFactory and not Android's IBluetoothAudioProviderFactory,
# so a guest's Bluetooth found no audio HAL: devices connected and the sound
# stayed on the phone (S24 Ultra, S25 Ultra, A57 reports). Samsung's interface is
# Android's version 2 under other names; oneos_btaudio (switcher/native) serves
# Android's factory and forwards to Samsung's. The guest's stack asks
# servicemanager whether the name is declared before it looks, so the instance
# is declared for the session: a copy of the vendor manifest fragment that
# declares Samsung's HAL, with Android's factory added, is bound over it, and
# /apex/apex-info-list.xml is touched, which makes servicemanager read the
# manifests again (libvintf keys its cache on that file's mtime). Both go back
# on the return (return_to_oneui.sh): One UI's own stack would otherwise wait
# for a factory nobody serves. Samsung's audio HAL carries Qualcomm's provider
# for Android's factory as well and tries to register it when a guest opens
# its Bluetooth module ("BtAudioAIDLService: Could not register ...
# IBluetoothAudioProviderFactory/default, status=-3", S24 Ultra ColorOS
# sessions): with the declaration that now succeeds and replaces the bridge's
# registration. That is NOT as good: the audio HAL's own Bluetooth path waits
# for Samsung's sessions, so playback on Qualcomm's provider fails with -38 and
# the sound stays on the speaker (Galaxy S23 ColorOS, report c49cdbce). The
# bridge therefore takes the name back whenever another process holds it; the
# return restarts the audio HAL after taking the declaration back. Only when Samsung's
# factory is registered and Android's is not; ONEOS_GUEST_BT_AUDIO_BRIDGE=0
# leaves it all alone.
rm -f "$STAGE/bt_bridge_vintf"
BTA_AOSP=android.hardware.bluetooth.audio.IBluetoothAudioProviderFactory/default
BTA_SEH=vendor.samsung.hardware.bluetooth.audio.ISehBluetoothAudioProviderFactory/default
# The audio HAL that serves Samsung's factory was restarted just above and
# registers it again only after a few seconds: 0.4.33's first S25 Ultra
# sessions checked at once, found nothing and skipped the bridge without a word
# (f0fffbb5, 04857daa). So the vendor manifest decides whether this is such a
# phone, servicemanager whether Android's factory is declared (the
# SM8850 phones declare it themselves), and the start waits for Samsung's.
BT_WHY=""
BT_FRAG=$(grep -l -s "vendor.samsung.hardware.bluetooth.audio" /vendor/etc/vintf/manifest/*.xml | head -n 1)
[ -n "$BT_FRAG" ] || BT_FRAG=$(grep -l -s "vendor.samsung.hardware.bluetooth.audio" /vendor/etc/vintf/manifest.xml)
# Also check SKU and ODM VINTF manifests (e.g. manifest_taro.xml on SM8450).
if [ -z "$BT_FRAG" ]; then
    BT_SKU=$(getprop ro.boot.product.vendor.sku)
    BT_FRAG=$(grep -l -s "vendor.samsung.hardware.bluetooth.audio" ${BT_SKU:+"/vendor/etc/vintf/manifest_${BT_SKU}.xml"} \
        /odm/etc/vintf/manifest*.xml /odm/etc/vintf/manifest/*.xml 2>/dev/null | head -n 1)
fi
BT_HIDL=0
if [ "${ONEOS_GUEST_BT_AUDIO_BRIDGE:-1}" != 1 ]; then
    BT_WHY="off (ONEOS_GUEST_BT_AUDIO_BRIDGE=$ONEOS_GUEST_BT_AUDIO_BRIDGE)"
elif [ ! -f "$STAGE/oneos_btaudio" ] || [ -L "$STAGE/oneos_btaudio" ]; then
    BT_WHY="no oneos_btaudio in the stage"
elif [ -z "$BT_FRAG" ]; then
    BT_WHY="not needed (no vendor manifest declares Samsung's Bluetooth audio HAL)"
elif chmod 755 "$STAGE/oneos_btaudio" && [ "$(timeout 5 "$STAGE/oneos_btaudio" --declared "$BTA_AOSP" 2>/dev/null)" = 1 ]; then
    BT_WHY="not needed (the vendor declares Android's factory itself)"
elif [ "$(grep -c '</manifest>' "$BT_FRAG")" != 1 ]; then
    BT_WHY="$BT_FRAG is not one manifest; not started"
elif ! grep -qs 'ISehBluetoothAudioProviderFactory' /vendor/etc/vintf/manifest/*.xml /vendor/etc/vintf/manifest.xml "$BT_FRAG" 2>/dev/null && grep -q 'ISehBluetoothAudioProvidersFactory' "$BT_FRAG"; then
    BT_HIDL=1
    n=0
    while [ $n -lt 30 ] && ! timeout 5 lshal 2>/dev/null | grep -q "ISehBluetoothAudioProvidersFactory/default"; do n=$((n + 1)); sleep 0.5; done
    if ! timeout 5 lshal 2>/dev/null | grep -q "ISehBluetoothAudioProvidersFactory/default"; then
        BT_WHY="Samsung's HIDL factory was not registered 15 s after the audio HAL restart; not started"
    fi
else
    n=0
    while [ $n -lt 30 ] && ! timeout 5 service check "$BTA_SEH" 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.5; done
    if ! timeout 5 service check "$BTA_SEH" 2>/dev/null | grep -q ": found"; then
        BT_WHY="Samsung's factory was not registered 15 s after the audio HAL restart; not started"
    fi
fi
BT_COPY="$STAGE/oneos_bt_vintf.xml"
if [ -n "$BT_WHY" ]; then
    echo "Bluetooth audio bridge: $BT_WHY"
else
    if [ "$BT_HIDL" = 1 ]; then
        echo "Bluetooth audio bridge: Samsung's HIDL factory registered after $((n / 2)) s"
    else
        echo "Bluetooth audio bridge: Samsung's factory registered after $((n / 2)) s"
    fi
    $BB awk '/<\/manifest>/ {
        print "    <hal format=\"aidl\">"
        print "        <name>android.hardware.bluetooth.audio</name>"
        print "        <version>2</version>"
        print "        <fqname>IBluetoothAudioProviderFactory/default</fqname>"
        print "    </hal>"
    } { print }' "$BT_FRAG" > "$BT_COPY"
    chmod 644 "$BT_COPY"
    chcon u:object_r:vendor_configs_file:s0 "$BT_COPY" 2>/dev/null
    if grep -q "IBluetoothAudioProviderFactory/default" "$BT_COPY" && $BB mount -o bind,ro "$BT_COPY" "$BT_FRAG"; then
        echo "$BT_FRAG" > "$STAGE/bt_bridge_vintf"
        touch /apex/apex-info-list.xml
        if [ "$BT_HIDL" = 1 ]; then
            # Software A2DP for the HIDL bridge; the phone's own value goes to guest_props.overridden so the
            # return puts it back (One UI would otherwise keep software A2DP until a reboot).
            bt_off=$(getprop persist.bluetooth.a2dp_offload.disabled)
            if [ "$bt_off" != true ] && $RP -n persist.bluetooth.a2dp_offload.disabled true 2>/dev/null; then
                grep -q '^persist.bluetooth.a2dp_offload.disabled=' "$STAGE/guest_props.overridden" 2>/dev/null ||
                    echo "persist.bluetooth.a2dp_offload.disabled=$bt_off" >> "$STAGE/guest_props.overridden"
            fi
            setprop log.tag.BTAudioProviderSession_2_1 SILENT 2>/dev/null || true
            (umask 027; $BB nohup "$STAGE/oneos_btaudio" --hidl > "$STAGE/oneos_btaudio.log" 2>&1 </dev/null &)
        else
            # The S24 Ultra with the images that play through the vendor's Bluetooth
            # module (guest_prepare.sh, apm_s24u_module) takes the name back only when
            # servicemanager says another process registered it (pull request #358).
            # 12-21 Hello UI on every One UI 9 phone: helloui17-wukong in the list too.
            BT_WATCH=""
            [ "${ONEOS_GUEST_BT_AUDIO_WATCH:-1}" = 1 ] && BT_WATCH=--watch-replacements
            (umask 027; $BB nohup "$STAGE/oneos_btaudio" $BT_WATCH > "$STAGE/oneos_btaudio.log" 2>&1 </dev/null &)
        fi
        n=0
        while [ $n -lt 25 ] && ! timeout 5 service check "$BTA_AOSP" 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.2; done
        echo "Bluetooth audio bridge: $(timeout 5 "$STAGE/oneos_btaudio" --check 2>&1) (manifest: $BT_FRAG; $(head -n 1 "$STAGE/oneos_btaudio.log" 2>/dev/null))"
    else
        echo "Bluetooth audio bridge: could not declare the factory over $BT_FRAG; not started"
    fi
fi

# Same handover for wifi. The guest's WifiService binds IWificond (service
# "wifinl80211") and drives the vendor HAL through it. Samsung's wificond is
# still holding the client interface that One UI's (now dead) WifiService
# created, so every startScan() comes back "status: -1" and the framework sees
# "No scan results" - wifi looks broken but only the scanner is wedged. The
# GSI's own wificond starts in guest_start.sh and scans fine against the same
# vendor HAL.
setprop ctl.stop wificond 2>/dev/null || true
kill -9 $(pidof wificond) 2>/dev/null || true
sleep 1
# Pixel 17 has no wificond (only AOSP's /system/bin/wificond link to a
# system_ext binary its system_ext lacks) and needs none: its wifi module
# (config_wificondMigrationEnabled=true) drives nl80211 itself ("Nl80211Native:
# useWificond: false") and never binds "wifinl80211". One UI's is restarted idle,
# with no client interface, for One UI only; its "No handler for scan result
# notification" warnings are expected (ColorOS run 36a has them too). The link is
# absolute, so resolve it inside the guest's rootfs, not the host's.
GW=$(readlink "$STAGE/rootfs/system/bin/wificond" 2>/dev/null)
case "$GW" in /*) GW="$STAGE/rootfs$GW" ;; "") GW="$STAGE/rootfs/system/bin/wificond" ;; *) GW="$STAGE/rootfs/system/bin/$GW" ;; esac
if [ ! -f "$GW" ]; then
    setprop ctl.start wificond 2>/dev/null || true
    echo "No wificond in the guest image (its wifi module drives nl80211 itself): One UI's restarted idle ($(getprop init.svc.wificond))"
fi
# The phone's own A/B updater stays stopped while the guest runs. It is a
# shared binder service: the guest's Google Play services system update, or
# the setup wizard's update check, could hand it a payload for the phone.
# init does not restart a service stopped this way; the return's reboot starts
# it again (an interrupted One UI update resumes then).
if [ -n "$(getprop init.svc.update_engine)" ] && [ "$(getprop init.svc.update_engine)" != stopped ]; then
    setprop ctl.stop update_engine 2>/dev/null
    n=0; while [ $n -lt 10 ] && [ "$(getprop init.svc.update_engine)" = running ]; do n=$((n + 1)); sleep 0.2; done
    echo "Phone updater (update_engine) stopped for the session: $(getprop init.svc.update_engine)"
fi

# ColorOS's bootanimation opens /data/local/bootanimation.zip before its own
# Find N animation (run 30 logcat). The owner wants ColorOS's animation kept,
# so make sure nothing in the staged /data shadows it.
rm -f "$STAGE/data/local/bootanimation.zip"
# Chrome in the guest (0.4.33): on Android 17 Chrome starts its renderers as
# native-only services (NativeOnlySandboxedProcessService, through zygote_next),
# which the guest cannot start: zygote_next is One UI's, so
# guest_no_native_services.py refuses them, and Chrome has no fallback for that
# service, so no page ever rendered ("Failed to establish the service
# connection", every guest since 0.4.25). Chrome only takes that
# path while its JavalessRenderers feature is on, and the --javaless-renderers
# switch decides first (ChildProcessCreationParamsImpl, JavalessRenderersFeatureList);
# Chrome reads /data/local/chrome-command-line with no further condition
# (CommandLineInitUtil). With the switch at disabled Chrome uses its Java
# renderers, which start through the guest's own app zygote like WebView's.
# The guest's /data/local, written before the guest runs; data the guest can
# write, so never through a link. A file the user made keeps its flags.
# ONEOS_GUEST_CHROME_JAVA_RENDERERS=0 leaves it alone.
CCL="$STAGE/data/local/chrome-command-line"
if [ "${ONEOS_GUEST_CHROME_JAVA_RENDERERS:-1}" = 1 ] && [ -d "$STAGE/data/local" ] && [ ! -L "$STAGE/data/local" ]; then
    if [ -L "$CCL" ] || { [ -e "$CCL" ] && [ ! -f "$CCL" ]; }; then
        echo "Chrome: $CCL is not a plain file; left alone"
    elif [ ! -e "$CCL" ]; then
        (set -C; echo "_ --javaless-renderers=disabled" > "$CCL") 2>/dev/null && chmod 644 "$CCL" &&
            echo "Chrome: Java renderers (data/local/chrome-command-line made)"
    elif ! grep -q -- "--javaless-renderers" "$CCL"; then
        CCL_LINE="$(head -n 1 "$CCL") --javaless-renderers=disabled"
        rm -f "$CCL" && (set -C; echo "$CCL_LINE" > "$CCL") 2>/dev/null && chmod 644 "$CCL" &&
            echo "Chrome: Java renderers (added to the user's chrome-command-line)"
    else
        echo "Chrome: chrome-command-line already sets $(grep -o -- '--javaless-renderers=[a-z]*' "$CCL" | head -n 1)"
    fi
fi
# return_to_oneui.sh creates data/oneos_rec_stop as its first step (for the
# screen recording) and nothing removes it unless a recording starts; the
# session sampler below stops on it, so clear the last session's.
rm -f "$STAGE/data/oneos_rec_stop"

# Copy inner script and zygote_exec into container data partition. rm the
# destinations first: a guest could have left them as symlinks into host /data,
# and cp -f through such a link would overwrite a host file as root.
# (master_inner.sh: the copy's name up to app 0.3.6, removed with it.)
rm -f "$STAGE/data/guest_start.sh" "$STAGE/data/zygote_exec" "$STAGE/data/master_inner.sh"
cp -f "$STAGE/guest_start.sh" "$STAGE/data/guest_start.sh"
chmod 755 "$STAGE/data/guest_start.sh"
cp -f "$STAGE/zygote_exec" "$STAGE/data/zygote_exec"
chmod 755 "$STAGE/data/zygote_exec"
# The camera worker stand-in the UI activator runs in the guest (0.4.34), in
# the Knox stand-in's dex.
rm -f "$STAGE/data/oneos_edm_stub.dex"
if [ -f "$STAGE/OneOSEdmStub.dex" ] && [ ! -L "$STAGE/OneOSEdmStub.dex" ]; then
    cp -f "$STAGE/OneOSEdmStub.dex" "$STAGE/data/oneos_edm_stub.dex" && chmod 644 "$STAGE/data/oneos_edm_stub.dex"
fi
# ColorOS URCC/UAH bridge (OneOSUrccBridge in OneOSEdmStub.dex): declares and serves
# vendor.oplus.hardware.urcc.IUrcc/default backed by Samsung's ISehHyPer/default HAL
# so ColorOS launch, parallel animation, swipe and scroll boosts drive Exynos clocks/EMS/LPM.
# Declared before guest_start.sh launches guest daemons; return_to_oneui.sh restores VINTF.
# ONEOS_GUEST_URCC_BRIDGE=0 leaves it off (guest_prepare.sh falls back to stubbing the client).
rm -f "$STAGE/urcc_bridge_vintf"
URCC_SVC=vendor.oplus.hardware.urcc.IUrcc/default
URCC_HYPER=vendor.samsung.hardware.hyper.ISehHyPer/default
URCC_WHY=""
URCC_FRAG=$(grep -l -s "vendor.samsung.hardware.hyper" /vendor/etc/vintf/manifest/*.xml | head -n 1)
[ -n "$URCC_FRAG" ] || URCC_FRAG=$(grep -l -s "vendor.samsung.hardware.hyper" /vendor/etc/vintf/manifest.xml)
if [ "${ONEOS_GUEST_URCC_BRIDGE:-1}" != 1 ]; then
    URCC_WHY="off (ONEOS_GUEST_URCC_BRIDGE=$ONEOS_GUEST_URCC_BRIDGE)"
elif [ ! -e "$STAGE/rootfs/system/framework/oplus-services.jar" ] && [ ! -L "$STAGE/rootfs/system/framework/oplus-services.jar" ]; then
    URCC_WHY="not needed (non-ColorOS guest)"
elif [ ! -f "$STAGE/OneOSEdmStub.dex" ] || [ -L "$STAGE/OneOSEdmStub.dex" ]; then
    URCC_WHY="no OneOSEdmStub.dex in the stage"
elif $BB grep -qF "vendor.oplus.hardware.urcc" /vendor/etc/vintf/manifest.xml /vendor/etc/vintf/manifest/*.xml /odm/etc/vintf/manifest.xml /odm/etc/vintf/manifest/*.xml 2>/dev/null; then
    URCC_WHY="not needed (vendor already declares vendor.oplus.hardware.urcc)"
elif [ -z "$URCC_FRAG" ] || [ "$(grep -c '</manifest>' "$URCC_FRAG")" != 1 ]; then
    URCC_WHY="no single-manifest hyper VINTF fragment to piggyback on"
else
    n=0
    while [ $n -lt 15 ] && ! timeout 5 service check "$URCC_HYPER" 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.2; done
    timeout 5 service check "$URCC_HYPER" 2>/dev/null | grep -q ": found" || URCC_WHY="Samsung HyPer HAL ($URCC_HYPER) not registered"
fi
URCC_COPY="$STAGE/oneos_urcc_vintf.xml"
CHARGER_VINTF=0
if [ "${ONEOS_GUEST_CHARGER_BRIDGE:-1}" = 1 ] &&
   ! $BB grep -qF "vendor.oplus.hardware.charger" /vendor/etc/vintf/manifest.xml /vendor/etc/vintf/manifest/*.xml /odm/etc/vintf/manifest.xml /odm/etc/vintf/manifest/*.xml 2>/dev/null; then
    CHARGER_VINTF=1
fi
PERF_VINTF=0
# The guest's oplus-services.jar here, not $GUEST_OPLUS: that is set further down (up to 0.5.73 this test read it
# empty, "[: 1: unexpected operator/operand" in every ColorOS start, and IPerformance was never declared; A26 R3179).
if [ -f "$STAGE/rootfs/system/framework/oplus-services.jar" ] && [ "${ONEOS_GUEST_PERF_STUB:-1}" = 1 ] &&
   ! $BB grep -qF "vendor.oplus.hardware.performance" /vendor/etc/vintf/manifest.xml /vendor/etc/vintf/manifest/*.xml /odm/etc/vintf/manifest.xml /odm/etc/vintf/manifest/*.xml 2>/dev/null; then
    PERF_VINTF=1
fi
if [ -n "$URCC_WHY" ]; then
    echo "URCC bridge: $URCC_WHY"
else
    $BB awk -v add_chg="$CHARGER_VINTF" '/<\/manifest>/ {
        print "    <hal format=\"aidl\">"
        print "        <name>vendor.oplus.hardware.urcc</name>"
        print "        <version>1</version>"
        print "        <fqname>IUrcc/default</fqname>"
        print "    </hal>"
        if (add_chg == 1) {
            print "    <hal format=\"aidl\">"
            print "        <name>vendor.oplus.hardware.charger</name>"
            print "        <version>12</version>"
            print "        <fqname>ICharger/default</fqname>"
            print "    </hal>"
        }
    } { print }' "$URCC_FRAG" > "$URCC_COPY"
    chmod 644 "$URCC_COPY"
    if [ "$PERF_VINTF" = 1 ]; then
        $BB awk '/<\/manifest>/ {
            print "    <hal format=\"aidl\">"
            print "        <name>vendor.oplus.hardware.performance</name>"
            print "        <version>1</version>"
            print "        <fqname>IPerformance/default</fqname>"
            print "    </hal>"
        } { print }' "$URCC_COPY" > "$URCC_COPY.tmp" && mv -f "$URCC_COPY.tmp" "$URCC_COPY" && chmod 644 "$URCC_COPY"
    fi
    chcon u:object_r:vendor_configs_file:s0 "$URCC_COPY" 2>/dev/null || true
    if grep -q "IUrcc/default" "$URCC_COPY" && $BB mount -o bind,ro "$URCC_COPY" "$URCC_FRAG"; then
        echo "$URCC_FRAG" > "$STAGE/urcc_bridge_vintf"
        touch /apex/apex-info-list.xml
        pkill -9 -f "OneOSUrccBridge" 2>/dev/null || true
        rm -f "$STAGE/data/oneos_power_save"
        URCC_APP=/system/bin/app_process64
        [ -x "$URCC_APP" ] || URCC_APP=/system/bin/app_process
        (umask 027; ONEOS_GUEST_CHARGER_BRIDGE="${ONEOS_GUEST_CHARGER_BRIDGE:-1}" CLASSPATH="$STAGE/OneOSEdmStub.dex" $BB nohup "$URCC_APP" /system/bin OneOSUrccBridge "$STAGE/data/oneos_rec_stop" > "$STAGE/urcc_bridge.log" 2>&1 </dev/null &)
        n=0
        while [ $n -lt 60 ] && ! timeout 5 service check "$URCC_SVC" 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.2; done
        if timeout 5 service check "$URCC_SVC" 2>/dev/null | grep -q ": found"; then
            echo "URCC bridge: active (manifest: $URCC_FRAG; charger_vintf=$CHARGER_VINTF; $(head -n 1 "$STAGE/urcc_bridge.log" 2>/dev/null))"
        else
            echo "URCC bridge: $URCC_SVC did not register in 12 s ($(head -n 2 "$STAGE/urcc_bridge.log" 2>/dev/null | tr '\n' ' ')); rolling back manifest"
            pkill -9 -f "OneOSUrccBridge" 2>/dev/null || true
            $BB umount -l "$URCC_FRAG" 2>/dev/null || true
            touch /apex/apex-info-list.xml
            rm -f "$STAGE/urcc_bridge_vintf" "$URCC_COPY"
            [ -f "$STAGE/liboplus-uah-client_patched.so" ] && [ ! -L "$STAGE/liboplus-uah-client_patched.so" ] && \
                $BB mount -o bind,ro "$STAGE/liboplus-uah-client_patched.so" "$STAGE/rootfs/system/system_ext/lib64/liboplus-uah-client.so" 2>/dev/null || true
        fi
    else
        echo "URCC bridge: could not declare IUrcc over $URCC_FRAG; not started"
    fi
fi
# OriginOS touch booster (0.5.77, owner's A36: "we need the cpu or touch booster ColorOS has, for vivo too"): OriginOS
# asks vivo's vendor.vivo.hardware.vperf@1.0::IVPerf and MediaTek's power HAL for its touch, scroll and launch boosts,
# which a Galaxy does not have. OneOSUrccBridge --touch reads the host's touchscreen and asks Samsung's HyPer for the
# tiers ColorOS's URCC gets (finger down / lift: animation, moving: scroll), with the same thermal and screen-off rules.
# Stops on the session's stop flag. ONEOS_GUEST_TOUCH_BOOST=0 leaves it off.
rm -f "$STAGE/touch_boost.log"
rm -f "$STAGE/data/oneos_power_save"
if [ "${ONEOS_GUEST_TOUCH_BOOST:-1}" = 1 ] && [ -f "$STAGE/rootfs/system/framework/vivo-services.jar" ] &&
   [ -f "$STAGE/OneOSEdmStub.dex" ] && [ ! -L "$STAGE/OneOSEdmStub.dex" ] &&
   timeout 5 service check vendor.samsung.hardware.hyper.ISehHyPer/default 2>/dev/null | grep -q ": found"; then
    TB_APP=/system/bin/app_process64
    [ -x "$TB_APP" ] || TB_APP=/system/bin/app_process
    (umask 027; cd / && CLASSPATH="$STAGE/OneOSEdmStub.dex" $BB nohup "$TB_APP" /system/bin OneOSUrccBridge --touch "$STAGE/data/oneos_rec_stop" > "$STAGE/touch_boost.log" 2>&1 &)
    echo "Touch booster: started for OriginOS (Samsung HyPer; log touch_boost.log)"
fi
# The dimension overlay helper the UI activator runs in the guest (0.4.33).
rm -f "$STAGE/data/oneos_overlay_dimen.dex"
if [ -f "$STAGE/OneOSOverlayDimen.dex" ] && [ ! -L "$STAGE/OneOSOverlayDimen.dex" ]; then
    cp -f "$STAGE/OneOSOverlayDimen.dex" "$STAGE/data/oneos_overlay_dimen.dex" && chmod 644 "$STAGE/data/oneos_overlay_dimen.dex"
fi
# Now Playing's injection client (12-06, patches/now-playing): the UI activator runs it in Pixel guests.
rm -f "$STAGE/data/oneos_ambient_trigger.dex"
if [ -f "$STAGE/OneOSAmbientTrigger.dex" ] && [ ! -L "$STAGE/OneOSAmbientTrigger.dex" ]; then
    cp -f "$STAGE/OneOSAmbientTrigger.dex" "$STAGE/data/oneos_ambient_trigger.dex" && chmod 644 "$STAGE/data/oneos_ambient_trigger.dex"
fi
# HyperOS: the launcher for hyos_spawner (guest_start.sh), from its set only.
rm -f "$STAGE/data/socket_exec"
if [ -f "$STAGE/socket_exec" ] && [ ! -L "$STAGE/socket_exec" ]; then
    cp -f "$STAGE/socket_exec" "$STAGE/data/socket_exec" && chmod 755 "$STAGE/data/socket_exec"
fi

# Inbound SMS (0.4.61): Samsung's rild queues new-SMS unsolicited responses
# until its own framework sends FW_READY=1 over HIDL. An AOSP guest's RILJ
# cannot send that vendor configuration, so SecRilProxy keeps the SMS in its
# pending list and the guest never sees UNSOL_RESPONSE_NEW_SMS. NOP the queue
# branch in the vendor library and bind-mount the copy for the session;
# return_to_oneui.sh removes it. A library without the exact sequence is left
# alone, and inbound SMS stays as it was.
if ! /system/bin/sh "$STAGE/libsec-ril-patch.sh" apply; then
    echo "!!! inbound SMS: libsec-ril.so was not patched; the guest will not receive SMS"
fi

# Proximity sensor on devices without IR hardware (Galaxy S24 FE / S24U / A56 / A36 ProToS / TSP Hover Proximity):
# Expose /vendor/lib64/sensors.inputvirtual.so's Hover Proximity sensor (65599, SSENSOR perm)
# as standard android.sensor.proximity (8, 0.0f NEAR for Samsung EARPROXIMITY hover 1..3 including angled ear/cheek contact,
# 5.0f FAR for hover 0, 5..9, SKIP for hover 4 hysteresis and >9, maxRange=5.0f, perm=n/a),
# keep Samsung's native ear_detect_enable,1 (EAR_DETECT_LOW_SENSE_ENABLE) by default so finger taps in the top third
# do not falsely trip proximity without One UI ProToS fusion (opt-in ONEOS_GUEST_PROX_HIGH_SENSE=1 probes mode 3 with
# fallback to mode 1 if the live TSP driver rejects mode 3),
# and restart whichever Sensors Multi-HAL init service is running on this host.
apply_hover_prox_patch() {
    HPROX_LIB=/vendor/lib64/sensors.inputvirtual.so
    HPROX_PATCHED="$STAGE/session/sensors.inputvirtual.session.so"
    HPROX_MARKER="$STAGE/session/prox_patch.active"
    [ -f "$HPROX_LIB" ] || return 0
    [ ! -e /sys/class/sensors/proximity_sensor ] || return 0

    hreadn() {
        "$BB" dd if="$1" bs=1 skip="$2" count="$3" 2>/dev/null | "$BB" od -v -An -tx1 | "$BB" tr -d ' \n'
    }
    if "$BB" grep -Fq " $HPROX_LIB " /proc/1/mountinfo 2>/dev/null; then
        msrc=$("$BB" awk -v mp="$HPROX_LIB" '$5 == mp { print $4; exit }' /proc/1/mountinfo 2>/dev/null)
        case "$msrc" in
            *sensors.inputvirtual.session.so)
                echo "Proximity (Hover -> TYPE_PROXIMITY): already patched for this session"
                return 0 ;;
            *)
                echo "Proximity (Hover -> TYPE_PROXIMITY): $HPROX_LIB mounted from $msrc; left alone"
                return 0 ;;
        esac
    fi
    rm -f "$HPROX_MARKER"

    n_str=$(LC_ALL=C /system/bin/grep -aobF "com.samsung.sensor.hover_proximity" "$HPROX_LIB" 2>/dev/null | "$BB" wc -l)
    [ "$n_str" = 1 ] || { echo "Proximity: hover_proximity string count=$n_str; left alone"; return 1; }
    off_str=$(LC_ALL=C /system/bin/grep -aobF "com.samsung.sensor.hover_proximity" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1)
    [ "$(hreadn "$HPROX_LIB" $((off_str + 34)) 1)" = "00" ] || { echo "Proximity: hover_proximity string missing NUL; left alone"; return 1; }

    n_perm=$(LC_ALL=C /system/bin/grep -aobF "com.samsung.permission.SSENSOR" "$HPROX_LIB" 2>/dev/null | "$BB" wc -l)
    [ "$n_perm" = 1 ] || { echo "Proximity: SSENSOR perm string count=$n_perm; left alone"; return 1; }
    off_perm=$(LC_ALL=C /system/bin/grep -aobF "com.samsung.permission.SSENSOR" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1)
    [ "$(hreadn "$HPROX_LIB" $((off_perm + 30)) 1)" = "00" ] || { echo "Proximity: SSENSOR perm missing NUL; left alone"; return 1; }

    rng_pat=$("$BB" printf '\020\101')
    off_rng=""; m_rng=0
    for c in $(LC_ALL=C /system/bin/grep -aobF "$rng_pat" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1); do
        case "$c" in ''|*[!0-9]*) continue ;; esac
        [ "$c" -ge 2 ] || continue
        cand=$((c - 2))
        if [ "$(hreadn "$HPROX_LIB" "$cand" 8)" = "000010410000803f" ]; then
            off_rng=$cand; m_rng=$((m_rng + 1))
        fi
    done
    [ "$m_rng" = 1 ] || { echo "Proximity: (9.0f,1.0f) range pair count=$m_rng; left alone"; return 1; }

    # Mask PC-relative linker immediates (adrp/adr x1, add x1 #imm12, adrp/adr x2, add x2 #imm12, bl)
    # so builds with different .rodata/.text/.plt offsets (e.g. One UI 9.0 Galaxy A56) still match strictly.
    ctor_pat=$("$BB" printf '\344\007\200\122\345\003')
    off_ctor=""; m_ctor=0
    for c in $(LC_ALL=C /system/bin/grep -aobF "$ctor_pat" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1); do
        case "$c" in ''|*[!0-9]*) continue ;; esac
        case "$(hreadn "$HPROX_LIB" "$c" 52)" in
            e4078052e50302aae303012a[02468ace]1????[13579bdf]021?[048c][0-3]?91[02468ace]2????[13579bdf]042?[048c][0-3]?912400a07226008052f4078052f30300aa3400a072??????9[4-7])
                off_ctor=$c; m_ctor=$((m_ctor + 1)) ;;
        esac
    done
    if [ "$m_ctor" != 1 ]; then
        hsz=$("$BB" wc -c < "$HPROX_LIB" 2>/dev/null | "$BB" tr -d ' ')
        echo "Proximity: HoverProximitySensor ctor count=$m_ctor (size=${hsz:-?}); left alone"
        _dn=0
        for c in $(LC_ALL=C /system/bin/grep -aobF "$("$BB" printf '\240\162')" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1); do
            case "$c" in ''|*[!0-9]*) continue ;; esac
            [ "$c" -ge 30 ] || continue
            case "$(hreadn "$HPROX_LIB" $((c - 2)) 4)" in
                ??00a072)
                    echo "Proximity diag: movk w*,#1<<16 at $((c - 2)): $(hreadn "$HPROX_LIB" $((c - 30)) 52)"
                    _dn=$((_dn + 1)); [ "$_dn" -ge 4 ] && break ;;
            esac
        done
        return 1
    fi

    hwrite_hex() { # <file> <seek> <lowercase hex>
        _ho=$("$BB" awk -v h="$3" 'BEGIN {
            s = "0123456789abcdef"; n = length(h); o = ""
            for (i = 1; i <= n; i += 2) {
                v = (index(s, substr(h, i, 1)) - 1) * 16 + (index(s, substr(h, i + 1, 1)) - 1)
                o = o sprintf("\\%03o", v)
            }
            printf "%s", o
        }')
        [ -n "$_ho" ] && "$BB" printf "$_ho" | "$BB" dd of="$1" bs=1 seek="$2" conv=notrunc 2>/dev/null
    }
    a64_b_hex() { # <signed delta bytes, multiple of 4>
        _w=$(( 0x14000000 | (($1 / 4) & 0x03ffffff) ))
        "$BB" printf '%02x%02x%02x%02x' $((_w & 255)) $(((_w >> 8) & 255)) $(((_w >> 16) & 255)) $(((_w >> 24) & 255))
    }

    hsz=$("$BB" wc -c < "$HPROX_LIB" 2>/dev/null | "$BB" tr -d ' ')
    read_pat=$("$BB" printf '\011\045\100\171\077\371')
    off_read=""; read_gt_rel=""; read_cave=""; read_strb=""; m_read=0
    for c in $(LC_ALL=C /system/bin/grep -aobF "$read_pat" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1); do
        case "$c" in ''|*[!0-9]*) continue ;; esac
        [ "$((c % 4))" = 0 ] || continue
        h48=$(hreadn "$HPROX_LIB" "$c" 48)
        case "$h48" in
            092540793ff9007161feff54041540b99f240071????????29008052????????001540bd00d8215e602a00bdeaffff17) ;;
            *) continue ;;
        esac
        # Decode forward b.gt target (off_gt = c + 20 + imm19*4) and validate the cold
        # if (val > 9) ALOG block + original strb w9, [...] instruction (handles both
        # S24 FE's +136 / strb [x28] and A56's +256 / strb [x19, x28] layouts safely).
        _ws=$(( ((c > 512 ? c - 512 : 0) / 4) * 4 ))
        _we=$(( c + 4608 ))
        case "$hsz" in ''|*[!0-9]*) ;; *) [ "$_we" -le "$hsz" ] || _we=$hsz ;; esac
        _we=$(( (_we / 4) * 4 ))
        [ "$_we" -gt $((c + 64)) ] || continue
        _res=$({ hreadn "$HPROX_LIB" "$_ws" $((_we - _ws)); printf '\n'; } | "$BB" awk -v c="$c" -v ws="$_ws" '
            function hb(s, p) {
                return (index("0123456789abcdef", substr(s, p, 1)) - 1) * 16 + (index("0123456789abcdef", substr(s, p + 1, 1)) - 1)
            }
            function u32(s, off,   p) {
                p = (off - ws) * 2 + 1
                if (p < 1 || p + 7 > len) return -1
                return hb(s, p) + hb(s, p + 2) * 256 + hb(s, p + 4) * 65536 + hb(s, p + 6) * 16777216
            }
            function is_br(w) { return int(w / 67108864) % 8 == 5 }
            function is_b(w) { return int(w / 67108864) == 5 }
            function is_bl(w) { return int(w / 67108864) == 37 }
            function b_tgt(pc, w,   imm) {
                imm = w % 67108864
                if (imm >= 33554432) imm -= 67108864
                return pc + imm * 4
            }
            function i19_tgt(pc, w,   imm) {
                imm = int(w / 32) % 524288
                if (imm >= 262144) imm -= 524288
                return pc + imm * 4
            }
            function i14_tgt(pc, w,   imm) {
                imm = int(w / 32) % 16384
                if (imm >= 8192) imm -= 16384
                return pc + imm * 4
            }
            function is_strb_w9(w,   rn, rm) {
                if ((w % 32) != 9) return 0
                rn = int(w / 32) % 32
                if (rn == 9) return 0
                if (int(w / 4194304) == 228) return 1
                if (int(w / 2097152) == 449 && (int(w / 1024) % 4) == 2) {
                    rm = int(w / 65536) % 32
                    return (rm != 9)
                }
                if (int(w / 2097152) == 448 && (int(w / 1024) % 4) == 0) return 1
                return 0
            }
            function is_log_tail(s, pc, cont,   j, w, wn) {
                for (j = 0; j <= 6; j++) {
                    w = u32(s, pc + j * 4)
                    if (w < 0) return 0
                    if (is_bl(w)) {
                        wn = u32(s, pc + j * 4 + 4)
                        return (wn >= 0 && is_b(wn) && b_tgt(pc + j * 4 + 4, wn) == cont)
                    }
                    if (is_br(w)) return 0
                }
                return 0
            }
            {
                s = $0; len = length(s)
                wbgt = u32(s, c + 20)
                if (wbgt < 0 || int(wbgt / 16777216) != 84 || (wbgt % 32) != 12) exit 0
                imm19 = int(wbgt / 32) % 524288
                if (imm19 < 12 || imm19 > 1024) exit 0
                gt_rel = 20 + imm19 * 4
                off_gt = c + gt_rel
                wstrb = u32(s, c + 28)
                if (wstrb < 0 || !is_strb_w9(wstrb)) exit 0
                strb_hex = substr(s, (c + 28 - ws) * 2 + 1, 8)
                cont = c - 44
                cave = 0
                for (i = 0; i <= 15; i++) {
                    pc = off_gt + i * 4
                    w = u32(s, pc)
                    if (w < 0) break
                    if (is_bl(w)) {
                        wn = u32(s, pc + 4)
                        if (wn >= 0 && is_b(wn) && b_tgt(pc + 4, wn) == cont) cave = (i + 2) * 4
                        break
                    }
                    if (is_b(w)) {
                        if (is_log_tail(s, b_tgt(pc, w), cont)) cave = (i + 1) * 4
                        break
                    }
                    if (is_br(w)) break
                }
                if (cave < 12) exit 0
                wend = ws + int(len / 2)
                for (pc = ws; pc + 4 <= wend; pc += 4) {
                    if (pc == c + 20) continue
                    w = u32(s, pc)
                    if (w < 0) continue
                    tgt = -1
                    if (is_b(w) || is_bl(w)) {
                        tgt = b_tgt(pc, w)
                    } else {
                        b3 = int(w / 16777216)
                        if (b3 == 84 && int(w / 16) % 2 == 0) tgt = i19_tgt(pc, w)
                        else if (b3 == 52 || b3 == 53 || b3 == 180 || b3 == 181) tgt = i19_tgt(pc, w)
                        else if (b3 == 54 || b3 == 55 || b3 == 182 || b3 == 183) tgt = i14_tgt(pc, w)
                    }
                    if (tgt >= off_gt && tgt < off_gt + cave) {
                        cave = tgt - off_gt
                        if (cave < 12) break
                    }
                }
                if (cave >= 12) printf "%d %d %s\n", gt_rel, cave, strb_hex
            }
        ')
        if [ -n "$_res" ]; then
            read_gt_rel=${_res%% *}
            _r2=${_res#* }
            read_cave=${_r2%% *}
            read_strb=${_r2#* }
            off_read=$c
            m_read=$((m_read + 1))
        fi
    done
    if [ "$m_read" != 1 ]; then
        echo "Proximity: HoverProximitySensor readEvents count=$m_read (size=${hsz:-?}); left alone"
        _dn=0
        for c in $(LC_ALL=C /system/bin/grep -aobF "$("$BB" printf '\045\100\171')" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1); do
            case "$c" in ''|*[!0-9]*) continue ;; esac
            [ "$c" -ge 1 ] || continue
            case "$(hreadn "$HPROX_LIB" $((c + 3)) 4)" in
                [13579bdf]ff[89ab]0071)
                    _dh=$(hreadn "$HPROX_LIB" $((c - 1)) 48)
                    _dg=""
                    _bgt_h=$(hreadn "$HPROX_LIB" $((c + 19)) 4)
                    case "$_bgt_h" in
                        ?[cC]????54)
                            _dgt=$("$BB" awk -v h="$_bgt_h" 'BEGIN { s="0123456789abcdef"; w=(index(s,substr(h,1,1))-1)*16+(index(s,substr(h,2,1))-1)+((index(s,substr(h,3,1))-1)*16+(index(s,substr(h,4,1))-1))*256+((index(s,substr(h,5,1))-1)*16+(index(s,substr(h,6,1))-1))*65536; imm=int(w/32)%524288; if (imm<262144) print 20+imm*4 }')
                            [ -n "$_dgt" ] && _dg=" gt+$_dgt=$(hreadn "$HPROX_LIB" $((c - 1 + _dgt)) 48)" ;;
                    esac
                    echo "Proximity diag: cmp #62 at $((c - 1)): head=$_dh tail=$(hreadn "$HPROX_LIB" $((c + 135)) 24)$_dg"
                    _dn=$((_dn + 1)); [ "$_dn" -ge 4 ] && break ;;
            esac
        done
        return 1
    fi

    off_ede=""
    n_ede=$(LC_ALL=C /system/bin/grep -aobF "ear_detect_enable,1" "$HPROX_LIB" 2>/dev/null | "$BB" wc -l)
    if [ "$n_ede" = 1 ]; then
        cand_ede=$(LC_ALL=C /system/bin/grep -aobF "ear_detect_enable,1" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1)
        if [ "$(hreadn "$HPROX_LIB" $((cand_ede + 19)) 1)" = "00" ]; then
            off_ede=$cand_ede
        fi
    fi

    off_act=""
    act_pat=$("$BB" printf '\141\042\004\221\340\003\023\252\342\003\025\052')
    m_act=0
    for c in $(LC_ALL=C /system/bin/grep -aobF "$act_pat" "$HPROX_LIB" 2>/dev/null | "$BB" cut -d: -f1); do
        case "$c" in ''|*[!0-9]*) continue ;; esac
        if [ "$(hreadn "$HPROX_LIB" "$c" 24)" = "61220491e00313aae203152af44f42a9f50b40f9fd7bc3a8" ]; then
            off_act=$c; m_act=$((m_act + 1))
        fi
    done
    [ "$m_act" = 1 ] || off_act=""

    # Keep Samsung's native ear_detect_enable,1 (EAR_DETECT_LOW_SENSE_ENABLE) by default.
    # High-sense mode 3 (EAR_DETECT_HIGH_SENSE_ENABLE) causes false NEAR triggers on normal finger taps
    # in the top third of the screen when exposed directly without One UI's ProToS fusion.
    # Only probe/upgrade to mode 3 when explicitly opted in via ONEOS_GUEST_PROX_HIGH_SENSE=1.
    use_mode3=0
    if [ "${ONEOS_GUEST_PROX_HIGH_SENSE:-0}" = 1 ]; then
        tsp_cmd=""
        if [ -w /sys/class/sec/tsp/cmd ]; then
            tsp_cmd=/sys/class/sec/tsp
        elif [ -w /sys/class/sec/tsp1/cmd ]; then
            tsp_cmd=/sys/class/sec/tsp1
        fi
        if [ -n "$tsp_cmd" ] && [ -r "$tsp_cmd/cmd_result" ]; then
            ede_st=""; ede_res=""
            if echo "ear_detect_enable,3" > "$tsp_cmd/cmd" 2>/dev/null; then
                if [ -r "$tsp_cmd/cmd_status" ]; then
                    _pi=0
                    while [ "$_pi" -lt 10 ]; do
                        _st=$(cat "$tsp_cmd/cmd_status" 2>/dev/null | "$BB" tr -d '\r\n')
                        case "$_st" in
                            RUNNING) "$BB" usleep 50000 2>/dev/null || sleep 0.05 ;;
                            WAITING) [ "$_pi" -eq 0 ] && { "$BB" usleep 50000 2>/dev/null || sleep 0.05; } || break ;;
                            *) break ;;
                        esac
                        _pi=$((_pi + 1))
                    done
                else
                    "$BB" usleep 50000 2>/dev/null || sleep 0.05
                fi
                ede_st=$(cat "$tsp_cmd/cmd_status" 2>/dev/null | "$BB" tr -d '\r\n')
                ede_res=$(cat "$tsp_cmd/cmd_result" 2>/dev/null | "$BB" tr -d '\r\n')
                case "$ede_res" in
                    *ear_detect_enable*:OK|*ear_detect_enable*:OK[!A-Za-z]*)
                        case "$ede_st" in ''|OK|WAITING) use_mode3=1 ;; esac ;;
                    OK)
                        case "$ede_st" in ''|OK) use_mode3=1 ;; esac ;;
                esac
            fi
            echo "Proximity: TSP $tsp_cmd/cmd ear_detect_enable,3 probe -> status='${ede_st:-?}' result='${ede_res:-?}' (use_mode3=$use_mode3)"
            if [ "$use_mode3" = 0 ]; then
                ede1_st=""; ede1_res=""
                if echo "ear_detect_enable,1" > "$tsp_cmd/cmd" 2>/dev/null; then
                    if [ -r "$tsp_cmd/cmd_status" ]; then
                        _pi=0
                        while [ "$_pi" -lt 10 ]; do
                            _st=$(cat "$tsp_cmd/cmd_status" 2>/dev/null | "$BB" tr -d '\r\n')
                            case "$_st" in
                                RUNNING) "$BB" usleep 50000 2>/dev/null || sleep 0.05 ;;
                                WAITING) [ "$_pi" -eq 0 ] && { "$BB" usleep 50000 2>/dev/null || sleep 0.05; } || break ;;
                                *) break ;;
                            esac
                            _pi=$((_pi + 1))
                        done
                    else
                        "$BB" usleep 50000 2>/dev/null || sleep 0.05
                    fi
                    ede1_st=$(cat "$tsp_cmd/cmd_status" 2>/dev/null | "$BB" tr -d '\r\n')
                    ede1_res=$(cat "$tsp_cmd/cmd_result" 2>/dev/null | "$BB" tr -d '\r\n')
                fi
                echo "Proximity: TSP $tsp_cmd/cmd ear_detect_enable,1 fallback probe -> status='${ede1_st:-?}' result='${ede1_res:-?}'"
            fi
            echo "ear_detect_enable,0" > "$tsp_cmd/cmd" 2>/dev/null || true
            if [ -r "$tsp_cmd/cmd_status" ]; then
                _pi=0
                while [ "$_pi" -lt 5 ]; do
                    _st=$(cat "$tsp_cmd/cmd_status" 2>/dev/null | "$BB" tr -d '\r\n')
                    case "$_st" in
                        RUNNING) "$BB" usleep 20000 2>/dev/null || sleep 0.02 ;;
                        WAITING) [ "$_pi" -eq 0 ] && { "$BB" usleep 20000 2>/dev/null || sleep 0.02; } || break ;;
                        *) break ;;
                    esac
                    _pi=$((_pi + 1))
                done
            fi
        elif [ -w /sys/class/sec/tsp/ear_detect_enable ]; then
            ede_val=""
            if echo "3" > /sys/class/sec/tsp/ear_detect_enable 2>/dev/null; then
                if [ -r /sys/class/sec/tsp/ear_detect_enable ]; then
                    ede_val=$(cat /sys/class/sec/tsp/ear_detect_enable 2>/dev/null | "$BB" tr -d ' \r\n')
                    [ "$ede_val" = 3 ] && use_mode3=1
                else
                    use_mode3=1
                fi
                echo "0" > /sys/class/sec/tsp/ear_detect_enable 2>/dev/null || true
            fi
            echo "Proximity: TSP ear_detect_enable node probe -> val='${ede_val:-err}' (use_mode3=$use_mode3)"
        fi
    fi

    # Build dynamic head (28 bytes at off_read+20) and cave (20 or 12 bytes at off_read+read_gt_rel),
    # preserving the binary's own strb w9,[...] instruction and adjusting branches to read_gt_rel.
    off_gt=$((off_read + read_gt_rel))
    b_to_gt=$(a64_b_hex $((read_gt_rel - 44)))
    if [ "$read_cave" -ge 20 ]; then
        # Full Schmitt-trigger hysteresis: 1..3->0.0f, 4->SKIP, 0&5..9->5.0f, >9->SKIP (20B cave).
        b_back=$(a64_b_hex $((-60 - read_gt_rel)))
        exp_head="08feff549f100071c0fdff54890400513f0900710914a852${b_to_gt}"
        exp_cave="e993891a692a00b929008052${read_strb}${b_back}"
        cave_len=20
    else
        # Compact threshold fallback for tail-merged 12..16B log caves: 1..3->0.0f, 0&4..9->5.0f, >9->SKIP.
        b_back=$(a64_b_hex $((-52 - read_gt_rel)))
        exp_head="08feff54890400513f0900710914a852e993891a692a00b9${b_to_gt}"
        exp_cave="29008052${read_strb}${b_back}"
        cave_len=12
    fi

    "$BB" mkdir -p "$STAGE/session" || return 1
    rm -f "$HPROX_PATCHED"
    "$BB" cp -f "$HPROX_LIB" "$HPROX_PATCHED" || return 1

    "$BB" printf 'android.sensor.proximity\000\000\000\000\000\000\000\000\000\000\000' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek="$off_str" conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    "$BB" printf '\000' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek="$off_perm" conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    "$BB" printf '\000\000\240\100\000\000\240\100' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek="$off_rng" conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    "$BB" printf '\004\001\200\122' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek="$off_ctor" conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    "$BB" printf '\037\040\003\325' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek=$((off_ctor + 28)) conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    "$BB" printf '\024\001\200\122' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek=$((off_ctor + 36)) conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    "$BB" printf '\037\040\003\325' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek=$((off_ctor + 44)) conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
    hwrite_hex "$HPROX_PATCHED" $((off_read + 20)) "$exp_head" || { rm -f "$HPROX_PATCHED"; return 1; }
    hwrite_hex "$HPROX_PATCHED" "$off_gt" "$exp_cave" || { rm -f "$HPROX_PATCHED"; return 1; }
    if [ "$use_mode3" = 1 ]; then
        if [ -n "$off_ede" ]; then
            "$BB" printf '3' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek=$((off_ede + 18)) conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
        fi
        if [ -n "$off_act" ]; then
            "$BB" printf '\242\006\025\052' | "$BB" dd of="$HPROX_PATCHED" bs=1 seek=$((off_act + 8)) conv=notrunc 2>/dev/null || { rm -f "$HPROX_PATCHED"; return 1; }
        fi
    fi

    if [ "$(hreadn "$HPROX_PATCHED" "$off_str" 25)" != "616e64726f69642e73656e736f722e70726f78696d69747900" ] ||
       [ "$(hreadn "$HPROX_PATCHED" "$off_ctor" 4)" != "04018052" ] ||
       [ "$(hreadn "$HPROX_PATCHED" $((off_read + 20)) 28)" != "$exp_head" ] ||
       [ "$(hreadn "$HPROX_PATCHED" "$off_gt" "$cave_len")" != "$exp_cave" ] ||
       { [ "$use_mode3" = 1 ] && [ -n "$off_ede" ] && [ "$(hreadn "$HPROX_PATCHED" "$off_ede" 20)" != "6561725f6465746563745f656e61626c652c3300" ]; } ||
       { [ "$use_mode3" = 1 ] && [ -n "$off_act" ] && [ "$(hreadn "$HPROX_PATCHED" $((off_act + 8)) 4)" != "a206152a" ]; }; then
        echo "Proximity: patched verification mismatch; left alone"
        rm -f "$HPROX_PATCHED"
        return 1
    fi

    chmod 644 "$HPROX_PATCHED"
    "$BB" chcon u:object_r:vendor_file:s0 "$HPROX_PATCHED" 2>/dev/null || true
    "$BB" mount --bind "$HPROX_PATCHED" "$HPROX_LIB" || { rm -f "$HPROX_PATCHED"; return 1; }
    if ! "$BB" grep -Fq " $HPROX_LIB " /proc/1/mountinfo 2>/dev/null; then
        "$BB" umount "$HPROX_LIB" 2>/dev/null
        rm -f "$HPROX_PATCHED"
        return 1
    fi
    printf 'session %s %s %s %s %s\n' "$off_ctor" "$off_read" "$off_gt" "$cave_len" "$use_mode3" > "$HPROX_MARKER"
    chmod 600 "$HPROX_MARKER"
    mkdir -p "$STAGE/data"
    printf '%s\n' "$([ "$use_mode3" = 1 ] && echo 3 || echo 1)" > "$STAGE/data/oneos_prox_ed_mode" &&
        chmod 644 "$STAGE/data/oneos_prox_ed_mode"
    SENSORS_HAL_RESTART=1
    echo "Proximity (Hover -> TYPE_PROXIMITY): patched $HPROX_LIB for this session (readEvents+$read_gt_rel cave=${cave_len}B strb=$read_strb ear_detect mode $([ "$use_mode3" = 1 ] && echo 3 || echo 1))"
}

# Unblock Samsung Camera HAL (UID 1047) access to vendor VDIS Gyroscope, SuperSteady Gyroscope
# (com.samsung.permission.SSENSOR), and Rear ALS (com.samsung.permission.HRM_EXT) in non-OneUI guests
# by zeroing byte 0 of those NUL-terminated permission strings in vendor sensor subHALs for the session.
apply_cam_sensors_patch() {
    [ "${ONEOS_GUEST_CAM_SENSORS:-$SENS_DEF}" = 1 ] || return 0
    ! grep -q '^ro.build.version.oneui=' "$STAGE/rootfs/system/build.prop" 2>/dev/null || return 0

    CS_LIST="$STAGE/session/cam_sensors_patch.list"
    "$BB" awk '$5 ~ /^\/vendor\/lib64\// && $5 != "/vendor/lib64/sensors.inputvirtual.so" && $4 ~ /\.session\.so$/ { f = 1 } END { exit !f }' /proc/1/mountinfo 2>/dev/null || rm -f "$CS_LIST"

    CS_CANDS=""
    cs_add_cand() {
        case " $CS_CANDS " in *" $1 "*) ;; *) CS_CANDS="${CS_CANDS:+$CS_CANDS }$1" ;; esac
    }
    if [ -f /vendor/etc/sensors/hals.conf ]; then
        while IFS= read -r line || [ -n "$line" ]; do
            line=$(printf '%s' "$line" | "$BB" tr -d '\r')
            line=${line%%#*}
            line=$(printf '%s' "$line" | "$BB" awk '{$1=$1;print}')
            [ -n "$line" ] || continue
            case "$line" in
                */*) cs_add_cand "$line" ;;
                *)   cs_add_cand "/vendor/lib64/$line" ;;
            esac
        done < /vendor/etc/sensors/hals.conf
    fi
    for lib in /vendor/lib64/sensors.*.so; do
        cs_add_cand "$lib"
    done

    cs_readn() {
        "$BB" dd if="$1" bs=1 skip="$2" count="$3" 2>/dev/null | "$BB" od -An -tx1 | "$BB" tr -d ' \n'
    }

    for LIB in $CS_CANDS; do
        [ -L "$LIB" ] && continue
        [ -f "$LIB" ] || continue
        [ "$LIB" = "/vendor/lib64/sensors.inputvirtual.so" ] && continue

        offs=""
        for perm in "com.samsung.permission.SSENSOR" "com.samsung.permission.HRM_EXT"; do
            for off in $(LC_ALL=C /system/bin/grep -aobF "$perm" "$LIB" 2>/dev/null | "$BB" cut -d: -f1); do
                case "$off" in ''|*[!0-9]*) continue ;; esac
                if [ "$(cs_readn "$LIB" "$off" 2)" = "636f" ] && [ "$(cs_readn "$LIB" $((off + 30)) 1)" = "00" ]; then
                    case " $offs " in *" $off "*) ;; *) offs="${offs:+$offs }$off" ;; esac
                fi
            done
        done
        [ -n "$offs" ] || continue

        if "$BB" grep -Fq " $LIB " /proc/1/mountinfo 2>/dev/null; then
            msrc=$("$BB" awk -v mp="$LIB" '$5 == mp { print $4; exit }' /proc/1/mountinfo 2>/dev/null)
            case "$msrc" in
                *.session.so)
                    echo "Camera sensors (VDIS/ALS): $LIB already patched for this session"
                    continue ;;
                *)
                    echo "Camera sensors (VDIS/ALS): $LIB mounted from $msrc; left alone"
                    continue ;;
            esac
        fi

        PATCHED="$STAGE/session/${LIB##*/}.session.so"
        "$BB" mkdir -p "$STAGE/session" || return 0
        rm -f "$PATCHED"
        "$BB" cp -f "$LIB" "$PATCHED" || continue

        w_ok=1
        for off in $offs; do
            if ! "$BB" printf '\000' | "$BB" dd of="$PATCHED" bs=1 seek="$off" conv=notrunc 2>/dev/null; then
                w_ok=0
                break
            fi
        done
        if [ "$w_ok" != 1 ]; then
            rm -f "$PATCHED"
            continue
        fi

        v_ok=1
        n_patched=0
        for off in $offs; do
            if [ "$(cs_readn "$PATCHED" "$off" 2)" != "006f" ] || [ "$(cs_readn "$PATCHED" $((off + 30)) 1)" != "00" ]; then
                v_ok=0
                break
            fi
            n_patched=$((n_patched + 1))
        done
        if [ "$v_ok" != 1 ] || [ "$n_patched" -eq 0 ]; then
            echo "Camera sensors (VDIS/ALS): patched verification mismatch for $LIB; left alone"
            rm -f "$PATCHED"
            continue
        fi

        chmod 644 "$PATCHED"
        "$BB" chcon u:object_r:vendor_file:s0 "$PATCHED" 2>/dev/null || true
        if ! "$BB" mount --bind "$PATCHED" "$LIB"; then
            rm -f "$PATCHED"
            continue
        fi
        if ! "$BB" grep -Fq " $LIB " /proc/1/mountinfo 2>/dev/null; then
            "$BB" umount "$LIB" 2>/dev/null
            rm -f "$PATCHED"
            continue
        fi

        printf '%s %s\n' "$LIB" "$PATCHED" >> "$CS_LIST"
        chmod 600 "$CS_LIST"
        SENSORS_HAL_RESTART=1
        echo "Camera sensors (VDIS/ALS): patched $LIB ($n_patched permission string(s) cleared for this session)"
    done
    return 0
}

SENSORS_HAL_RESTART=0
# Both patches bind modified copies of One UI's own vendor sensor libraries and restart its sensors HAL:
# only on the phone they were made and tested on (Galaxy S24 FE, SM-S721*, pull request #355) and never for
# a One UI guest. ONEOS_GUEST_HOVER_PROX=1 / ONEOS_GUEST_CAM_SENSORS=1 force them elsewhere for testing.
SENS_DEF=0
case "$(getprop ro.product.model)" in SM-S721*) SENS_DEF=1 ;; esac
grep -q '^ro.build.version.oneui=' "$STAGE/rootfs/system/build.prop" 2>/dev/null && SENS_DEF=0
# Hover proximity on all Samsung devices without physical IR proximity (S24 FE SM-S721*, S24 Ultra SM-S928*,
# Galaxy A56 SM-A566*, A55/A36/A35/S25 FE, etc.): apply_hover_prox_patch verifies every byte of
# /vendor/lib64/sensors.inputvirtual.so before touching it, and never runs on a One UI guest.
PROX_DEF=1
grep -q '^ro.build.version.oneui=' "$STAGE/rootfs/system/build.prop" 2>/dev/null && PROX_DEF=0
if [ "${ONEOS_GUEST_HOVER_PROX:-$PROX_DEF}" = 1 ]; then
    if [ -e /sys/class/sensors/proximity_sensor ]; then
        echo "Proximity (Hover -> TYPE_PROXIMITY): skipped (/sys/class/sensors/proximity_sensor exists)"
    elif [ ! -f /vendor/lib64/sensors.inputvirtual.so ]; then
        echo "Proximity (Hover -> TYPE_PROXIMITY): skipped (/vendor/lib64/sensors.inputvirtual.so missing)"
    else
        apply_hover_prox_patch || echo "!!! Proximity: Hover Proximity patch was not applied; calls may keep screen on"
    fi
fi
if [ "${ONEOS_GUEST_CAM_SENSORS:-$SENS_DEF}" = 1 ] && ! grep -q '^ro.build.version.oneui=' "$STAGE/rootfs/system/build.prop" 2>/dev/null; then
    apply_cam_sensors_patch || true
fi
if [ "$SENSORS_HAL_RESTART" = 1 ]; then
    SENSORS_SVC=""
    for _ss in vendor.sensors-hal-multihal vendor.sensors-hal-2-1-multihal vendor.sensors-hal-2-0-multihal vendor.sensors-multihal android.hardware.sensors-service.samsung-multihal android.hardware.sensors-service.multihal; do
        [ -n "$(getprop "init.svc.$_ss")" ] && { SENSORS_SVC=$_ss; break; }
    done
    [ -n "$SENSORS_SVC" ] || SENSORS_SVC=$(getprop | "$BB" sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | "$BB" grep -m1 -E 'sensors.*multihal')
    [ -n "$SENSORS_SVC" ] || SENSORS_SVC=$(getprop | "$BB" sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | "$BB" grep -m1 -E 'sensors-hal|hardware\.sensors')
    if [ -n "$SENSORS_SVC" ]; then
        /system/bin/setprop ctl.restart "$SENSORS_SVC" 2>/dev/null || true
        echo "Sensors HAL: $SENSORS_SVC restarted for session sensor patches"
    else
        echo "!!! Sensors HAL: no running sensors HAL init service found to restart for session sensor patches"
    fi
fi

if [ "${ONEOS_GUEST_EXYNOS_PERF:-1}" = 1 ]; then
    EP_BOOT=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
    if [ ! -f "$STAGE/exynos_perf.boot" ] || [ "$(cat "$STAGE/exynos_perf.boot" 2>/dev/null)" != "$EP_BOOT" ]; then
        rm -f "$STAGE/exynos_perf.before" "$STAGE/exynos_perf.boot"
    fi
    rm -f "$STAGE/qti_gpu_floor"
    EP_TAB=$(printf '\t')
    EP_LOG=""
    ep_trim() { printf '%s' "$1" | sed 's/[[:space:]]*$//'; }
    ep_apply() {
        ep_f=$1; ep_v=$2; ep_cur=$(ep_trim "$3")
        [ -n "$ep_cur" ] || return 1
        if echo "$ep_v" > "$ep_f" 2>/dev/null; then
            grep -qF "${ep_f}${EP_TAB}" "$STAGE/exynos_perf.before" 2>/dev/null ||
                printf '%s\t%s\n' "$ep_f" "$ep_cur" >> "$STAGE/exynos_perf.before"
            EP_LOG="$EP_LOG ${ep_f##*/}=$ep_cur->$ep_v"
        fi
    }
    if [ ! -e /vendor/lib64/egl/libGLES_mali.so ] && [ ! -e /sys/class/kgsl/kgsl-3d0/gpu_model ] && [ -w /sys/kernel/gpu/gpu_governor ]; then
        cur_gov=$(ep_trim "$(cat /sys/kernel/gpu/gpu_governor 2>/dev/null)")
        if [ "$cur_gov" = conservative ]; then
            case " $(cat /sys/kernel/gpu/gpu_available_governor 2>/dev/null) " in
                *" interactive "*) ep_apply /sys/kernel/gpu/gpu_governor interactive "$cur_gov" ;;
            esac
        fi
        for sgpu_if in /sys/devices/platform/*.sgpu/devfreq/*.sgpu/interface; do
            [ -d "$sgpu_if" ] || continue
            if [ -w "$sgpu_if/downstay_times" ]; then
                cur_ds=$(ep_trim "$(cat "$sgpu_if/downstay_times" 2>/dev/null)")
                [ "$cur_ds" = "8 450000:32" ] && ep_apply "$sgpu_if/downstay_times" "12 450000:32" "$cur_ds"
            fi
            if [ -w "$sgpu_if/max_thresholds" ]; then
                cur_mx=$(ep_trim "$(cat "$sgpu_if/max_thresholds" 2>/dev/null)")
                [ "$cur_mx" = "75 315000:80 500000:85 900000:95" ] && ep_apply "$sgpu_if/max_thresholds" "65 315000:72 500000:80 900000:90" "$cur_mx"
            fi
            if [ -w "$sgpu_if/min_thresholds" ]; then
                cur_mn=$(ep_trim "$(cat "$sgpu_if/min_thresholds" 2>/dev/null)")
                [ "$cur_mn" = "0 315000:60 400000:65 900000:78" ] && ep_apply "$sgpu_if/min_thresholds" "0 315000:52 400000:58 900000:72" "$cur_mn"
            fi
            break
        done
    fi
    # 0.5.62 (owner, A36 ColorOS: "take everything from the PR and make it work in qualcomm"): the Adreno
    # counterpart of the sgpu thresholds above. Between touches msm-adreno-tz dropped the A36's GPU to 295-345 MHz
    # under ColorOS's blur-heavy UI; the devfreq floor keeps it at the first step at or above 500 MHz. HyPer (fed
    # by the URCC bridge) moves min_pwrlevel and the top-app uclamp on every boost and release, so those would not
    # hold (A36 12-07: min_pwrlevel 8->5->0->8 within seconds); devfreq/min_freq is left alone by it and held.
    # Kept in the steady state, restored at return. ONEOS_GUEST_QTI_GPU_FLOOR=0: off; =<MHz> another floor.
    QG=/sys/class/kgsl/kgsl-3d0
    if [ "${ONEOS_GUEST_QTI_GPU_FLOOR:-500}" != 0 ] && [ -w "$QG/devfreq/min_freq" ] && [ -r "$QG/devfreq/available_frequencies" ]; then
        qg_want=$(( ${ONEOS_GUEST_QTI_GPU_FLOOR:-500} * 1000000 ))
        qg_f=""
        for qg_a in $(cat "$QG/devfreq/available_frequencies" 2>/dev/null); do
            case "$qg_a" in ''|*[!0-9]*) continue ;; esac
            [ "$qg_a" -ge "$qg_want" ] && { [ -z "$qg_f" ] || [ "$qg_a" -lt "$qg_f" ]; } && qg_f=$qg_a
        done
        cur_mf=$(ep_trim "$(cat "$QG/devfreq/min_freq" 2>/dev/null)")
        case "$qg_f:$cur_mf" in
            *[!0-9:]*|:*|*:) ;;
            # A soft reboot of the guest puts min_freq back to the lowest step (A36 12-07); the steady script
            # (each guest boot) writes this value again.
            *) [ "$qg_f" -gt "$cur_mf" ] && ep_apply "$QG/devfreq/min_freq" "$qg_f" "$cur_mf" &&
                   echo "$qg_f" > "$STAGE/qti_gpu_floor" ;;
        esac
    fi
    if [ "$(cat /sys/devices/system/cpu/present 2>/dev/null)" = 0-9 ]; then
        if [ -w /dev/cpuset/sf/cpus ]; then
            cur_sf=$(ep_trim "$(cat /dev/cpuset/sf/cpus 2>/dev/null)")
            case "$cur_sf" in
                4-8|0-8) ep_apply /dev/cpuset/sf/cpus 4-9 "$cur_sf" ;;
            esac
        fi
    fi
    if [ -w /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive ]; then
        cur_lat=$(ep_trim "$(cat /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 2>/dev/null)")
        [ "$cur_lat" = 0 ] && ep_apply /dev/cpuctl/top-app/cpu.uclamp.latency_sensitive 1 "$cur_lat"
    fi
    if [ -r /sys/kernel/ems/taskgroup/top-app/uclamp_max ]; then
        ems_max=$(ep_trim "$(cat /sys/kernel/ems/taskgroup/top-app/uclamp_max 2>/dev/null)")
        ems_ta=""
        case "$ems_max" in
            1024)    ems_ta=51 ;;
            100|max) ems_ta=5 ;;
        esac
        if [ -n "$ems_ta" ] && [ -w /sys/kernel/ems/taskgroup/top-app/uclamp_min ]; then
            cur_ta=$(ep_trim "$(cat /sys/kernel/ems/taskgroup/top-app/uclamp_min 2>/dev/null)")
            cur_ta_int=${cur_ta%%.*}
            case "$cur_ta" in ''|.*|*.|*.*.*|*[!0-9.]*) ;; *)
                if [ "$cur_ta_int" -lt "$ems_ta" ]; then
                    cur_ta_save=$cur_ta
                    case "$cur_ta_save" in *.00) cur_ta_save=$cur_ta_int ;; esac
                    ep_apply /sys/kernel/ems/taskgroup/top-app/uclamp_min "$ems_ta" "$cur_ta_save"
                fi ;;
            esac
        fi
    fi
    if [ -w /proc/sys/vm/swappiness ]; then
        cur_sw=$(ep_trim "$(cat /proc/sys/vm/swappiness 2>/dev/null)")
        case "$cur_sw" in ''|*[!0-9]*) ;; *)
            [ "$cur_sw" -gt 40 ] && ep_apply /proc/sys/vm/swappiness 40 "$cur_sw" ;;
        esac
    fi
    if [ -w /sys/kernel/ems/emstune/aio_tuner ] &&
       [ "$(cat /sys/devices/system/cpu/present 2>/dev/null)" = 0-9 ] &&
       grep -q 'mode0 : normal' /sys/kernel/ems/emstune/status 2>/dev/null &&
       grep -q 'root  fg  bg  ta' /sys/kernel/ems/emstune/cur_set 2>/dev/null &&
       [ "$(ep_trim "$(cat /sys/kernel/ems/emstune/req_mode 2>/dev/null)")" = 0 ]; then
        em_aio=0
        for em_lvl in 0 1 2; do
            em_lvl_ok=0
            for em_cmd in \
                "14,0,$em_lvl,3 0" \
                "15,0,$em_lvl,3 1" \
                "30,0,$em_lvl,3 1"; do
                echo "$em_cmd" > /sys/kernel/ems/emstune/aio_tuner 2>/dev/null && em_lvl_ok=1
            done
            if [ "$em_lvl_ok" = 1 ]; then
                em_aio=1
                if [ -w /sys/kernel/ems/emstune/reset ]; then
                    grep -qF "/sys/kernel/ems/emstune/reset${EP_TAB}0 $em_lvl" "$STAGE/exynos_perf.before" 2>/dev/null ||
                        printf '%s\t%s\n' /sys/kernel/ems/emstune/reset "0 $em_lvl" >> "$STAGE/exynos_perf.before"
                fi
            fi
        done
        if [ "$em_aio" = 1 ]; then
            EP_LOG="$EP_LOG emstune_aio=0,0-2(ta_fclamp0,ontime1,cg1)"
        fi
    fi
    if [ -s "$STAGE/exynos_perf.before" ]; then
        printf '%s\n' "$EP_BOOT" > "$STAGE/exynos_perf.boot"
        echo "Exynos perf:$EP_LOG"
    fi
fi

# Launch takeover inside isolated mount namespace
$BB unshare -m $BB sh "$STAGE/data/guest_start.sh" </dev/null >"$STAGE/data/takeover.log" 2>&1 &
TAKEOVER_PID=$!
# Remember the container's mount namespace: return_to_oneui.sh kills exactly
# the processes in it. Guest daemons share names and even command lines with
# the host's (the guest vold is launched with the same flags as One UI's), so
# killing by name took down the host vold and init rebooted ("vold-failed").
sleep 0.5
readlink "/proc/$TAKEOVER_PID/ns/mnt" > "$STAGE/guest_mntns" 2>/dev/null
# And the device of the guest's root filesystem: zygote gives every app its own
# mount namespace, but all of them share this root (return_to_oneui.sh).
stat -c %d "$STAGE/rootfs" > "$STAGE/guest_rootdev" 2>/dev/null
echo "Guest mount namespace: $(cat "$STAGE/guest_mntns" 2>/dev/null) (host: $(readlink /proc/1/ns/mnt))"
echo "Takeover daemon PID: $TAKEOVER_PID"
# The guest zygote's sockets. On an S24 Ultra with LSPosed's Vector daemon
# (0.4.15), 20 s into the session the daemon restarted One UI's zygote: init
# made /dev/socket/zygote and usap_pool_primary over the guest's, the loop
# above stopped that zygote, and init's cleanup unlinked both files. The
# guest's system_server then found no zygote socket ("Error connecting to
# zygote ... No such file or directory") and no app ever started. /dev is the
# same tmpfs in the guest, so once zygote_exec has made them and turned into
# app_process64 (the takeover pid), each is bound onto itself here, in init's
# mount namespace. init can then neither unlink nor replace them (EBUSY): a
# restarted One UI zygote starts without its sockets and the loop stops it,
# and the guest keeps its own. return_to_oneui.sh takes the binds off before
# One UI's zygote starts again; a reboot drops them.
# With guest root on, guest_start.sh ends in "su --launch" (guest_root.c): the
# takeover pid stays that launcher and the zygote is its child. Up to 0.4.80
# only the takeover pid itself was looked at, so in every such session of the
# 0.4.72-0.4.74 reports (54 launches, none bound; 337 of 337 bound without
# guest root) this waited its 300 s and protected nothing.
protect_zygote_sockets() {
    n=0
    while :; do
        case "$(readlink "/proc/$TAKEOVER_PID/exe" 2>/dev/null)" in
            */app_process64) break ;;
            '') echo "Zygote sockets: the takeover process is gone, nothing to protect"; return 0 ;;
        esac
        zc=""
        for c in $($BB pgrep -P "$TAKEOVER_PID" 2>/dev/null); do
            case "$(readlink "/proc/$c/exe" 2>/dev/null)" in */app_process64) zc=$c; break ;; esac
        done
        [ -z "$zc" ] || { echo "Zygote sockets: the guest zygote is $zc, started by the guest root launcher $TAKEOVER_PID"; break; }
        n=$((n + 1))
        [ $n -lt 3000 ] || { echo "Zygote sockets: the guest zygote did not start within 300 s, not protected"; return 0; }
        sleep 0.1
    done
    for s in zygote usap_pool_primary; do
        f=/dev/socket/$s
        if [ -S "$f" ] && ! $BB awk -v m="$f" '$5 == m { f = 1 } END { exit !f }' /proc/self/mountinfo &&
           $BB mount --bind "$f" "$f"; then
            echo "Zygote sockets: $f bound onto itself at $(date +%T) (One UI's zygote is $(getprop init.svc.zygote))"
        else
            echo "!!! Zygote sockets: $f not protected (socket: $([ -S "$f" ] && echo yes || echo no))"
        fi
    done
}
protect_zygote_sockets </dev/null &
# The size the guest runs the panel at, for the camera hole (guest_panel_fit.sh
# above), as soon as the guest's window manager answers: SystemUI, which reads
# the property, starts some seconds after it. Bar phones and flips with a
# ColorOS hole property only. The guest is entered through the takeover pid
# (its mount namespace is the guest's; no process is looked for), each call
# bounded. It ends two minutes after the first answer, with the return or the
# takeover process, or after ten minutes without a window manager. The UI
# activator checks once more, also after a soft reboot of the guest.
fit_guest_panel() {
    t0=$(date +%s) first="" last=""
    while :; do
        sleep 0.5
        [ -s "$STAGE/guest_mntns" ] || return 0
        [ ! -f "$STAGE/data/oneos_rec_stop" ] || return 0
        [ -d "/proc/$TAKEOVER_PID" ] || return 0
        now=$(date +%s)
        if [ -n "$first" ]; then
            [ $((now - first)) -lt 120 ] || return 0
        else
            [ $((now - t0)) -lt 600 ] || return 0
        fi
        s=$(timeout 10 $BB nsenter -t "$TAKEOVER_PID" -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: \([0-9]*\)x\([0-9]*\)$/\1 \2/p' | head -n 1)
        [ -n "$s" ] || continue
        [ -n "$first" ] || first=$now
        [ "$s" != "$last" ] || continue
        last=$s
        /system/bin/sh "$STAGE/guest_panel_fit.sh" $s
    done
}
if [ "${ONEOS_GUEST_FORM:-fold}" != fold ] && [ -n "$(getprop ro.oplus.display.screenhole.positon)" ]; then
    fit_guest_panel </dev/null &
fi
# Gap splash safety net: guest_start.sh releases the frozen surfaceflinger
# about 1 s after the pivot. If it never gets there (a FATAL exit), kill it
# here, so the panel and the auto-return below behave as without the splash.
if [ -n "$SF_FROZEN" ]; then
    $BB sh -c "sleep 20; f=$STAGE/data/oneos_host_sf_frozen; [ -s \$f ] || exit 0; p=\$(cat \$f); rm -f \$f; setprop ctl.stop surfaceflinger; [ \"\$(cat /proc/\$p/comm 2>/dev/null)\" = surfaceflinger ] && kill -9 \$p; echo \"\$(date +%T) guest_start.sh never released surfaceflinger \$p: killed\"" </dev/null >>"$GAP_SPLASH_LOG" 2>&1 &
fi

# ColorOS-only settings below (brightness scale, fold key) are left alone on
# other systems (Pixel): the rootfs is mounted since guest_prepare.sh.
GUEST_OPLUS=0
[ -f "$STAGE/rootfs/system/framework/oplus-services.jar" ] && GUEST_OPLUS=1
HOST_5G=0
if [ "${ONEOS_GUEST_5G:-1}" = 1 ]; then
    if [ "$(getprop ril.5g_rf 2>/dev/null)" = 1 ] || [ "$(getprop ril.enabled_5g_rf 2>/dev/null)" = 1 ]; then
        HOST_5G=1
    fi
fi
GUEST_VIVO=0
[ -f "$STAGE/rootfs/system/framework/vivo-services.jar" ] && GUEST_VIVO=1
# HyperOS keeps system_ext at the image root (system/system_ext links to One UI's).
GUEST_MIUI=0
[ -f "$STAGE/rootfs/system_ext/framework/miui-services.jar" ] && GUEST_MIUI=1
# One UI images (0.5.32): their own input service drives the touch ICs through Samsung's sysinput HAL, so the
# cover touch IC handling below is left to them (a second writer to the IC's enabled node: A17 5G kernel panic).
GUEST_ONEUI=0
grep -q '^ro.build.version.oneui=' "$STAGE/rootfs/system/build.prop" 2>/dev/null && GUEST_ONEUI=1
# A guest whose status bar is AOSP's SystemUI, laid out from the framework's
# cutout: every non-ColorOS guest, and Infinity-X, which carries OPPO's framework
# jars (GUEST_OPLUS) on a LineageOS base. ColorOS's own SystemUI places its icons
# from ro.oplus.display.screenhole.positon (guest_props.sh) instead, and HyperOS's
# MIUI SystemUI places its own.
GUEST_AOSP_SYSUI=1
[ $GUEST_OPLUS = 1 ] && [ ! -f "$STAGE/rootfs/system/framework/org.lineageos.platform.jar" ] && GUEST_AOSP_SYSUI=0
[ $GUEST_MIUI = 1 ] && GUEST_AOSP_SYSUI=0
# Window-level blur default for a new stage (UI activator below); only 0 or 1
# reaches the root shell.
GUEST_BLUR=1; [ "${ONEOS_GUEST_BLUR:-1}" = 1 ] || GUEST_BLUR=0
# Settings for the UI activator (run 44), checked here so that only 0/1, off,
# auto or a plain number goes into its root shell.
# ONEOS_WIFI_VERBOSE=1: verbose Wi-Fi logging in the guest (debug text under
# every network); otherwise it is switched off on every boot.
WIFI_VERBOSE=0; [ "${ONEOS_WIFI_VERBOSE:-0}" = 1 ] && WIFI_VERBOSE=1
# ONEOS_GUEST_DENSITY=off|auto|<dpi 120-640>: the inner panel's density.
GUEST_DENSITY=auto
case "${ONEOS_GUEST_DENSITY:-auto}" in
    off|auto) GUEST_DENSITY=${ONEOS_GUEST_DENSITY:-auto} ;;
    [1-9][0-9][0-9]) [ "$ONEOS_GUEST_DENSITY" -ge 120 ] && [ "$ONEOS_GUEST_DENSITY" -le 640 ] && GUEST_DENSITY=$ONEOS_GUEST_DENSITY ;;
esac
[ "$GUEST_DENSITY" = "${ONEOS_GUEST_DENSITY:-auto}" ] || echo "ONEOS_GUEST_DENSITY=$ONEOS_GUEST_DENSITY is not off, auto or 120-640: auto"
# The UI activator used to force 120 Hz on every phone.  On a 90 Hz panel that
# creates an impossible [120, 120] DisplayModeDirector vote and Android falls
# back to 60 Hz.  Read the highest physical mode (up to OneOS's 120 Hz policy)
# from the One UI dump captured before the switch.  Keep 120 as the conservative
# fallback for old stages or an incomplete dump.
# 0.5.32: rounded first. The S24 FE's One UI lists its 120 Hz mode as fps=120.00001, which the old "<= 120"
# test dropped: the guest got 60 Hz as its top rate and every swipe ran at 60 (report 44afc238).
GUEST_REFRESH=120.0
R=$(awk -F'fps=' '{ for (i = 2; i <= NF; i++) { v = int($i + 0.5); if (v >= 30 && v <= 120 && v > m) m = v } }
    END { if (m) printf "%.1f", m }' "$STAGE/display_host.txt" 2>/dev/null)
case "$R" in
    30.0|[3-9][0-9].0|1[01][0-9].0|120.0) GUEST_REFRESH=$R ;;
esac
echo "Guest refresh-rate policy: ${GUEST_REFRESH} Hz (One UI physical modes)"
GUEST_HIGH_ORR=3
[ "$GUEST_REFRESH" = "90.0" ] && GUEST_HIGH_ORR=1
# ColorOS's own 60/120 Hz Settings choice (Standard / High / Auto-select, default High):
# enabled whenever guest_prepare.sh declared oplus.software.display.dynamic_fps_switch (>=2 One UI modes).
# Still-screen idle downclocking (oneos_adaptive above and Auto-OTI in guest_prepare.sh) stays separately
# gated off for non-S24-FE optical-FOD sensors so High (120 Hz) remains steady on the lockscreen.
GUEST_ORR_DYN=1
# ro.boot.hardware back to the phone's own after the guest's zygote preloaded libqti_performance.so: only on the
# Galaxy S24 FE (pull request #355, its Night mode); elsewhere a zygote restart inside the session would come up
# without that library (the S26+ UnsatisfiedLinkError). ONEOS_GUEST_RESTORE_BOOT_HW=1 forces it, 0 turns it off.
GUEST_RESTORE_HW_DEF=0
case "$(getprop ro.product.model)" in SM-S721*) GUEST_RESTORE_HW_DEF=1 ;; esac
# 0.5.57 (owner, A36 ColorOS: 'scrolling is still not 120hz ... make it smooth'): variable refresh on optical-sensor
# phones too. The pin came from an early A36 test (test 10) before Samsung's touch request and full brightness drove the
# sensor (OneOSSehTouch); Evolution X runs 60-120 on the A36 with a working fingerprint. Live on the A36 12-02: High
# (oplus_customize_screen_refresh_rate 3, peak 120, no minimum) scrolled at 120 and dropped to 60 when still.
# ONEOS_GUEST_ORR_PIN=1 pins the rate again on these phones.
if [ -s "$STAGE/data/system/oneos_udfps" ] && [ "${ONEOS_GUEST_ORR_PIN:-0}" = 1 ]; then
    case "$(getprop ro.product.model)" in SM-S721*) ;; *) GUEST_ORR_DYN=0 ;; esac
fi
# ONEOS_GUEST_POSTURE=live: the fold line's posture follows the guest's hinge
# state instead of always flat.
# Live by default with the hinge sets of pull request #1 (Fold8) and the Fold8 Ultra's.
POSTURE_DEFAULT=flat
case "${ONEOS_PROFILE:-}:$GUEST_OPLUS" in
    # 0.4.38: n6-f8u on the Z Fold8 too (the Find N6 global image); pull request #37: the
    # Z Fold8's own n6-global-f8 (n6-f8u on stages made before it).
    f8:1) HINGE_SET="n6-global-f8 n6-f8u" ;;
    f8:0) HINGE_SET=pixel-f8 ;;
    f8u:1) HINGE_SET=n6-f8u ;;
    f8u:0) HINGE_SET=pixel-f8u ;;
    *) HINGE_SET="" ;;
esac
for h in $HINGE_SET; do
    grep -q "^  \"set\": \"$h\",\$" "$STAGE/.oneos_stage" && POSTURE_DEFAULT=live
done
# The contributor Lineage SystemUI uses Pixel's native half-fold posture.
# The baseline donor leaves Stable's posture policy alone.
if [ "${ONEOS_PROFILE:-}" = f8 ] && grep -q '^  "image": "lineage24-infiniti",$' "$STAGE/.oneos_stage" &&
   [ -f "$STAGE/Fold8LineageSystemUI.apk" ] &&
   [ "$(sha256sum "$STAGE/Fold8LineageSystemUI.apk" | cut -d' ' -f1)" != aa22961855b1f8a9d3dbbbc643922f9b216f6d411313e12eb8b70086287b84c3 ]; then
    POSTURE_DEFAULT=live
fi
# Infinity-X's contributor SystemUI uses the same native hinge posture; Stable keeps its original default.
if [ "${ONEOS_PROFILE:-}" = f8 ] && grep -q '^  "image": "infinityx41-findx9u",$' "$STAGE/.oneos_stage" &&
   [ -f "$STAGE/Fold8InfinitySystemUI.apk" ] &&
   [ "$(sha256sum "$STAGE/Fold8InfinitySystemUI.apk" | cut -d' ' -f1)" != 6a99684e831f9635738189d39667debe0f8b798012fa4eb622a7cb87ad9b1ddf ]; then
    POSTURE_DEFAULT=live
fi
GUEST_POSTURE_LIVE=0; [ "${ONEOS_GUEST_POSTURE:-$POSTURE_DEFAULT}" = live ] && GUEST_POSTURE_LIVE=1
GUEST_FOLD_FORM=0; [ "${ONEOS_GUEST_FORM:-fold}" = fold ] && GUEST_FOLD_FORM=1
HOST_WIFI_ONLY=0
if [ "$(getprop ro.radio.noril)" = yes ] || [ "$(getprop ro.radio.noril)" = true ] || [ "$(getprop ro.radio.noril)" = 1 ] || \
   [ "$(getprop ro.carrier)" = wifi-only ]; then
    HOST_WIFI_ONLY=1
fi
# An OxygenOS image (its stable display size resource, see "stable display size"
# in the UI activator).
GUEST_OXYGEN=0; grep -q '^  "image": "oxygenos' "$STAGE/.oneos_stage" 2>/dev/null && GUEST_OXYGEN=1
# Google's own Android 18 preview for the A36/A27 (pixel18-panther): its AOD and screen-off fingerprint (12-06, below).
GUEST_P18=0; grep -q '^  "image": "pixel18-' "$STAGE/.oneos_stage" 2>/dev/null && GUEST_P18=1
# Start UI Activator daemon. One pass per boot of the guest: after a soft
# reboot of it (guest_softreboot.sh bumps tmp/softreboot.gen, 0.4.39) the
# same steps run again for the new boot; it ends with the session.
# Essential Space from the Volume Down double press (0.5.17; run by oneos_essential_key, see the UI activator):
# open it in the guest; once, mark its first-run page done (skip_onboarding true in its DataStore), since that page
# waits for a double click of Nothing's own key, which a Galaxy cannot send through (owner's A36). Only the one
# boolean is changed, and only when it reads exactly false; the app is stopped first so it reads it again.
if [ -e "$STAGE/rootfs/system_ext/framework/nt-telephony-common.jar" ] && [ -d "$STAGE/data" ]; then
    cat > "$STAGE/data/oneos_essential_open.sh" <<'ESSOPEN'
#!/system/bin/sh
# oneos_essential_open.sh <guest system_server pid> <busybox>
P=$1; BB=$2
G="$BB nsenter -t $P -m /system/bin/sh /data/oneos_genv.sh"
F=/data/local/tmp/oneos/data/user/0/com.nothing.ntessentialspace/files/datastore/essential_raw_data.preferences_pb
if [ -f "$F" ] && [ ! -L "$F" ]; then
    o=$($BB grep -abo skip_onboarding "$F" | head -n 1 | cut -d: -f1)
    case "$o" in ''|*[!0-9]*) ;; *)
        if [ "$($BB dd if="$F" bs=1 skip=$((o + 15)) count=4 2>/dev/null | $BB od -An -tx1 | tr -d ' \n')" = 12020800 ]; then
            $G /system/bin/am force-stop com.nothing.ntessentialspace
            printf '\001' | $BB dd of="$F" bs=1 seek=$((o + 18)) count=1 conv=notrunc 2>/dev/null &&
                echo "Essential Space: first-run page marked done"
        fi ;;
    esac
fi
$G /system/bin/am start -n com.nothing.ntessentialspace/.MainActivity >/dev/null 2>&1
ESSOPEN
    chmod 700 "$STAGE/data/oneos_essential_open.sh"
fi
rm -f "$STAGE/data/oneos_oplus_appfeatures.sh" "$STAGE/oneos_exynos_steady.sh"
if [ "$GUEST_OPLUS" = 1 ]; then
    cat > "$STAGE/data/oneos_oplus_appfeatures.sh" <<'OAF'
[ "${ONEOS_GUEST_OPLUS_APPFEATURES:-1}" = 1 ] || exit 0
[ -f /data/oneos_edm_stub.dex ] && [ ! -L /data/oneos_edm_stub.dex ] || exit 0
if [ "${ONEOS_GUEST_FLUID_GLASS:-1}" = 1 ]; then
    fg_cur=$(timeout 5 settings get secure qs_settings_fluid_glass_switch 2>/dev/null | tr -d '\r')
    if [ -z "$fg_cur" ] || [ "$fg_cur" = "null" ]; then
        timeout 5 settings put secure qs_settings_fluid_glass_switch 3 >/dev/null 2>&1 &&
            printf 'fluid_glass=3(default) '
    fi
fi
af_args=""
[ -f /data/oneos_panoramic_aod.sh ] && af_args="--panoramic-aod"
out=$(timeout 25 /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAppFeatureSeed $af_args 2>&1)
printf '%s ' "$out"
if printf '%s\n' "$out" | grep -q '^SEEDED '; then
    mkdir /data/system/oneos_wallpapers_flux_v1 2>/dev/null || true
    for pkg in com.oplus.ambient.livealert com.oplus.wallpapers com.oplus.metis; do
        timeout 5 am force-stop "$pkg" >/dev/null 2>&1 || true
    done
    lp=$(pidof com.android.launcher)
    [ -n "$lp" ] && kill -TERM $lp 2>/dev/null || true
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
            if [ -n "$new_p" ] && [ "$new_p" != "$old_p" ]; then
                sleep 2
                s=0
                while [ $s -lt 8 ]; do
                    timeout 5 dumpsys window 2>/dev/null | grep -q 'mStatusBar' && break
                    s=$((s + 1)); sleep 1
                done
            fi
            printf 'SystemUI=%s->%s\n' "$old_p" "${new_p:-pending}"
        else
            printf 'SystemUI=not_running\n'
        fi
    else
        printf 'SystemUI=screen_off_skip\n'
    fi
else
    if [ ! -e /data/system/oneos_wallpapers_flux_v1 ] && [ ! -L /data/system/oneos_wallpapers_flux_v1 ]; then
        timeout 5 am force-stop com.oplus.wallpapers >/dev/null 2>&1 || true
        mkdir /data/system/oneos_wallpapers_flux_v1 2>/dev/null || true
        printf 'Wallpapers=flux_reset\n'
    else
        printf '\n'
    fi
fi
OAF
    chmod 644 "$STAGE/data/oneos_oplus_appfeatures.sh"
    $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/oneos_oplus_appfeatures.sh" 2>/dev/null || true
    # Samsung calibrated Battery State of Health (%) for ColorOS Battery Health page:
    # ColorOS Battery.apk (Lt6/g;->x) queries OplusBatteryManager.getUIsohValue(), which returns
    # error (-1/-2/-3) on Samsung kernels ("Не получено" + non-original battery warning banner),
    # unless Settings.System battery_health_current_test_mode=1 is set, in which case Lt6/g;->x
    # returns battery_health_current_data. Read Samsung's real calibrated SOH from /efs/FactoryApp/bsoh
    # (fallback /sys/class/power_supply/battery/fg_asoc, default 100) while on the host.
    rm -f "$STAGE/data/oneos_battery_soh"
    if [ "${ONEOS_GUEST_BATTERY_HEALTH:-1}" = 1 ]; then
        bsoh=""
        for sf in /efs/FactoryApp/bsoh /sys/class/power_supply/battery/fg_asoc; do
            [ -r "$sf" ] && [ ! -L "$sf" ] || continue
            sv=$(head -n 1 "$sf" 2>/dev/null | tr -d ' \t\r\n')
            case "$sv" in ''|*[!0-9]*) continue ;; esac
            [ "$sv" = 999 ] || [ "$sv" -le 0 ] && continue
            [ "$sv" -gt 100 ] && sv=100
            [ "$sv" -lt 50 ] && continue
            bsoh="$sv"
            break
        done
        [ -n "$bsoh" ] || bsoh=100
        printf '%s\n' "$bsoh" > "$STAGE/data/oneos_battery_soh"
        chmod 644 "$STAGE/data/oneos_battery_soh"
        $BB chcon u:object_r:system_data_file:s0 "$STAGE/data/oneos_battery_soh" 2>/dev/null || true
    fi
fi
cat > "$STAGE/oneos_exynos_steady.sh" <<'EXSTEADY'
S=$1; BB=$2
[ "${ONEOS_GUEST_EXYNOS_PERF:-1}" = 1 ] || exit 0
[ "${ONEOS_GUEST_EXYNOS_PERF_STEADY:-0}" != 1 ] || exit 0
[ -f "$S/exynos_perf.before" ] && [ ! -L "$S/exynos_perf.before" ] || exit 0
[ -n "$(cat "$S/exynos_perf.boot" 2>/dev/null)" ] &&
    [ "$(cat "$S/exynos_perf.boot" 2>/dev/null)" = "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" ] || exit 0
timeout 3 service check vendor.oplus.hardware.urcc.IUrcc/default 2>/dev/null | grep -q ': found' ||
    { [ -f "$S/urcc_bridge_vintf" ] && grep -q '^READY ' "$S/urcc_bridge.log" 2>/dev/null && "$BB" pgrep -f OneOSUrccBridge >/dev/null 2>&1; } || exit 0
TAB=$(printf '\t')
ep_relaxed=""
# Qualcomm GPU floor (see the perf block): again after a soft reboot of the guest, which resets it.
qgf=$(cat "$S/qti_gpu_floor" 2>/dev/null); qgm=/sys/class/kgsl/kgsl-3d0/devfreq/min_freq
case "$qgf" in ''|*[!0-9]*) ;; *)
    qgc=$(cat "$qgm" 2>/dev/null)
    case "$qgc" in ''|*[!0-9]*) ;; *) [ "$qgc" -lt "$qgf" ] && echo "$qgf" > "$qgm" 2>/dev/null &&
        echo "[UI Activator] Qualcomm GPU floor: min_freq $qgc -> $qgf again" ;; esac ;;
esac
rev="$S/exynos_perf.steady.rev"
"$BB" awk '{a[NR]=$0} END {for (i=NR; i>=1; i--) print a[i]}' "$S/exynos_perf.before" > "$rev" 2>/dev/null || cp -f "$S/exynos_perf.before" "$rev"
while IFS="$TAB" read -r ep_f ep_v; do
    [ -n "$ep_f" ] && [ -n "$ep_v" ] && [ -w "$ep_f" ] || continue
    case "$ep_f" in
        */sf/cpus|*/swappiness) continue ;;
        # Qualcomm: the GPU floor stays (HyPer's boosts leave devfreq/min_freq alone), and so does top-app
        # latency_sensitive (HyPer does not set it there).
        */kgsl-3d0/*) continue ;;
        */gpu_governor|*/downstay_times|*/max_thresholds|*/min_thresholds) continue ;;
        */emstune/reset) continue ;;
        */top-app/cpu.uclamp.latency_sensitive) continue ;;
    esac
    if echo "$ep_v" > "$ep_f" 2>/dev/null; then
        case "$ep_f" in
            */reset) ep_relaxed="$ep_relaxed reset=$ep_v" ;;
            *) ep_relaxed="$ep_relaxed ${ep_f##*/}=$(cat "$ep_f" 2>/dev/null | head -n 1 | sed 's/[[:space:]]*$//')" ;;
        esac
    fi
done < "$rev"
rm -f "$rev"
[ -z "$ep_relaxed" ] || echo "[UI Activator] Exynos perf steady-state (URCC active, relaxed boot floors):$ep_relaxed"
EXSTEADY
chmod 700 "$STAGE/oneos_exynos_steady.sh"
# 0.5.56 (owner, A36 EvoX: the status bar \"will take its sweet time of 20seconds to apply\"): the overlays OneOS
# fabricates (oneos_ovl_state: the arguments each was last made with) do not come back with the guest's next boot.
# The saved list and files are still there when it starts (A36 watcher, 12-01), yet its overlay service started
# without them, so the UI activator made them again after Home and restarted SystemUI. This puts them back from
# the saved arguments the moment the guest's overlay service answers, before SystemUI starts (A36 EvoX test: all
# 12 back 2.4 s after the service, SystemUI 3.5 s later, no restart). The activator then finds them on with the
# same arguments and leaves them. Started by the UI activator once per guest system_server.
cat > "$STAGE/tmp/ovl_early.sh" <<'OVLEARLY'
#!/system/bin/sh
# ovl_early.sh <guest system_server pid> <busybox> <state dir>; written by oneos_switch.sh, see there.
P=$1; BB=$2; ST=$3
G() { "$BB" nsenter -t "$P" -m /system/bin/sh /data/oneos_genv.sh "$@"; }
[ -d "$ST" ] && [ ! -L "$ST" ] || exit 0
# 0.5.59: not while WindowManager is set up (S23 FE 1880ac66: overlay changes then deadlocked system_server, main
# holding WindowManagerGlobalLock and waiting for ActivityManagerProcLock, android.fg the other way round, PLATFORM
# WATCHDOG RESET 70 s later). 0.5.79: waiting for the statusbar service was not enough (A36 Hello UI 17, 12-20): the
# overlay work on android.fg (OverlayManagerService.updateActivityManager: ProcLock, then WindowManagerGlobalLock)
# still ran when ActivityTaskManagerService.onSystemReady (main: WindowManagerGlobalLock, then ProcLock) came 3 s
# later; the watchdog killed system_server 69 s on and the session went back to One UI. Now after "System now ready",
# which ActivityManagerService logs once that locked part is over; SystemUI starts about 0.2 s later, so it is
# restarted below when it came up before the overlays were all on (still under the boot animation).
t0=$(date +%s)
ready() { logcat -d -b system -v brief -s ActivityManager:I 2>/dev/null | grep -q "( *$P): System now ready"; }
ready || "$BB" timeout 120 logcat -b system -v brief -T 300 -s ActivityManager:I 2>/dev/null | grep -m 1 -q "( *$P): System now ready"
kill -0 "$P" 2>/dev/null || exit 0
ready || { echo "[UI Activator] early overlays: the guest's system_server did not report ready"; exit 0; }
t=$(( ($(date +%s) - t0) * 10 ))
ON=''; n0=0
for f in "$ST"/OneOS*; do
    [ -f "$f" ] && [ ! -L "$f" ] || continue
    n=${f##*/}; a=$(cat "$f"); n0=$((n0 + 1))
    case "$n" in *[!A-Za-z0-9_]*) continue ;; esac
    case "$a" in
        "fabricate "*)
            set -f; set -- $a; set +f
            [ $# -ge 8 ] || continue
            h="$1 $2 $3 $4 $5 $6 $7"; shift 7
            ( G /system/bin/cmd overlay $h "$*" >/dev/null 2>&1 && G /system/bin/cmd overlay enable --user 0 "com.android.shell:$n" >/dev/null 2>&1 ) &
            ;;
        "$n "*)
            set -f; set -- $a; set +f
            ( G /system/bin/env CLASSPATH=/data/oneos_overlay_dimen.dex /system/bin/app_process /system/bin OneOSOverlayDimen "$@" 2>/dev/null | grep -q '^registered' &&
              G /system/bin/cmd overlay enable --user 0 "com.android.shell:$n" >/dev/null 2>&1 ) &
            ;;
    esac
done
wait
ON=$(G /system/bin/cmd overlay list --user 0 2>/dev/null | sed -n 's/^.*\[x\] com\.android\.shell:\(OneOS[A-Za-z0-9_]*\)$/\1/p' | tr '\n' ' ')
SU=''
[ -z "$ON" ] || SU=$(G /system/bin/pidof com.android.systemui 2>/dev/null)
case "$SU" in *[!0-9]*|'') SU='' ;; *) G /system/bin/kill "$SU" 2>/dev/null || SU='' ;; esac
echo "[UI Activator] early overlays: $n0 saved, on: ${ON:-none} ($((t / 10)) s for system_server ready; SystemUI $([ -n "$SU" ] && echo "restarted, it was up before them" || echo "not up yet"))"
OVLEARLY
chmod 700 "$STAGE/tmp/ovl_early.sh"
# 0.5.18: kept in a variable, written to a file through a here-document (no argument: /system/bin/sh's printf is a
# program) and run from there. As the argument of sh -c it hit the kernel's 128 KiB limit for one argument once it grew
# past it (A36, Nothing: "Argument list too long", no status bar, power key or cutout overlays that session).
UIA="
BB=\"$BB\"
[ -n \"\$BB\" ] || BB=\$(which busybox 2>/dev/null || echo /data/adb/ksu/bin/busybox)
GEN=\$(cat $STAGE/tmp/softreboot.gen 2>/dev/null); PASS=1; BRPID=''; OVPID=''
while true; do
while true; do
    sleep 2
    PID=\$(pidof system_server | awk '{print \$1}')
    if [ -n \"\$PID\" ]; then
        # Overlays from the last session, before SystemUI starts (ovl_early.sh, see where the switch writes it).
        if [ \"\$PID\" != \"\$OVPID\" ] && [ \"${ONEOS_GUEST_EARLY_OVERLAYS:-1}\" = 1 ] && [ -f $STAGE/tmp/ovl_early.sh ]; then
            OVPID=\$PID
            $BB sh $STAGE/tmp/ovl_early.sh \$PID \"\$BB\" $STAGE/data/oneos_ovl_state </dev/null &
        fi
        # Bring apps, early (owner, 11-10: the apps came 10-15 s after the
        # launcher; the restore below only starts at the end of this pass, about
        # 35 s after Home). Once per guest system_server and only when a copy
        # waits: the script itself waits for the guest's user 0 to be unlocked
        # and its package service to answer, then installs while the launcher
        # comes up. The boot animation is not held for it; the later start
        # below stays (it only tells a running early one to go).
        if [ \"\$PID\" != \"\$BRPID\" ] && [ -f $STAGE/data/oneos_bring_restore.sh ] && ls -d $STAGE/data/oneos_bring/*/apk >/dev/null 2>&1; then
            BRPID=\$PID
            ( $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_bring_restore.sh early ) </dev/null >/dev/null 2>&1 &
            echo '[UI Activator] Bring apps: early restore started (waits for the guest user to be unlocked; oneos_bring.log in the guest data)'
        fi
        if $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window 2>/dev/null | grep -q 'mStatusBar'; then
            echo '[UI Activator] WindowManager is ready! Dismissing bootanim and unlocking...'
            # One UI 9.5 on a single-SKU phone (F8U, KSA; owner 12-02): the setup wizard hands over to the OMC agent's
            # screen, which finds no carrier files for that SKU in the S26 Ultra image and stays on its Please wait
            # spinner. The guest takes the image's own customization, so that one screen is turned off and the wizard
            # goes on to its next step. ONEOS_GUEST_OMC_SETUP=1 keeps it.
            if [ $GUEST_ONEUI = 1 ] && [ \"${ONEOS_GUEST_OMC_SETUP:-0}\" != 1 ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable com.samsung.android.app.omcagent/com.samsung.android.app.omcagent.rna.ui.SUWActivity 2>/dev/null | grep -q disabled &&
                    echo '[UI Activator] One UI: the OMC agent setup screen off (no carrier files for this SKU in the image)'
                # 0.5.79 test 15 (pull request #535 by Ravanbro, issue #493): a US S23 Ultra on a T-Mobile SIM got OMC's
                # \"Restart and switch carrier\" popup instead, whose Please wait never ends inside the guest. The guest takes
                # the image's own customization, so the whole OMC agent is off for the session (the guest's own pm only).
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable com.samsung.android.app.omcagent 2>/dev/null | grep -q disabled &&
                    echo '[UI Activator] One UI: OMC agent package off (carrier switch popup)'
            fi
            # The camera hole for the size the guest runs the panel at
            # (guest_panel_fit.sh, see where the switch writes it): the switch
            # placed it when the window manager first answered. This is the check
            # after it and the one after a soft reboot of the guest, and the line
            # that says what size the guest has.
            if [ $GUEST_FOLD_FORM = 0 ] && [ -f $STAGE/guest_panel_fit.sh ] && [ ! -L $STAGE/guest_panel_fit.sh ]; then
                GSZ=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: \([0-9]*\)x\([0-9]*\)$/\1 \2/p' | head -n 1)
                [ -z \"\$GSZ\" ] || /system/bin/sh $STAGE/guest_panel_fit.sh \$GSZ late 2>&1 | head -n 3 | sed 's/^/[UI Activator] /'
                echo \"[UI Activator] guest display 0: \$(echo \"\${GSZ:-size not read}\" | tr ' ' 'x') (the whole panel: \$(cat $STAGE/host_panel_size 2>/dev/null | tr ' ' 'x')); camera hole property: '\$(getprop ro.oplus.display.screenhole.positon)'\"
            fi
            # ColorOS AppFeatureProvider bulk seed (Liquid Glass, Live Cover, Fluid Cloud, Flux themes) +
            # wallpaper AOD (0.4.97 + S24 FE FP-icon & no-post-unlock-restart fix):
            # AppFeatureProvider's boot init wipes custom rows before SystemUI starts, so wake
            # the panel and seed AppFeatureProvider BEFORE dismissing bootanim; SystemUI then
            # restarts once behind the boot animation while the screen is awake (preserving FP icon)
            # instead of restarting ~20 s after unlock and throwing the user back to lockscreen.
            if [ $GUEST_OPLUS = 1 ] && [ -f \"$STAGE/data/oneos_oplus_appfeatures.sh\" ] && [ ! -L \"$STAGE/data/oneos_oplus_appfeatures.sh\" ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/input keyevent 224 >/dev/null 2>&1 || true
                ONEOS_GUEST_OPLUS_APPFEATURES=\"${ONEOS_GUEST_OPLUS_APPFEATURES:-1}\" ONEOS_GUEST_FLUID_GLASS=\"${ONEOS_GUEST_FLUID_GLASS:-1}\" $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_oplus_appfeatures.sh >\"$STAGE/app_features.log\" 2>&1 || echo '[UI Activator] ColorOS AppFeature seed failed; see app_features.log'
                echo \"[UI Activator] ColorOS AppFeatures: \$(tr '\\n' ' ' < \"$STAGE/app_features.log\" 2>/dev/null | cut -c1-220)\"
            fi
            if [ -f \"$STAGE/data/oneos_panoramic_aod.sh\" ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/input keyevent 224 >/dev/null 2>&1 || true
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_panoramic_aod.sh >\"$STAGE/panoramic_aod.log\" 2>&1 || echo '[UI Activator] Wallpaper AOD setup failed; see panoramic_aod.log'
                echo \"[UI Activator] wallpaper AOD: \$(tr '\\n' ' ' < \"$STAGE/panoramic_aod.log\" 2>/dev/null | cut -c1-200)\"
            fi
            # ColorOS 17 Wi-Fi version badge (6/7 in status bar, QS, and Wi-Fi list):
            # SystemUI (OplusWifiRepositoryImpl) and WirelessSettings default Global
            # wifi_use_technical_standard_icons_switch_on to 0 (OFF) when unset, hiding
            # the Wi-Fi 6 badge even when connected over 802.11ax. Seed 1 only when
            # unset (null) so turning off Wi-Fi version number in Settings (0) persists.
            # ONEOS_GUEST_WIFI_VERSION_ICON=0 leaves it alone.
            if [ $GUEST_OPLUS = 1 ] && [ \"\${ONEOS_GUEST_WIFI_VERSION_ICON:-1}\" = 1 ]; then
                WVS=\$(timeout 5 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global wifi_use_technical_standard_icons_switch_on 2>/dev/null | tr -d '\\r')
                if [ \"\$WVS\" = null ]; then
                    timeout 5 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global wifi_use_technical_standard_icons_switch_on 1 >/dev/null 2>&1 &&
                        echo '[UI Activator] ColorOS Wi-Fi version badge: wifi_use_technical_standard_icons_switch_on=1 (default)'
                fi
            fi
            setprop service.bootanim.exit 1
            : > \"$STAGE/guest_boot_done\"
            kill -9 \$(pidof bootanimation) 2>/dev/null
            sleep 1
            # The screen's own timeout and the user's stay-awake choice: up to
            # 0.4.34 every boot forced stay awake on any charger (svc power stayon,
            # stay_on_while_plugged_in 7) and a timeout of 2^31-1 ms, left from
            # early bring-up, so the screen never slept while charging and any
            # timeout chosen in the guest was undone at the next session (owner,
            # Nothing OS run 23). Once per stage the two forced values go back
            # to off and one minute; anything else the user set stays.
            if [ -L $STAGE/data/oneos_screen_timeout ]; then
                echo '[UI Activator] screen timeout: data/oneos_screen_timeout is a link, not made by OneOS; left alone'
            elif [ ! -e $STAGE/data/oneos_screen_timeout ]; then
                SOP=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global stay_on_while_plugged_in 2>/dev/null)
                SOT=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system screen_off_timeout 2>/dev/null)
                [ \"\$SOP\" = 7 ] && $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global stay_on_while_plugged_in 0
                [ \"\$SOT\" = 2147483647 ] && $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system screen_off_timeout 60000
                mkdir $STAGE/data/oneos_screen_timeout 2>/dev/null
                echo \"[UI Activator] screen timeout: was stay_on_while_plugged_in=\${SOP:-?} screen_off_timeout=\${SOT:-?}; the forced values reset once (0, 60000)\"
            fi
            # A guest with no screen timeout of its own (never set in its settings): battery saver lowers it to 30 s
            # and, finding no original value, leaves it there (A34 Evolution X 75d80705: SettingsLever, Original value
            # for lever screen_off_timeout is null; skipping restore). One minute when unset, every session.
            SOTN=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system screen_off_timeout 2>/dev/null)
            if [ \"\$SOTN\" = null ] || [ -z \"\$SOTN\" ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system screen_off_timeout 60000 &&
                    echo '[UI Activator] screen timeout: unset in the guest, 60000 ms (battery saver can restore it)'
            fi
            # 0.5.57: face enrolment on Samsung's face HAL in an AOSP Settings (LineageOS on the A36, owner 12-03).
            # Settings opened the front camera for its own preview and the HAL's camera open was refused as
            # conflicting (Failed to open camera, ret -10011): enrolment aborted. With Settings'
            # config_face_enroll_hal_owns_camera the HAL owns the camera and Settings hands it its preview surface,
            # as One UI's enrolment does. A fabricated overlay, re-made every session (fabricated overlays live in
            # the guest's data); an image without the resource refuses it and nothing changes. Not for One UI,
            # ColorOS/OxygenOS or HyperOS (their own face apps). ONEOS_GUEST_FACE_HAL_CAMERA=0 leaves it out.
            if [ \"\${ONEOS_GUEST_FACE_HAL_CAMERA:-1}\" = 1 ] && ! grep -q '^ro.build.version.oneui=' $STAGE/rootfs/system/build.prop 2>/dev/null &&
               [ ! -e $STAGE/rootfs/system/framework/oplus-services.jar ] && [ ! -e $STAGE/rootfs/system/system_ext/framework/miui-services.jar ] &&
               [ ! -e $STAGE/rootfs/system_ext/framework/miui-services.jar ]; then
                FG=\"timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh\"
                fo=\$(\$FG /system/bin/cmd overlay fabricate --target com.android.settings --name OneOSFaceHalCamera com.android.settings:bool/config_face_enroll_hal_owns_camera 0x12 0xffffffff 2>&1 | tr '\\n' ' ' | cut -c1-120)
                if \$FG /system/bin/cmd overlay list com.android.settings 2>/dev/null | grep -q 'OneOSFaceHalCamera'; then
                    fe=\$(\$FG /system/bin/cmd overlay enable --user 0 com.android.shell:OneOSFaceHalCamera 2>&1 | tr '\\n' ' ' | cut -c1-120)
                    echo \"[UI Activator] face: Settings' preview handed to the face HAL (config_face_enroll_hal_owns_camera)\${fe:+: \$fe}\"
                else
                    echo \"[UI Activator] face: no config_face_enroll_hal_owns_camera in this Settings, left as it is\${fo:+ (\$fo)}\"
                fi
            fi
            # Fingerprint enrolment in Google's Settings (SettingsGoogle: Pixel 18) on a Galaxy whose sensor is not optical.
            # With config_pixel_hal_features on, Google's screens talk to Pixel's fingerprint HAL extension
            # (com.google.hardware.biometrics.fingerprint.IFingerprintExt, the HAL's getExtension()). A Samsung HAL's
            # extension is Samsung's own: a one-way call to it ends in BAD_TYPE and its callback never comes. Ultrasonic
            # sensors take Google's ultrasonic enrolment (usudfps, with the screen protector steps), which waits for
            # requestHareConfig's callback before it enrols: enrolment never started (Galaxy S26+ Pixel 18 9ad1988e:
            # 'HareRepositoryImpl: Start requesting HareMode from HAL...', the HAL 'oneway function results for code 9 ...
            # BAD_TYPE', no FingerprintEnrollClient after it; Galaxy S24 Ultra Pixel 18 387adadac1e1776c, screen protector:
            # stuck on the enrolment page). Side keys take Google's side-key enrolment, whose pause threshold call to the
            # extension came back as an IllegalArgumentException and crashed Settings (A15 Pixel 18 d64d77ce6eaece00).
            # Evolution X ships the same SettingsGoogle (/system/system_ext/priv-app/SettingsGoogle): the Galaxy A16 4G's
            # side key there had no fingerprint either (a714793ea11ce53e: user 90 never got a template). Off, Google's
            # screens work as on a phone without the extension (no calibration, HareMode Disabled, no pause threshold).
            # Optical sensors (oneos_fp_lhbm: the A36, A34, A54) keep Google's default: their enrolment works as it is.
            # A fabricated overlay, re-made every session; a Settings without the resource refuses it and nothing changes.
            # ONEOS_GUEST_PIXEL_HAL_FEATURES=1 leaves Google's default (and turns an earlier one off).
            PHO_FG=\"timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh\"
            if [ \"\${ONEOS_GUEST_PIXEL_HAL_FEATURES:-0}\" != 1 ] && { [ -e $STAGE/rootfs/system_ext/priv-app/SettingsGoogle ] || [ -e $STAGE/rootfs/system/system_ext/priv-app/SettingsGoogle ]; } &&
               [ ! -f $STAGE/data/system/oneos_fp_lhbm ]; then
                pho=\$(\$PHO_FG /system/bin/cmd overlay fabricate --target com.android.settings --name OneOSPixelHalOff com.android.settings:bool/config_pixel_hal_features 0x12 0x0 2>&1 | tr '\\n' ' ' | cut -c1-120)
                if \$PHO_FG /system/bin/cmd overlay list com.android.settings 2>/dev/null | grep -q 'OneOSPixelHalOff'; then
                    phe=\$(\$PHO_FG /system/bin/cmd overlay enable --user 0 com.android.shell:OneOSPixelHalOff 2>&1 | tr '\\n' ' ' | cut -c1-120)
                    echo \"[UI Activator] fingerprint: Google Settings' Pixel HAL features off (config_pixel_hal_features; not an optical sensor)\${phe:+: \$phe}\"
                else
                    echo \"[UI Activator] fingerprint: no config_pixel_hal_features in this Settings, left as it is\${pho:+ (\$pho)}\"
                fi
            elif [ \"\${ONEOS_GUEST_PIXEL_HAL_FEATURES:-0}\" = 1 ] &&
                 \$PHO_FG /system/bin/cmd overlay list com.android.settings 2>/dev/null | grep -q 'OneOSPixelHalOff'; then
                \$PHO_FG /system/bin/cmd overlay disable --user 0 com.android.shell:OneOSPixelHalOff >/dev/null 2>&1 &&
                    echo '[UI Activator] fingerprint: Google Settings Pixel HAL features back on (ONEOS_GUEST_PIXEL_HAL_FEATURES=1)'
            fi
            # One UI's device name in the guest (oneos_switch.sh saved it before the switch): written the way Samsung's
            # Settings renames the phone (Global device_name, then com.android.settings.DEVICE_NAME_CHANGED, which sets the
            # Bluetooth name; live on the F8U 12-03). Only when the guest still has its image default or the name OneOS wrote
            # last time (data/oneos_device_name): a name the user gave the guest stays. The model number is not touched.
            HDN=\$(head -n 1 $STAGE/host_device_name 2>/dev/null)
            if [ -n \"\$HDN\" ] && [ \"\$HDN\" != null ] && [ ! -L $STAGE/data/oneos_device_name ]; then
                GDN=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global device_name 2>/dev/null)
                LDN=\$(head -n 1 $STAGE/data/oneos_device_name 2>/dev/null)
                if [ \"\$GDN\" != \"\$HDN\" ] && { [ ! -e $STAGE/data/oneos_device_name ] || [ \"\$GDN\" = \"\$LDN\" ] || [ \"\$GDN\" = null ] || [ -z \"\$GDN\" ]; }; then
                    if $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global device_name \"\$HDN\"; then
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am broadcast -a com.android.settings.DEVICE_NAME_CHANGED >/dev/null 2>&1
                        printf '%s\n' \"\$HDN\" > $STAGE/data/oneos_device_name
                        echo '[UI Activator] device name: One UI device name set in the guest (Bluetooth name follows)'
                    fi
                elif [ \"\$GDN\" = \"\$HDN\" ] && [ ! -e $STAGE/data/oneos_device_name ]; then
                    printf '%s\n' \"\$HDN\" > $STAGE/data/oneos_device_name
                fi
            fi
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system haptic_feedback_enabled 1
            # 0.5.57: optical-sensor phones (oneos_udfps) without OPPO's dynamic_fps_switch feature in the stage's list (the A36)
            # take it too: High with no minimum scrolled at 120 and idled at 60 there live (12-02).
            if [ $GUEST_OPLUS = 1 ] && [ $GUEST_ORR_DYN = 1 ] && { grep -qF 'name=\"oplus.software.display.dynamic_fps_switch\"' $STAGE/oplus_features_config.xml 2>/dev/null || [ -s $STAGE/data/system/oneos_udfps ]; }; then
                ORR=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure oplus_customize_screen_refresh_rate 2>/dev/null)
                case \"\$ORR\" in
                    2)
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate 60.0
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate 0
                        echo '[UI Activator] refresh rate: keeping user Standard 60 Hz (oplus_customize_screen_refresh_rate=2)' ;;
                    0|1|3)
                        # 1 is ColorOS's 90 Hz choice: on a 60/120 Hz panel its 90 Hz cap left only 60 Hz (A36 12-02,
                        # scrolling at 60). High (3) there instead.
                        [ \"\$ORR\" = 1 ] && [ $GUEST_HIGH_ORR = 3 ] && $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure oplus_customize_screen_refresh_rate 3
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate $GUEST_REFRESH
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate 0
                        [ \"\$ORR\" = 0 ] && echo '[UI Activator] refresh rate: keeping user Auto-select (oplus_customize_screen_refresh_rate=0)' ;;
                    *)
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure oplus_customize_screen_refresh_rate $GUEST_HIGH_ORR
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate $GUEST_REFRESH
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate 0
                        echo \"[UI Activator] refresh rate: default High set (oplus_customize_screen_refresh_rate=\${ORR:-unset} -> $GUEST_HIGH_ORR, peak $GUEST_REFRESH)\" ;;
                esac
            elif [ $GUEST_ONEUI = 1 ]; then
                # One UI guests keep Motion Smoothness in secure refresh_rate_mode (0 Standard 60 Hz, 1 Adaptive).
                RRM=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure refresh_rate_mode 2>/dev/null)
                case \"\$RRM\" in
                    0)
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate 60.0
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate 0
                        echo '[UI Activator] refresh rate: One UI guest keeping user Standard 60 Hz (refresh_rate_mode=0)' ;;
                    *)
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate $GUEST_REFRESH
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate 0
                        echo \"[UI Activator] refresh rate: One UI guest adaptive (refresh_rate_mode=\${RRM:-unset}, peak $GUEST_REFRESH, min 0)\" ;;
                esac
            elif [ -f $STAGE/data/oneos_dm_refresh ]; then
                # 0.5.56: the panel is the guest DisplayManager's (oneos_dm_refresh): its Screen refresh rate settings
                # are the user's. Set once for a new stage (peak at the panel's top, no minimum: 60 Hz on a still
                # screen), never again (owner, A36 EvoX: minimum 60 set by hand, back to 120 at every start).
                if [ ! -d $STAGE/data/oneos_refresh_default ]; then
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate $GUEST_REFRESH
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate 0
                    mkdir $STAGE/data/oneos_refresh_default 2>/dev/null
                    echo \"[UI Activator] refresh rate: DisplayManager's, default peak $GUEST_REFRESH, no minimum (set once)\"
                else
                    echo \"[UI Activator] refresh rate: DisplayManager's, the user's settings kept\"
                fi
            else
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system peak_refresh_rate $GUEST_REFRESH
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system min_refresh_rate $GUEST_REFRESH
            fi
            if [ $GUEST_OPLUS = 1 ] && [ $HOST_5G = 1 ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global oplus_customize_5g_test_version 1 2>/dev/null || true
                echo '[UI Activator] 5G preferred mode UI enabled (oplus_customize_5g_test_version=1)'
            fi
            # ColorOS's touch idle (OTI) pushes SurfaceFlinger to 240/60 Hz over the
            # 120 Hz policy on 240 Hz VRR/LTPO panels (run 29), so guest_prepare.sh stages it off
            # there; on discrete <=120 Hz panels with dynamic_fps_switch (e.g. S24 FE 120/60 Hz)
            # guest_prepare.sh marks data/oneos_oti_enabled so idle drops 120->60 Hz cleanly.
            if [ -f $STAGE/data/oneos_oti_enabled ] && [ ! -L $STAGE/data/oneos_oti_enabled ] && [ $GUEST_ORR_DYN = 1 ]; then
                echo '[UI Activator] refresh rate: ColorOS touch idle on (discrete <=120 Hz panel, 120->60 Hz on idle)'
            else
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys oplus_vrr_service oti false >/dev/null 2>&1 && echo '[UI Activator] refresh rate: ColorOS touch idle off'
            fi
            if [ $GUEST_OPLUS = 1 ] && ! grep -qF 'name=\"oplus.software.display.multi_device_decrease_refresh_rate\"' $STAGE/oplus_features_config.xml 2>/dev/null; then
                MDRR=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system multi_device_reduce_refresh_rate 2>/dev/null)
                case \"\$MDRR\" in
                    *virtual:com.oplus.screenrecorder,2*)
                        MDRR_NEW=\$(printf '%s' \"\$MDRR\" | sed 's/virtual:com\\.oplus\\.screenrecorder,2/virtual:com.oplus.screenrecorder,3/g')
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system multi_device_reduce_refresh_rate \"\$MDRR_NEW\" 2>/dev/null || true
                        echo '[UI Activator] screen recorder dynamic FPS: restored virtual:com.oplus.screenrecorder,3 (uncapped)' ;;
                esac
            fi
            # 0.5.37 (owner, A36 ColorOS: lag on and off, a first touch not taken; trace 11-23 22:25):
            # the guest surfaceflinger ran 10.2 s of 15 s on cpu0-3 only, composite up to 24 ms a frame.
            # AOSP surfaceflinger puts itself in the system-background cpuset (the little cores) at
            # start and the phone vendor init moves it (One UI: its own sf cpuset, cpu0-7); this one is
            # started by guest_start.sh, so nothing moved it. Into the cpuset One UI gives its own.
            for SFP in \$(pidof surfaceflinger); do
                SFC=\$(cat /proc/\$SFP/cpuset 2>/dev/null)
                for SFD in /dev/cpuset/sf /dev/cpuset/foreground; do
                    [ \"\$SFC\" = \"\${SFD#/dev/cpuset}\" ] && break
                    [ -f \$SFD/cgroup.procs ] && [ -n \"\$(cat \$SFD/cpus 2>/dev/null)\" ] || continue
                    echo \$SFP > \$SFD/cgroup.procs 2>/dev/null &&
                        echo \"[UI Activator] surfaceflinger \$SFP: cpuset \$SFC -> \${SFD#/dev/cpuset} (cpus \$(cat \$SFD/cpus))\" && break
                done
            done
            # Samsung Camera's working folder (guest_prepare.sh makes it when the
            # camera already has a uid): on a phone's first session with the
            # camera the package is only installed by this boot, the folder was
            # never made and no photo was saved (0.4.37, Z Fold6 report 034a7e05).
            # Made here once the camera's data folder exists.
            CAMD=$STAGE/data/user/0/com.sec.android.app.camera
            if [ -d $STAGE/samcam_build ] && [ ! -d $STAGE/data/sec/camera ] && [ -d \$CAMD ] && [ ! -L \$CAMD ] && [ ! -L $STAGE/data/sec ]; then
                CU=\$(stat -c %u \$CAMD 2>/dev/null)
                if [ -n \"\$CU\" ] && [ \"\$CU\" -ge 10000 ]; then
                    mkdir -p $STAGE/data/sec/camera && chown 0:0 $STAGE/data/sec && chmod 771 $STAGE/data/sec &&
                        chown \$CU:\$CU $STAGE/data/sec/camera && chmod 2770 $STAGE/data/sec/camera &&
                        $BB chcon -R u:object_r:app_data_file:s0 $STAGE/data/sec 2>/dev/null
                    echo \"[UI Activator] Samsung Camera: data/sec/camera made for uid \$CU (first session with the camera)\"
                fi
            fi
            # Live Alerts (0.4.36, every ColorOS image with the stock features of
            # guest_prepare.sh): OPPO's fluid cloud stays off while this global
            # says unsupported, as the Fold8 runtime of pull request #2 found.
            if [ \"${ONEOS_GUEST_STOCK_FEATURES:-1}\" = 1 ] &&
               timeout 10 $BB nsenter -t \$PID -m /system/bin/sh -c '[ -f /my_stock/etc/extension/com.oplus.oplus-feature.xml ]' 2>/dev/null; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global fluid_cloud_not_support 0 && echo '[UI Activator] Live Alerts: fluid_cloud_not_support 0'
            fi
            # Circle to Search (0.4.38): the global builds wire it to Google
            # (contextual_search_package) but leave OPPO's press and hold on the
            # gesture handle or home button off until their setup turns it on, which
            # the guest skips (F8U test12: isCircleToSearchGestureEnable false,
            # oplus_gesture_handle_cui_enable 0). Once per stage, where the image has
            # the feature, so a later choice in Settings stays.
            if [ ! -e $STAGE/data/oneos_cts_default ] && [ ! -L $STAGE/data/oneos_cts_default ] &&
               timeout 10 $BB nsenter -t \$PID -m /system/bin/sh -c 'ls /my_product/etc/extension/feature_contextualsearch_*.xml' >/dev/null 2>&1; then
                for k in oplus_gesture_handle_cui_enable oplus_home_button_cui_enable; do
                    timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure \$k 1
                done
                mkdir $STAGE/data/oneos_cts_default 2>/dev/null
                echo \"[UI Activator] Circle to Search: press and hold on, \$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure oplus_gesture_handle_cui_enable) (once per stage)\"
            fi
            # ColorOS Battery Health SOH: populate battery_health_current_data + battery_health_current_test_mode=1
            # from Samsung's calibrated SOH staged before container launch so BatteryHealthFragment shows real
            # Maximum Capacity (%) and hides the non-original battery warning banner.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_BATTERY_HEALTH:-1}\" = 1 ] && [ -f $STAGE/data/oneos_battery_soh ] && [ ! -L $STAGE/data/oneos_battery_soh ]; then
                BSOH=\$(cat $STAGE/data/oneos_battery_soh 2>/dev/null | tr -d ' \\t\\r\\n')
                case \"\$BSOH\" in ''|*[!0-9]*) BSOH=100 ;; esac
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system battery_health_current_data \$BSOH >/dev/null 2>&1
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system battery_health_current_test_mode 1 >/dev/null 2>&1
                echo \"[UI Activator] Battery Health: seeded Samsung SOH=\${BSOH}%\"
            fi
            # Off-screen fingerprint icon on phone movement when AOD is off (ColorOS optical UDFPS):
            # ColorOS only initializes show_fingerprint_when_screen_off=1 inside its enrollment wizard;
            # migrated One UI fingerprints left it unset (0), preventing Doze FOD-only mode when AOD is off.
            # Seed once per stage so any later user toggle in Settings is preserved.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_FOD_MOVE:-1}\" = 1 ] &&
               [ ! -e $STAGE/data/oneos_fod_offscreen_default ] && [ ! -L $STAGE/data/oneos_fod_offscreen_default ] &&
               [ -f $STAGE/data/system/oneos_fp_lhbm ] &&
               grep -q '<fingerprint ' $STAGE/data/system/users/0/settings_fingerprint.xml 2>/dev/null; then
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure show_fingerprint_when_screen_off 1 >/dev/null 2>&1
                FPUS=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure oplus_customize_fingerprint_unlock_switch 2>/dev/null)
                case \"\$FPUS\" in 0|1) ;; *) timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure oplus_customize_fingerprint_unlock_switch 1 >/dev/null 2>&1 ;; esac
                mkdir $STAGE/data/oneos_fod_offscreen_default 2>/dev/null
                echo '[UI Activator] Off-screen FOD: show_fingerprint_when_screen_off=1 seeded once'
            fi
            # 0.5.67: ColorOS's lock screen listens for a finger only with oplus_customize_fingerprint_unlock_switch=1
            # (SystemUI FingerSwitchHelper), which only its own enrolment wizard sets. The block above sets it on
            # local-HBM phones alone; the S23 FE (optical, no local HBM) kept 0 with One UI's 2 prints carried and
            # its sensor never unlocked (R2623). Once per stage on every ColorOS phone with fingerprints listed, so a
            # later switch-off in Settings stays.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_FP_UNLOCK_DEFAULT:-1}\" = 1 ] &&
               [ ! -e $STAGE/data/oneos_fp_unlock_default ] && [ ! -L $STAGE/data/oneos_fp_unlock_default ] &&
               grep -q '<fingerprint ' $STAGE/data/system/users/0/settings_fingerprint.xml 2>/dev/null; then
                FPUS=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure oplus_customize_fingerprint_unlock_switch 2>/dev/null)
                if [ \"\$FPUS\" != 1 ]; then
                    timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure oplus_customize_fingerprint_unlock_switch 1 >/dev/null 2>&1
                fi
                mkdir $STAGE/data/oneos_fp_unlock_default 2>/dev/null
                echo \"[UI Activator] Fingerprint unlock switch on once (was \${FPUS:-unset})\"
            fi
            # One UI's screen mode on every panel (0.4.38): the vendor render
            # intent recorded before the switch, as SurfaceFlinger's display color
            # setting (transaction 1023; 256 and up are vendor intents). The panels'
            # intents before and after are logged, so a session shows whether the
            # guest's own color service set them back.
            HRI=\$(cat $STAGE/host_render_intent 2>/dev/null)
            case \"\$HRI\" in
                [0-9]*)
                    B4=\$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys SurfaceFlinger 2>/dev/null | grep -o 'renderIntent=[A-Z0-9x_]*' | tr '\n' ' ')
                    # The second int (when One UI's color mode was read) is the
                    # composition color mode SurfaceFlinger then keeps.
                    HCM=\$(cat $STAGE/host_color_mode 2>/dev/null)
                    case \"\$HCM\" in [1-9]|[1-9][0-9]) ;; *) HCM=\"\" ;; esac
                    T0=\$(date +%s)
                    timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/service call SurfaceFlinger 1023 i32 \$HRI \${HCM:+i32 \$HCM} >/dev/null 2>&1
                    sleep 3
                    AF=\$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys SurfaceFlinger 2>/dev/null | grep -o 'renderIntent=[A-Z0-9x_]*' | tr '\n' ' ')
                    echo \"[UI Activator] Screen mode: One UI's render intent \$HRI asked (color mode \${HCM:-the guest's}); panels before: \$B4, after: \$AF\"
                    # 0.5.56 (A35 Exynos, PixelOS: SurfaceFlinger logged \"map unknown
                    # (DCI-P3 sRGB Full range)/(Unknown RenderIntent) to default color
                    # mode\" on every composition, 75 lines a minute idle, logd and SF
                    # CPU all session): a guest whose display has no such pairing
                    # goes back to the default setting (managed, 0). The owner's
                    # tester: 0 lines after it. ONEOS_GUEST_KEEP_RENDER_INTENT=1 keeps it.
                    if [ \"\${ONEOS_GUEST_KEEP_RENDER_INTENT:-0}\" != 1 ]; then
                        MU=\$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/logcat -d -T \"\$T0.000\" 2>/dev/null | grep -c 'map unknown .* to default color mode')
                        case \"\$MU\" in
                            ''|0) ;;
                            *) timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/service call SurfaceFlinger 1023 i32 0 >/dev/null 2>&1
                               echo \"[UI Activator] Screen mode: this display has no mode for render intent \$HRI (\$MU 'map unknown' lines in 3 s); back to the default setting\" ;;
                        esac
                    fi ;;
            esac
            # KernelSU's manager in the guest (0.4.39): One UI's own copy, staged by
            # the preflight, installed once; the guest's package manager gives it One
            # UI's app id (oneos.ksu.mgr_*), so the kernel takes it for the manager.
            # An older install with another id (before the patch) is replaced; an
            # install -r every session keeps it One UI's version (and its id).
            if [ ! -f $STAGE/data/oneos_ksu/manager ]; then
                # None staged (off by default since 0.4.39): a manager an earlier
                # session installed here keeps One UI's app id (below 15000) and the
                # kernel's trust; removed, with its data. One the user installed in
                # the guest too (0.4.41, A36 0ee8cdb1 on 0.4.40): its late load
                # (Magica) ran One UI's KernelSU boot as root in the guest, mounted
                # One UI's modules over it (every guest app died in the same idmap
                # lookup within a second) and rewrote One UI's KernelSU features
                # (adb root on, module umount off) in the shared kernel and config.
                for KP in me.weishu.kernelsu com.rifsxd.ksunext com.sukisu.ultra app.kitsusu.manager; do
                    KC=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages -U \$KP 2>/dev/null | sed -n \"s/^package:\$KP uid://p\" | head -n 1)
                    case \"\$KC\" in
                        [0-9]*)
                            timeout 30 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm uninstall --user 0 \$KP >/dev/null 2>&1
                            echo \"[UI Activator] KernelSU manager: \$KP (app id \$KC) removed from the guest; its late load would run One UI's KernelSU boot and modules here (off for this session)\" ;;
                    esac
                done
            fi
            if [ -f $STAGE/data/oneos_ksu/manager ] && [ -f $STAGE/data/oneos_ksu/manager.apk ]; then
                read KP KU < $STAGE/data/oneos_ksu/manager
                kuid() { timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages -U \$KP 2>/dev/null | sed -n \"s/^package:\$KP uid://p\" | head -n 1; }
                KC=\$(kuid)
                if [ -n \"\$KC\" ] && [ \"\$KC\" != \"\$KU\" ]; then
                    timeout 30 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm uninstall --user 0 \$KP >/dev/null 2>&1
                    echo \"[UI Activator] KernelSU manager: \$KP had app id \$KC, not One UI's \$KU; reinstalling\"
                    KC=''
                fi
                # Data dirs left by an install with another id (owner 15003 in 0.4.39
                # test1): installd refused them, the app could not write its cache and
                # its root service never listed the apps. Gone before the install, which
                # makes them again under the right id.
                for d in /data/user/0/\$KP /data/user_de/0/\$KP; do
                    o=\$(timeout 10 $BB nsenter -t \$PID -m $BB stat -c %u \$d 2>/dev/null)
                    [ -n \"\$o\" ] && [ \"\$o\" != \"\$KU\" ] && timeout 20 $BB nsenter -t \$PID -m $BB rm -rf \$d &&
                        echo \"[UI Activator] KernelSU manager: removed \$d (owner \$o, not \$KU)\"
                done
                # Its root service's main.jar, which the app writes on every start and
                # leaves read-only (0444): the next start could not open it for writing
                # (0.4.39 test3: EACCES, no app list). Removed before each start here.
                for d in /data/user/0/\$KP/cache /data/user_de/0/\$KP/cache; do
                    timeout 10 $BB nsenter -t \$PID -m $BB rm -f \$d/main.jar 2>/dev/null
                done
                KR=\$(timeout 60 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm install -r --user 0 /data/oneos_ksu/manager.apk 2>&1 | tail -n 1)
                # The app runs its own bundled ksud (lib/arm64/libksud.so), not
                # /data/adb/ksud: in 0.4.39 test1 its soft reboot stopped and started
                # services through One UI's init. That copy becomes the same wrapper.
                KL=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path \$KP 2>/dev/null | sed -n 's/^package://p' | grep '/base\\.apk$' | head -n 1)
                KL=\${KL%/base.apk}/lib/arm64/libksud.so
                KW=''
                if [ -f $STAGE/data/oneos_ksu/ksud ] && timeout 10 $BB nsenter -t \$PID -m $BB test -f \$KL &&
                   timeout 20 $BB nsenter -t \$PID -m $BB cp -f /data/oneos_ksu/ksud \$KL &&
                   timeout 10 $BB nsenter -t \$PID -m $BB chmod 755 \$KL; then
                    KW=', its libksud.so is the OneOS wrapper'
                else
                    KW=\", its libksud.so NOT wrapped (\$KL)\"
                fi
                KN=\$(kuid)
                echo \"[UI Activator] KernelSU manager: \$KP app id \$KN (One UI's \$KU)\${KR:+, install: \$KR}\$KW\"
                # A system whose framework lacks guest_ksu_manager_appid.py gives it a
                # guest id: the kernel would not take it for the manager. Not left there.
                if [ -n \"\$KN\" ] && [ \"\$KN\" != \"\$KU\" ]; then
                    timeout 30 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm uninstall --user 0 \$KP >/dev/null 2>&1
                    echo \"[UI Activator] KernelSU manager: this system's framework does not keep One UI's app id (no guest_ksu_manager_appid.py); removed again\"
                fi
            fi
            # Navigation mode belongs to ColorOS: its SystemUI sets the navbar
            # overlay and navigation_mode from secure hide_navigationbar_enable
            # (0 buttons, 2/3 gestures). Forcing AOSP's gestural overlay left that
            # key at 0 (run 28): only a gesture handle was drawn while the
            # launcher stayed in 3-button mode, so neither worked. Keep the
            # user's choice; a stage that never had the key gets gestures.
            NAVK=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure hide_navigationbar_enable 2>/dev/null)
            [ \"\$NAVK\" = null ] && $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure hide_navigationbar_enable 3 2>/dev/null
            # Window blur off once on mid-range Galaxy A and M phones (0.5.14): blur is GPU-only, and on
            # the A36 it alone missed about 240 frames in 30 s. Once per guest data (marker), so a user who
            # turns it back on (Developer options > Allow window-level blurs; Android 17: Accessibility > Color and
            # motion > Reduce blur effects, its developer toggle writing nothing in PixelOS 17) keeps it.
            # 0.5.57 (owner, A36 ColorOS: 'keep full glass enabled on a series'): ColorOS keeps window blur and gets its
            # material glass and glass edge on (system_material_blur_enable / system_material_stroke_enable), once per
            # guest data like the blur default, so a user who turns them off keeps that. Other systems as before.
            case \"\$(getprop ro.product.model)\" in SM-A*|SM-M*|SM-X51*)
                if [ -e $STAGE/rootfs/system/framework/oplus-services.jar ]; then
                    # Its own marker: ColorOS stages that already had the blur-off default get the glass once too.
                    if [ ! -f $STAGE/data/oneos_glass_default ]; then
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global disable_window_blurs 0 2>/dev/null &&
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system system_material_blur_enable 1 2>/dev/null &&
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system system_material_stroke_enable 1 2>/dev/null &&
                            touch $STAGE/data/oneos_glass_default && echo \"[UI Activator] ColorOS full glass on once (window blur, material blur and edge)\"
                    fi
                elif [ $GUEST_BLUR = 1 ] && [ ! -e $STAGE/data/oneos_blur_on_default ] && [ ! -L $STAGE/data/oneos_blur_on_default ]; then
                    # 0.5.66 (owner, A36 PixelOS 17 12-10: even with blur on): every system keeps window blur, as
                    # ColorOS since 0.5.57; the 0.5.62 GPU floor (500 MHz) carries it (A36 PixelOS with blur: launcher
                    # 6 %, SystemUI 9 % janky frames). Once per guest data, so stages that had the 0.5.14 blur-off
                    # default get blur back once and a later choice in the guest stays. mkdir, never touch: the
                    # guest can write its data and may have left a link there.
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global disable_window_blurs 0 2>/dev/null &&
                        mkdir $STAGE/data/oneos_blur_on_default 2>/dev/null && echo \"[UI Activator] window blur on once (mid-range Galaxy, as ColorOS)\"
                fi ;;
            esac
            # Nothing OS and Motorola haptics at full strength once per guest data (Nothing 0.5.15, Moto 12-20).
            # Both leave Android's vibration intensities at medium (Nothing hides the settings); Samsung's vibrator
            # HAL then plays every effect at EffectStrength MEDIUM (amplitude 6700 on the A36: owner, \"haptics feel
            # weak af\", Hello UI 17 \"very weak haptic\"). 3 = high, the HAL's STRONG. Once (marker), so the values
            # can still be changed in Settings or from adb.
            if { [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] || [ -e $STAGE/rootfs/system_ext/priv-app/SettingsMoto/SettingsMoto.apk ]; } &&
               [ ! -f $STAGE/data/oneos_haptics_default ]; then
                for k in haptic_feedback_intensity hardware_haptic_feedback_intensity notification_vibration_intensity ring_vibration_intensity alarm_vibration_intensity media_vibration_intensity; do
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system \$k 3 2>/dev/null
                done
                touch $STAGE/data/oneos_haptics_default && echo \"[UI Activator] vibration intensities at high once (Nothing OS / Motorola on Samsung's HAL: STRONG)\"
            fi
            NAVM=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure navigation_mode 2>/dev/null)
            echo \"[UI Activator] navigation: hide_navigationbar_enable=\$NAVK navigation_mode=\$NAVM\"
            case \"\$NAVK:\$NAVM\" in 0:2|2:0|3:0) echo \"[UI Activator] WARNING: ColorOS nav key and AOSP navigation_mode disagree\" ;; esac
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable android.ext.services/android.ext.services.notification.Assistant 2>/dev/null || true
            # 0.5.46 (Tab S9 FE+ d12ec9aa, ColorOS 17 Pad): ColorOS's setup (com.coloros.bootreg) arms an alarm on its
            # GuidePage that powers the device off when it sits there (GuidePage\$AlarmReceiver: \"will try to shut down\",
            # PowerManager.shutdown); it fired 13 and 16 min into two sessions and OneOS, as asked, powered the tablet off.
            # That receiver is turned off; the setup itself stays. ONEOS_GUEST_BOOTREG_ALARM=1 keeps it.
            if [ \"${ONEOS_GUEST_BOOTREG_ALARM:-0}\" != 1 ] &&
               $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable 'com.coloros.bootreg/com.coloros.bootreg.settings.activity.GuidePage\$AlarmReceiver' >/dev/null 2>&1; then
                echo \"[UI Activator] ColorOS setup: its power-off alarm (GuidePage\\\$AlarmReceiver) disabled\"
            fi
            # 0.5.56 (owner, A36 Evolution X: why the Dolby Atmos app is crashing; hide it): Evolution X's own Dolby app
            # (org.lunaris.dolby) drives the Xiaomi phone's Dolby engine (effect type ec7178ec-...), which a Galaxy does not
            # have: Cannot initialize effect engine ... Error: -3, at every start. Samsung's Dolby (DAX3) is set from OneOS's
            # Sound effects; that app and its Settings entry are turned off. ONEOS_GUEST_KEEP_LUNARIS_DOLBY=1 keeps them.
            if [ \"${ONEOS_GUEST_KEEP_LUNARIS_DOLBY:-0}\" != 1 ] &&
               $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path org.lunaris.dolby >/dev/null 2>&1; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 org.lunaris.dolby >/dev/null 2>&1 &&
                    echo \"[UI Activator] Evolution X Dolby app (Xiaomi's Dolby engine, not on a Galaxy) turned off; Dolby is OneOS Sound effects\"
            fi
            # 0.5.48 (owner, S25 Ultra d55b55c3 on 0.5.44): One UI 9.5 froze the whole phone seconds after its setup's
            # Bixby step (Bixby voice wake-up being set up); the chip's watchdog restarted it (TZBSP_ERR_FATAL_NON_SECURE_WDT).
            # Bixby and its voice wake-up are turned off in the guest on the S25 Ultra (Snapdragon); ONEOS_GUEST_BIXBY=1 keeps them.
            # 0.5.55: the S26 Ultra too (S948U1 f7b268a3, 0.5.50: the same TZBSP_ERR_FATAL_NON_SECURE_WDT reset ~6.5 min into
            # One UI 9.5's setup, twice in a row).
            # 0.5.56: the Snapdragon S22 family too (SM8450; pull request #423, nafta121: the same ADSP sound-model reset).
            if case \"${ONEOS_PROFILE:-}\" in s-ultra-8750|s-ultra-8850|s-8450|s-plus-8450|s-ultra-8450|s-ultra-8450-jp|s-8450-jp|s-8450-dcm|s-ultra-8450-dcm|s-fe-8450) true ;; *) false ;; esac &&
               [ \"${ONEOS_GUEST_BIXBY:-0}\" != 1 ]; then
                for bx in com.samsung.android.bixby.wakeup com.samsung.android.bixby.agent; do
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \$bx >/dev/null 2>&1 &&
                        echo \"[UI Activator] ${ONEOS_PROFILE:-}: \$bx turned off (Bixby voice wake-up froze the S25 and S26 Ultra)\"
                done
            fi
            # Fallback for a staged /data that had no settings files to seed, before
            # HOME: a fresh stage has none. Pixel's two setup wizards (ColorOS has
            # none) would take that first boot and wait for Google services.
            # With Google services presented (guest_prepare.sh wrote
            # data/oneos_gms_present) neither the keys nor the wizards are touched:
            # Pixel's setup wizard runs (HOME is the wizard while the stage is not
            # provisioned), sets both keys and turns itself off when it finishes
            # (it can be skipped without an account), and the stage keeps that.
            # 0.5.61 (S22 Ultra Evolution X e9860f77, evoxtest4): on a One UI 8 phone (data/oneos_a17_on_a16) Pixel's
            # setup wizard died on its first page (requires Theme.MaterialComponents), then a black screen: there
            # the keys are set and the wizards turned off as without Google services; the account goes in Settings.
            if [ -f $STAGE/data/oneos_gms_present ] && [ ! -f $STAGE/data/oneos_a17_on_a16 ]; then
                echo \"[UI Activator] Google services presented: setup left to the setup wizard (device_provisioned=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global device_provisioned 2>/dev/null) user_setup_complete=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure user_setup_complete 2>/dev/null))\"
            else
            for kv in 'global device_provisioned' 'secure user_setup_complete'; do
                [ \"\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get \$kv 2>/dev/null)\" = 1 ] || $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put \$kv 1
            done
            for p in com.google.android.setupwizard com.google.android.pixel.setupwizard$([ "$HOST_TAB_S9_FE" = 1 ] && echo ' org.lineageos.setupwizard'); do
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \$p >/dev/null 2>&1 && echo \"[UI Activator] \$p disabled (setup is done in the container)\"
            done
            fi
            # Run 43: the verbose Wi-Fi logging run 42 switched on for its diag_wifi
            # capture (below) was saved in the stage's WifiConfigStore.xml and put
            # debug text (frequency, BSSID, RSSI, score) under every network in the
            # setup wizard and Settings. Set on every boot, for every guest, Wi-Fi
            # on or off, before HOME so the setup wizard's Wi-Fi page never shows
            # it: disabled (which also clears what runs 42 and 43 saved) unless
            # ONEOS_WIFI_VERBOSE=1.
            # Samsung's IMS app in the guest (guest_prepare.sh, ONEOS_GUEST_SEC_IMS=1):
            # the guest's telephony is told to bind it through the carrier config
            # override, both slots, kept in the guest's carrier config store; then
            # what the package manager and the ImsResolver made of it. The marker
            # is in data the guest can write: -e and never a link (see the blur
            # marker below).
            if [ -e $STAGE/data/oneos_sec_ims ] && [ ! -L $STAGE/data/oneos_sec_ims ]; then
                # 0.4.38: ColorOS's device MMTEL ImsService is Qualcomm's org.codeaurora.ims,
                # so its ImsResolver skipped Samsung's (F8U test10: IMS registered, never used,
                # no SMS either way). test12: set-ims-service -d without -f answered true and
                # left Qualcomm's bound; the carrier config route is refused for root. Now:
                # (1) the device override with explicit features (0 emergency, 1 MMTEL);
                # (2) if neither slot binds Samsung's, a fabricated overlay of the device
                # setting config_ims_mmtel_package and a restart of the phone process, whose
                # ImsResolver reads it at start. Each step and what is bound, logged.
                G=\"timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh\"
                ims_bound() { \$G /system/bin/cmd phone ims get-ims-service -s \$1 -d -f 1 2>&1 | tr -d '\\r' | tail -1; }
                SB=0
                # 0.4.60: the phone service first (HyperOS S25 b474c339, A56 9c6b6ac3:
                # slot 0 answered \"Can't find service: phone\" and never got IMS).
                i=0; while [ \$i -lt 30 ] && ! \$G /system/bin/service check phone 2>/dev/null | grep -q ': found'; do sleep 2; i=\$((i + 1)); done
                for s in 0 1; do
                    for try in 1 2 3; do
                        o=\$(\$G /system/bin/cmd phone ims set-ims-service -s \$s -d -f 0,1 com.sec.imsservice 2>&1 | tr '\\n' ' ' | cut -c1-120)
                        case \"\$o\" in *\"find service\"*) sleep 5 ;; *) break ;; esac
                    done
                    echo \"[UI Activator] Samsung IMS: slot \$s override: \$o\"
                    b=\$(ims_bound \$s); echo \"[UI Activator] Samsung IMS: slot \$s bound: \$b\"
                    [ \"\$b\" = com.sec.imsservice ] && SB=1
                done
                if [ \$SB = 0 ]; then
                    \$G /system/bin/cmd overlay fabricate --target android --name OneOSImsMmtel android:string/config_ims_mmtel_package string com.sec.imsservice >/dev/null 2>&1
                    echo \"[UI Activator] Samsung IMS: device setting overlay: \$(\$G /system/bin/cmd overlay enable --user 0 com.android.shell:OneOSImsMmtel 2>&1 | tr '\\n' ' ' | cut -c1-120)\"
                    PP=\$(\$G /system/bin/pidof com.android.phone 2>/dev/null)
                    [ -n \"\$PP\" ] && \$G /system/bin/kill -9 \$PP 2>/dev/null
                    sleep 15
                    for s in 0 1; do
                        \$G /system/bin/cmd phone ims set-ims-service -s \$s -d -f 0,1 com.sec.imsservice >/dev/null 2>&1
                        echo \"[UI Activator] Samsung IMS: slot \$s bound after the phone restart: \$(ims_bound \$s)\"
                    done
                fi
                echo \"[UI Activator] Samsung IMS: package \$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path com.sec.imsservice 2>/dev/null | head -1 | cut -c9-)\"
                echo \"[UI Activator] Samsung IMS: mmtel override \$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd phone cc get-value -s 0 config_ims_mmtel_package_override_string 2>/dev/null | tail -1)\"
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys phone 2>/dev/null | grep -iE -m 6 'ImsResolver|imsservice|MmTel' | sed 's/^/[UI Activator] Samsung IMS: /'
                # 0.4.39 (S25U AT&T report): One UI's telephony broadcasts
                # android.intent.action.ISIM_LOADED once the SIM's ISIM files are read;
                # the guest's AOSP telephony never does. Samsung IMS checks the ISIM once
                # at SIM LOADED (0.46 s before the guest had read the IMPU), then waits
                # for that broadcast forever: no registration, no calls or SMS on carriers
                # with an ISIM. Sent here per slot with a loaded SIM, three times; IMS
                # ignores it for a SIM without an ISIM app or once its ISIM is loaded.
                ( for w in 10 30 90; do
                    sleep \$w
                    ss=\$(\$G /system/bin/getprop gsm.sim.state 2>/dev/null | tr -d '\\r')
                    for s in 0 1; do
                        st=\$(echo \"\$ss\" | cut -d, -f\$((s + 1)))
                        [ \"\$st\" = LOADED ] || continue
                        \$G /system/bin/am broadcast -a android.intent.action.ISIM_LOADED --ei phone \$s >/dev/null 2>&1
                        echo \"[UI Activator] Samsung IMS: slot \$s ISIM_LOADED sent (after a \$w s wait)\"
                    done
                done ) &
            else
                # Samsung IMS off: the device setting overlay of an earlier session goes.
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay disable --user 0 com.android.shell:OneOSImsMmtel >/dev/null 2>&1
            fi
            if [ $WIFI_VERBOSE = 1 ]; then WV=enabled; else WV=disabled; fi
            timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd wifi set-verbose-logging \$WV >/dev/null 2>&1
            echo \"[UI Activator] wifi: verbose logging \$WV -> \$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd wifi is-verbose-logging 2>&1 | head -1)\"
            # Window-level blur (run 44, owner): guest_props.sh tells SurfaceFlinger
            # blur is supported, but the Pixel kept \"Allow window-level blurs\" off
            # (Developer options) until the owner turned it on. Allowed once, on a
            # stage's first boot (a marker in the guest's data); a later choice in
            # Developer options stays. ColorOS guests and ONEOS_GUEST_BLUR=0: untouched.
            # The marker is in data the guest can write, and this shell is host
            # root: it is made with mkdir and checked with -e and -L, never with
            # touch or -f, which follow a link the guest may have left there to
            # a path in One UI's /data (an older marker, a file, still counts).
            if [ $GUEST_OPLUS = 0 ] && [ -L $STAGE/data/oneos_blur_default ]; then
                echo \"[UI Activator] window blur: data/oneos_blur_default is a link, not made by OneOS; left alone\"
            elif [ $GUEST_OPLUS = 0 ] && [ $GUEST_BLUR = 1 ] && [ ! -e $STAGE/data/oneos_blur_default ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global disable_window_blurs 0 >/dev/null 2>&1 &&
                    mkdir $STAGE/data/oneos_blur_default 2>/dev/null &&
                    echo \"[UI Activator] window blur: allowed (disable_window_blurs 0, first boot of this stage)\"
            fi
            # Cache quotas (S25 Ultra session af6c2b17): installd.setAppQuota is
            # blocked in the container (guest_installd_abi.py; quotas are set on
            # One UI's /data), but StorageStatsService still worked them out
            # after app installs and storage changes and logged a stack trace
            # per app: 33464 in 10 minutes of Play Store updates. Its own
            # setting turns the calculation off. Every boot, every guest.
            CQ=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global enable_cache_quota_calculation 2>/dev/null)
            if [ \"\$CQ\" != 0 ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global enable_cache_quota_calculation 0 >/dev/null 2>&1 &&
                    echo \"[UI Activator] cache quotas: calculation off (was \${CQ:-unset}; installd.setAppQuota is blocked in the container)\"
            fi
            # Doze timings (owner 12-11, A36 Pixel 18 off charge: notifications late): Google's Pixel config
            # overlays (Pixel 18, and the GApps AOSP systems carrying them) set device_idle inactive, sensing,
            # locating and idle-after-inactive to 15 s, so the guest was in deep Doze under a minute after the
            # screen went off with its next window 1-6 h away; a Telegram message waited 7.5 min, then arrived
            # at once with Android's own 30 min / 4 min / 30 s / 30 min (A36, live). Only when the system's
            # value is under 30 min and nothing set device_idle_constants. Every boot, every guest.
            DIN=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:integer/device_idle_inactive_to_ms 2>/dev/null)
            DIC=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global device_idle_constants 2>/dev/null)
            case \"\$DIN\" in *[!0-9]*|'') DIN='' ;; esac
            if [ -n \"\$DIN\" ] && [ \"\$DIN\" -lt 1800000 ] && { [ -z \"\$DIC\" ] || [ \"\$DIC\" = null ]; }; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global device_idle_constants inactive_to=1800000,sensing_to=240000,locating_to=30000,idle_after_inactive_to=1800000,motion_inactive_to=600000 >/dev/null 2>&1 &&
                    echo \"[UI Activator] Doze: Android's timings (deep Doze 30 min after screen off; the system's own: \${DIN} ms)\"
            fi
            # Knox's edmnativehelper, which One UI's cameraserver (shared with the
            # guest, left running) asks on every camera open. Only One UI's
            # system_server registers that name and the switch stops it, so the
            # lookup blocks libbinder's full 5 s while CameraX gives up at 3 s and
            # the first open fails (Z Flip5 and S25 reports, both images; the HAL
            # opens afterwards, so a retry sometimes worked). One UI's wrapper
            # treats an absent name as camera allowed, so this is latency, not
            # policy: a binder under the name makes the lookup immediate.
            # patches/OneOSEdmStub.java answers every code with the single plain
            # int32 1 that One UI's own service replies with, so no transaction
            # number is assumed. uid system through app_process, like the angle
            # relay; it exits with the guest. ONEOS_GUEST_EDM_STUB=1, which the app
            # sends by default since 0.4.33 (Advanced can turn it off): every
            # camera open in the 0.4.32 reports waited the 5 s (Infinity-X, Pixel
            # and ColorOS on the S23, S24/S25 Ultra, A56, A57, Z Flip5) and
            # CameraX apps gave up with ERROR_CAMERA_OPEN_TIMEOUT.
            MULTI_SFX=0
            MULTI_SW=0
            if [ \"${ONEOS_GUEST_EDM_STUB:-0}\" = 1 ] && [ -f $STAGE/OneOSEdmStub.dex ] && [ ! -L $STAGE/OneOSEdmStub.dex ]; then
                # Consolidated guest binder stub + worker JVM (edmnativehelper, CFMS, IPerformance,
                # cotaservice, oplusnetd, media.camera.worker, OneOSSoundFx, OneOSScreenWatch, OneOSAppDataWatch,
                # OneOSAppFeatureSeed).
                MULTI_FLAGS=\"--edm\"
                [ \"${ONEOS_GUEST_CFMS_STUB:-1}\" = 1 ] && MULTI_FLAGS=\"\$MULTI_FLAGS --cfms\"
                if [ $GUEST_OPLUS = 1 ]; then
                    [ \"${ONEOS_GUEST_PERF_STUB:-1}\" = 1 ] && MULTI_FLAGS=\"\$MULTI_FLAGS --perf\"
                    [ \"${ONEOS_GUEST_COTA_STUB:-1}\" = 1 ] && MULTI_FLAGS=\"\$MULTI_FLAGS --cota\"
                    [ \"${ONEOS_GUEST_OPLUSNETD_STUB:-1}\" = 1 ] && MULTI_FLAGS=\"\$MULTI_FLAGS --netd\"
                    [ \"${ONEOS_GUEST_OPLUS_APPFEATURES:-1}\" = 1 ] && MULTI_FLAGS=\"\$MULTI_FLAGS --app-features\"
                fi
                if ! timeout 10 service check media.camera.worker 2>/dev/null | grep -q ': found'; then
                    MULTI_FLAGS=\"\$MULTI_FLAGS --camera\"
                fi
                WANT_SFX=0
                WANT_SW=0
                if [ \"${ONEOS_GUEST_DOLBY:-1}\" = 1 ] && { [ ${HOST_TAB_S9_FE:-0} = 0 ] || [ -n \"${ONEOS_GUEST_DOLBY:-}\" ] || [ $GUEST_ONEUI = 0 ]; }; then
                    MULTI_FLAGS=\"\$MULTI_FLAGS --soundfx\"
                    WANT_SFX=1
                fi
                if { [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] || [ $GUEST_OPLUS = 1 ]; } && [ \"${ONEOS_GUEST_SCREEN_WATCH:-1}\" = 1 ]; then
                    MULTI_FLAGS=\"\$MULTI_FLAGS --screenwatch\"
                    WANT_SW=1
                fi
                if [ $GUEST_ONEUI = 0 ] && [ \"${ONEOS_GUEST_WIFI_QR:-1}\" = 1 ]; then
                    MULTI_FLAGS=\"\$MULTI_FLAGS --wifi-qr\"
                fi
                if [ \"${ONEOS_GUEST_APP_DATA_WATCH:-1}\" = 1 ]; then
                    MULTI_FLAGS=\"\$MULTI_FLAGS --app-data\"
                fi
                if [ \"${ONEOS_GUEST_TSP_OPT:-1}\" = 1 ]; then
                    MULTI_FLAGS=\"\$MULTI_FLAGS --tsp-opt\"
                fi
                MULTI_RUNNING=\$(ps -A -o ARGS 2>/dev/null | awk -v p=\"\$PID\" '\$1 == \"app_process\" && \$3 == \"OneOSEdmStub\" && \$4 == \"--multi\" && \$5 == p { n++ } END { print n + 0 }')
                if [ \"\$MULTI_RUNNING\" = 0 ]; then
                    ($BB nohup $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex ONEOS_CAMERA_POSTURE=$GUEST_FOLD_FORM /system/bin/app_process /system/bin OneOSEdmStub --multi \$PID \$MULTI_FLAGS > $STAGE/edm_stub.log 2>&1 </dev/null &)
                    sleep 2
                    MULTI_ALIVE=\$(ps -A -o ARGS 2>/dev/null | awk -v p=\"\$PID\" '\$1 == \"app_process\" && \$3 == \"OneOSEdmStub\" && \$4 == \"--multi\" && \$5 == p { n++ } END { print n + 0 }')
                    if [ \"\${MULTI_ALIVE:-0}\" -gt 0 ]; then
                        [ \"\$WANT_SFX\" = 1 ] && MULTI_SFX=1
                        [ \"\$WANT_SW\" = 1 ] && MULTI_SW=1
                    fi
                fi
                echo \"[UI Activator] multi stub (\$MULTI_FLAGS): \$(head -n 3 $STAGE/edm_stub.log 2>/dev/null | tr '\n' '; ' || true); edm=\$(timeout 10 service check edmnativehelper 2>&1 | tr -d '\n'); cam=\$(timeout 10 service check media.camera.worker 2>&1 | tr -d '\n')\"
                # HyperOS's gaze alert (Privacy Display: someone else is looking): Xiaomi's AON sensing
                # service stand-in (patches/OneOSAon.java, in the same dex; guest_props.sh sets
                # ro.miui.support.aon.facev2=1 so that com.xiaomi.aon asks for it). It counts faces with the
                # front camera only while HyperOS's Security app has a listener registered. HyperOS guests
                # with the class in the dex; ONEOS_GUEST_AON=0: off.
                if [ $GUEST_MIUI = 1 ] && [ \"${ONEOS_GUEST_AON:-1}\" = 1 ] && [ \"\$(getprop ro.miui.support.aon.facev2)\" = 1 ]; then
                    ($BB nohup $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAon \$PID > $STAGE/aon_stub.log 2>&1 </dev/null &)
                    sleep 2
                    echo \"[UI Activator] AON stub (HyperOS gaze alert): \$(head -n 1 $STAGE/aon_stub.log 2>/dev/null | tr -d '\n' || true)\"
                fi
                # Samsung's call mic modes (Standard, Voice focus) in HyperOS (patches/OneOSMicMode.java, in the same
                # dex): One UI's MicModeManager sets l_mic_input_control_mode (internet calls) and
                # l_mic_input_control_mode_call (cellular) in Samsung's audio HAL; a guest has no such manager and its
                # AudioFlinger drops the keys, so the other side heard the mic without Voice focus (owner, S26 Ultra).
                # The helper watches the audio mode and sends the key straight to the HAL; in an internet call it also
                # holds a silent voice track, without which the HAL does not apply the mode. Voice focus unless the
                # tile below was set to another mode. It ends by
                # itself on a phone whose audio HAL has no such key. HyperOS guests (the only system it was run on)
                # with the class in the dex; ONEOS_GUEST_MIC_MODE=0: off.
                # Every guest (S24 Ultra, Pixel 18 / EvoX / ColorOS: the far end heard the mic quiet and the room
                # loud; the HAL restarts with the guest, and only One UI's MicModeManager sends the keys again).
                # The tile below stays HyperOS-only; elsewhere the default (Voice focus, One UI's default) applies.
                if [ \"${ONEOS_GUEST_MIC_MODE:-1}\" = 1 ] && grep -q -F OneOSMicMode $STAGE/OneOSEdmStub.dex 2>/dev/null; then
                    ($BB nohup $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSMicMode \$PID > $STAGE/mic_mode.log 2>&1 </dev/null &)
                    sleep 2
                    echo \"[UI Activator] call mic mode: \$(head -n 1 $STAGE/mic_mode.log 2>/dev/null | tr -d '\n' || true)\"
                    # Its switch, a control centre tile with a long-press panel (switcher/apps/mic_tile,
                    # scripts/build-mic-tile.sh): the app keeps the choice in its own file, which the helper reads
                    # (a helper started by app_process is refused by the settings provider, so not Settings).
                    # Installed in the guest when it is not there or the staged one changed, and put among the
                    # tiles then. Until a published set lists the file a stage made by hand holds it as
                    # mictile_apk.bin (the launch refuses an .apk the set's list does not name).
                    MTA=$STAGE/OneOSMicTile.apk; [ -f \$MTA ] || MTA=$STAGE/mictile_apk.bin
                    if [ $GUEST_MIUI = 1 ] && [ -f \$MTA ] && [ ! -L \$MTA ]; then
                        MTS=\$(sha256sum \$MTA | cut -d' ' -f1)
                        if [ \"\$(cat $STAGE/data/oneos_mictile.sha 2>/dev/null)\" != \"\$MTS\" ] || ! $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path oneos.mictile >/dev/null 2>&1; then
                            cp \$MTA $STAGE/data/local/tmp/OneOSMicTile.apk && chmod 644 $STAGE/data/local/tmp/OneOSMicTile.apk &&
                                $BB timeout 60 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm install -r /data/local/tmp/OneOSMicTile.apk >/dev/null 2>&1 &&
                                echo \$MTS > $STAGE/data/oneos_mictile.sha &&
                                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/cmd statusbar add-tile oneos.mictile/.MicTileService >/dev/null 2>&1
                            rm -f $STAGE/data/local/tmp/OneOSMicTile.apk
                        fi
                        $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path oneos.mictile >/dev/null 2>&1 &&
                            echo \"[UI Activator] call mic mode: the control centre tile is ready\"
                    fi
                fi
            fi
            # HyperOS on a phone without Xiaomi's sound effects: the Sound effects entry of Settings opens Mi Sound's page
            # (com.miui.misound), which lists only the effects the phone has (Xiaomi's Dolby,
            # ro.vendor.audio.dolby.dax.support, or Mi Sound's own) and then reads the selected one; with none it
            # died on a null string at every open (owner, S26 Ultra, 2026-12-03). Settings shows the entry only
            # while that activity resolves (SettingsFeatures.isMisoundShowNeeded), so the activity is turned off.
            # Mi Cloud as well: no device id passes its check on a Galaxy, and it said so in a toast (Can't get a
            # valid device ID). ONEOS_GUEST_MI_PAGES=0: both left as they are.
            if [ $GUEST_MIUI = 1 ] && [ \"${ONEOS_GUEST_MI_PAGES:-1}\" = 1 ]; then
                if [ \"\$($BB nsenter -t \$PID -m /system/bin/getprop ro.vendor.audio.dolby.dax.support 2>/dev/null)\" != true ]; then
                    $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable com.miui.misound/com.miui.misound.HeadsetSettingsActivity >/dev/null 2>&1 &&
                        echo \"[UI Activator] Mi Sound's settings page off (this phone has no Xiaomi sound effect)\"
                fi
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.miui.cloudservice >/dev/null 2>&1 &&
                    echo \"[UI Activator] Mi Cloud off (no device id it accepts on a Galaxy)\"
            fi
            # (R2598, R2604, S23+ HyperOS): the popup Can not get a valid device ID came back from Xiaomi Cloud Backup
            # (com.miui.cloudbackup), not Mi Cloud. Its FetchCloudConfigJobService runs on the job scheduler, asks miui.telephony
            # for the IMEI and gets IllegalDeviceException (the Galaxy modem HAL has no getImei for it), and shows the popup.
            # Only that job service is turned off (pm disable, component state 2); the backup app and its settings stay.
            # Once per stage. ONEOS_GUEST_MIUI_CLOUDBACKUP_FIX=0 leaves it alone.
            if [ $GUEST_MIUI = 1 ] && [ \"${ONEOS_GUEST_MIUI_CLOUDBACKUP_FIX:-1}\" = 1 ] && [ ! -e $STAGE/data/oneos_cloudbackup_job_off ]; then
                if $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable com.miui.cloudbackup/com.miui.cloudbackup.cloudcontrol.FetchCloudConfigJobService 2>/dev/null | grep -q disabled; then
                    touch $STAGE/data/oneos_cloudbackup_job_off
                    echo \"[UI Activator] Xiaomi Cloud Backup: its device-id job (FetchCloudConfigJobService) turned off\"
                fi
            fi
            # Samsung's speaker tuning (experiment, 0.4.58). One UI's audioserver
            # runs Dolby (DAX3 with Samsung's speaker endpoint tuning), SoundBooster
            # Plus and SoundAlive on what it plays; the guest's audioserver runs
            # none of them, and ColorOS's own engine (AudioEffectCenter, effect
            # 41f6c0f4) is not in Samsung's effect HAL (reports 4933a41d, 3715fe57,
            # 30124d7e: the speaker sounds bad). patches/OneOSSoundFx.java, in the
            # same dex, puts the vendor effect HAL's Dolby on the guest's output mix
            # and holds it until the guest's system_server is gone, created again 2 s
            # after music starts so it is on the output music plays on (0.4.65).
            # On by default since 0.4.65 (F8U InfinityX run: Dolby on the music
            # output, sound much better); ONEOS_GUEST_DOLBY=0: off. Phones
            # whose effect HAL has no Dolby: it gives up after a minute, logged.
            # The Galaxy Tab S9 FE's One UI guests already run SoundAlive + Dolby_FX
            # natively: no second output-mix effect there unless ONEOS_GUEST_DOLBY=1.
            # 0.5.57: one per guest system_server. A second activator run in the same session (A36 ColorOS 12-02: 12:07 and
            # 13:13, both for system_server 16836) started a second copy; the two kept re-creating the Dolby chain (~45
            # AudioEffect log lines a second, logd at 14% CPU). Exact argv match, never a pattern the activator itself holds.
            SFX_MULTI_RUNNING=\$(ps -A -o ARGS 2>/dev/null | awk -v p=\"\$PID\" '\$1 == \"app_process\" && \$3 == \"OneOSEdmStub\" && \$4 == \"--multi\" && \$5 == p && index(\$0, \"--soundfx\") > 0 { n++ } END { print n + 0 }')
            SFX_RUNNING=\$(ps -A -o ARGS 2>/dev/null | awk -v p=\"\$PID\" '\$1 == \"app_process\" && \$3 == \"OneOSSoundFx\" && \$4 == p { n++ } END { print n + 0 }')
            if [ \"${ONEOS_GUEST_DOLBY:-1}\" = 1 ] && [ \"\$SFX_RUNNING\" = 0 ] && { [ \"\$MULTI_SFX\" = 1 ] || [ \"\${SFX_MULTI_RUNNING:-0}\" = 0 ]; } && { [ ${HOST_TAB_S9_FE:-0} = 0 ] || [ -n \"${ONEOS_GUEST_DOLBY:-}\" ] || [ $GUEST_ONEUI = 0 ]; } && [ -f $STAGE/OneOSEdmStub.dex ] && [ ! -L $STAGE/OneOSEdmStub.dex ]; then
                if [ \"\${MULTI_SFX:-0}\" != 1 ]; then
                    ($BB nohup $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSSoundFx \$PID > $STAGE/sound_fx.log 2>&1 </dev/null &)
                    sleep 3
                    echo \"[UI Activator] sound fx: \$(head -n 3 $STAGE/sound_fx.log 2>/dev/null | tr '\n' ' ' || true)\"
                fi
                # Disable AOSP MusicFX when OneOS SoundEffectsActivity handles Dolby Atmos & SoundAlive;
                # ONEOS_GUEST_DISABLE_MUSICFX=0 leaves MusicFX enabled.
                if [ \"${ONEOS_GUEST_DISABLE_MUSICFX:-1}\" = 1 ] &&
                   $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys package com.fahadali.oneos.guest 2>/dev/null | grep -q SoundEffectsActivity &&
                   $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages 2>/dev/null | grep -q '^package:com\\.android\\.musicfx\$'; then
                    $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.android.musicfx >/dev/null 2>&1 &&
                        echo \"[UI Activator] sound fx: disabled com.android.musicfx (OneOS SoundEffectsActivity handles equalizer)\"
                fi
                # ColorOS AudioEffectCenter's AudioxService retries creating OPPO AudioX effect
                # 41f6c0f4 every 3 s forever (absent from Samsung's effect HAL), waking audioserver
                # and logd continuously. OneOSSoundFx handles Samsung Dolby/SoundAlive instead;
                # disable only AudioxService with pm disable (state 2; disable-user state 3 is
                # rejected for components) and never force-stop com.oplus.persist.multimedia
                # (which also hosts OplusAtlasService). ONEOS_GUEST_DISABLE_AUDIOX_RETRY=0 leaves it alone.
                if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_DISABLE_AUDIOX_RETRY:-1}\" = 1 ] &&
                   $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages 2>/dev/null | grep -q '^package:com\\.oplus\\.audio\\.effectcenter\$'; then
                    ax_was_on=0
                    $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys activity services com.oplus.audio.effectcenter/.service.AudioxService 2>/dev/null | grep -q 'AudioxService' && ax_was_on=1
                    $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable --user 0 com.oplus.audio.effectcenter/.service.AudioxService >/dev/null 2>&1 && {
                        $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am stopservice com.oplus.audio.effectcenter/.service.AudioxService >/dev/null 2>&1 || true
                        if [ \"\$ax_was_on\" = 1 ]; then
                            for ap in \$(/system/bin/pidof com.oplus.persist.multimedia 2>/dev/null); do kill \"\$ap\" 2>/dev/null || true; done
                        fi
                        echo \"[UI Activator] sound fx: disabled com.oplus.audio.effectcenter/.service.AudioxService (stops 3 s AudioFlinger retry loop)\"
                    }
                fi
            fi
            # Screen watch (0.5.15): Nothing OS writes no power_screen_state events after boot, and ColorOS/Oplus
            # needs /data/oneos_dt2w_aod=2 during its 5 s off-screen UDFPS ring window so sec_tsp stays in live
            # touch mode (2,1) for OneOSFpTouch before returning to LPWG (1,0) for double tap to wake.
            SW_MULTI_RUNNING=\$(ps -A -o ARGS 2>/dev/null | awk -v p=\"\$PID\" '\$1 == \"app_process\" && \$3 == \"OneOSEdmStub\" && \$4 == \"--multi\" && \$5 == p && index(\$0, \"--screenwatch\") > 0 { n++ } END { print n + 0 }')
            if [ \"\${MULTI_SW:-0}\" != 1 ] && [ \"\$SW_MULTI_RUNNING\" = 0 ] && { [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] || [ $GUEST_OPLUS = 1 ]; } && [ \"${ONEOS_GUEST_SCREEN_WATCH:-1}\" = 1 ] && [ -f $STAGE/OneOSEdmStub.dex ] && [ ! -L $STAGE/OneOSEdmStub.dex ]; then
                ($BB nohup $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSScreenWatch \$PID > $STAGE/screen_watch.log 2>&1 </dev/null &)
                sleep 1
                echo \"[UI Activator] screen watch: \$(head -n 1 $STAGE/screen_watch.log 2>/dev/null || true)\"
            fi
            # HeyTap store kept off the CPU (0.5.51, owner; Fold5 ColorOS 9edcbd87: 43 C, the store app com.heytap.mall
            # used 1-2 whole cores for minutes after it left the screen, its web page still drawing). ColorOS and
            # OxygenOS: every 20 s, a store process with no store activity resumed on top (or the screen off) is
            # force-stopped; opening the store again works as usual. ONEOS_GUEST_STORE_STOP=0: off.
            if [ $GUEST_OPLUS = 1 ] && [ \"\${ONEOS_GUEST_STORE_STOP:-1}\" = 1 ]; then
                ( n=0
                  while kill -0 \$PID 2>/dev/null; do
                      sleep 20
                      pidof com.heytap.mall >/dev/null 2>&1 || continue
                      top=\$($BB timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys activity activities 2>/dev/null | grep -m 1 'topResumedActivity')
                      case \"\$top\" in *com.heytap.mall/*) continue ;; esac
                      $BB timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am force-stop com.heytap.mall >/dev/null 2>&1
                      n=\$((n + 1)); [ \$n -le 20 ] && echo \"\$(date +%T) HeyTap store stopped in the background (\$n)\" >> $STAGE/store_stop.log
                  done ) </dev/null >/dev/null 2>&1 &
                echo \"[UI Activator] HeyTap store: stopped whenever it leaves the screen (store_stop.log)\"
            fi
            # Knox provider stand-in (0.5.17), OxygenOS only: One UI's calling service died at every start
            # there (no com.sec.knox.provider2: A15, A16, A17 reports), so no SMS and no VoLTE. The guest app's
            # KnoxProviderStub answers it; it stays off in every other system. ONEOS_GUEST_KNOX_STUB=0: off.
            if [ $GUEST_OXYGEN = 1 ] && [ \"${ONEOS_GUEST_KNOX_STUB:-1}\" = 1 ]; then
                $BB timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm enable com.fahadali.oneos.guest/com.fahadali.oneos.guest.KnoxProviderStub >/dev/null 2>&1 &&
                    echo \"[UI Activator] Knox provider stand-in: on (OxygenOS)\" || echo \"[UI Activator] Knox provider stand-in: could not turn it on\"
            fi
            # Colour mode and warm/cool (0.5.17), Nothing OS only (patches/OneOSNtColor.java): Nothing writes them as
            # settings for its own display hardware, which Samsung's ignores; this applies them through SurfaceFlinger
            # (saturation for Alive, a colour matrix for the temperature). ONEOS_GUEST_NT_COLOR=0: off.
            if [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] && [ \"${ONEOS_GUEST_NT_COLOR:-1}\" = 1 ] && [ -f $STAGE/OneOSEdmStub.dex ] && [ ! -L $STAGE/OneOSEdmStub.dex ]; then
                ($BB nohup $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSNtColor \$PID > $STAGE/nt_color.log 2>&1 </dev/null &)
                sleep 1
                echo \"[UI Activator] colour: \$(head -n 1 $STAGE/nt_color.log 2>/dev/null || true)\"
            fi
            # Essential key (0.5.17), Nothing OS only: a double press of Volume Down is Nothing's Essential key
            # double click (Essential Space), the second press held a long press (record). A uinput key (scan code
            # 250, switcher/native/oneos_essential_key.c): Nothing ignores injected keys for its key gestures.
            # The power key keeps the camera. ONEOS_GUEST_ESSENTIAL_KEY=0: off.
            if [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] && [ \"${ONEOS_GUEST_ESSENTIAL_KEY:-1}\" = 1 ] && [ -x $STAGE/oneos_essential_key ] && [ ! -L $STAGE/oneos_essential_key ]; then
                ($BB nohup $STAGE/oneos_essential_key \$PID \"/system/bin/sh $STAGE/data/oneos_essential_open.sh \$PID $BB\" > $STAGE/essential_key.log 2>&1 </dev/null &)
                sleep 1
                # The guest has its own /dev (owner's A36: the key never reached Nothing): its node goes there too, as
                # the phone's input nodes are (system:input 0660, input_device), so the guest's input reader adds it.
                ekn=\$(sed -n 's/^node \(event[0-9]*\) \([0-9]*\):\([0-9]*\)\$/\1 \2 \3/p' $STAGE/essential_key.log | head -n 1)
                if [ -n \"\$ekn\" ]; then
                    set -- \$ekn
                    timeout 10 $BB nsenter -t \$PID -m /system/bin/sh -c \"[ -e /dev/input/\$1 ] || { mknod /dev/input/\$1 c \$2 \$3 && chown 1000:1004 /dev/input/\$1 && chmod 660 /dev/input/\$1 && chcon u:object_r:input_device:s0 /dev/input/\$1; }\" &&
                        echo \"[UI Activator] essential key: /dev/input/\$1 made in the guest\" || echo \"[UI Activator] essential key: could not make /dev/input/\$1 in the guest\"
                fi
                echo \"[UI Activator] essential key: \$(grep -v '^node ' $STAGE/essential_key.log 2>/dev/null | head -n 1)\"
            fi
            uia_pkgs=''
            if [ $GUEST_OPLUS = 1 ] || [ \"\$(getprop ro.soc.manufacturer)\" != QTI ]; then
                uia_pkgs=\$($BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages 2>/dev/null || true)
            fi
            # PhoneManager's IdleOptimizeProvider has android:multiprocess=\"true\" so Android loads it inside
            # com.coloros.phonemanager; on non-OPPO Build.BRAND it reads OplusOSVERSION == -1 (<23) and calls
            # Process.killProcess(myPid()) 5 s later (crashing Settings -> About -> Tidal Architecture -> Super
            # Computing ~2 s after its 3 s spinner ends). Disabling only the provider stops the 5 s kill cleanly.
            # ONEOS_GUEST_FIX_PHONEMANAGER_KILL=0 leaves it enabled.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_FIX_PHONEMANAGER_KILL:-1}\" = 1 ] &&
               printf '%s\n' \"\$uia_pkgs\" | grep -qx 'package:com.coloros.phonemanager'; then
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable --user 0 com.coloros.phonemanager/com.oplus.phonemanager.idleoptimize.IdleOptimizeProvider >/dev/null 2>&1 &&
                    echo '[UI Activator] phonemanager: disabled IdleOptimizeProvider (stops 5 s self-kill on non-OPPO brand)'
            fi
            # QCOM-only ModemAci components inside com.oplus.subsys alarm-wake continuously trying to reach absent
            # vendor.oplus.hardware.rpmh.V2_0.IRpmh on Exynos/MediaTek hosts (OplusLinkBoostAccService stays intact).
            # ONEOS_GUEST_DISABLE_QCOM_MODEMACI=0 leaves them enabled.
            if [ $GUEST_OPLUS = 1 ] && [ \"\$(getprop ro.soc.manufacturer)\" != QTI ] && [ \"${ONEOS_GUEST_DISABLE_QCOM_MODEMACI:-1}\" = 1 ] &&
               printf '%s\n' \"\$uia_pkgs\" | grep -qx 'package:com.oplus.subsys'; then
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable --user 0 com.oplus.subsys/.nhs.modemaci.ModemAciAlarmHostReceiver >/dev/null 2>&1 || true
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable --user 0 com.oplus.subsys/.nhs.modemaci.ModemAciMessengerHostService >/dev/null 2>&1 &&
                    echo '[UI Activator] oplus subsys: disabled QCOM RPMh ModemAciAlarmHostReceiver and ModemAciMessengerHostService'
            fi
            # QCOM-only workloadclassifier wakes on every APP_LAUNCH on non-Qualcomm hosts; ONEOS_GUEST_DISABLE_QTI_WLC=0 keeps it.
            if [ \"\$(getprop ro.soc.manufacturer)\" != QTI ] && [ \"${ONEOS_GUEST_DISABLE_QTI_WLC:-1}\" = 1 ] &&
               printf '%s\n' \"\$uia_pkgs\" | grep -qx 'package:com.qualcomm.qti.workloadclassifier'; then
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.qualcomm.qti.workloadclassifier >/dev/null 2>&1 &&
                    echo '[UI Activator] workloadclassifier: disabled com.qualcomm.qti.workloadclassifier (non-QTI host)'
            fi
            # Crash loops in every session of these guests (12-17 report sweep): OPPO's updater com.oplus.ota looks for
            # update_engine, which a guest has none of (IllegalStateException: Failed to find update_engine, 21-23 times
            # a session, A56 ColorOS b11ccea3/9d09758f); Google's hotword enrollment stubs hotwordenrollment.okgoogle and
            # .xgoogle die at start (ClassNotFoundException ...EnrollmentUtil, ColorOS A24/A16 4G/M17, Pixel 18 A26).
            # A guest updates through OneOS, never OTA. ONEOS_GUEST_DISABLE_CRASHERS=0 keeps them.
            if [ \"${ONEOS_GUEST_DISABLE_CRASHERS:-1}\" = 1 ]; then
                for cp in com.oplus.ota com.android.hotwordenrollment.okgoogle com.android.hotwordenrollment.xgoogle; do
                    if printf '%s\n' \"\$uia_pkgs\" | grep -qx \"package:\$cp\"; then
                        $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \"\$cp\" >/dev/null 2>&1 &&
                            echo \"[UI Activator] \$cp disabled (crash loop in a guest)\"
                    fi
                done
            fi
            # QTI-only services inside ColorOS guests: useless on non-Qualcomm hosts (avoid missing QMI/DPM IPC and RAM waste).
            # Host QCA BT/Wi-Fi packages are never touched. ONEOS_GUEST_DISABLE_QTI_PKGS=0 keeps them.
            if [ \"\$(getprop ro.soc.manufacturer)\" != QTI ] && [ \"${ONEOS_GUEST_DISABLE_QTI_PKGS:-1}\" = 1 ]; then
                for qp in com.qti.dpmserviceapp com.qualcomm.qti.xrcb com.qualcomm.qti.xrvd.service com.qti.dcf vendor.qti.data.ntnsatapp com.qualcomm.qti.powersavemode vendor.qti.frameworks.utils vendor.qti.imsdatachannel com.qualcomm.wfd.service; do
                    if printf '%s\n' \"\$uia_pkgs\" | grep -qx \"package:\$qp\"; then
                        $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \"\$qp\" >/dev/null 2>&1 && {
                            if [ \"\$qp\" = com.qti.dpmserviceapp ]; then
                                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am force-stop com.qti.dpmserviceapp >/dev/null 2>&1 || true
                                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am stopservice com.qti.dpmserviceapp/.dataservices >/dev/null 2>&1 || true
                            fi
                            echo \"[UI Activator] qti trim: disabled \$qp (non-QTI host)\"
                        }
                    fi
                done
            fi
            # Safe Oplus telemetry/OTA background services; keeps athena/deepthinker/colorfulengine/aiunit/metis/pantanal.ums/obrain/cosa intact.
            # ONEOS_GUEST_TRIM_OPLUS_BLOAT=0 keeps them; ONEOS_GUEST_TRIM_HEYTAP=1 also trims HeyTap telemetry/cloud/accessory.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_TRIM_OPLUS_BLOAT:-1}\" = 1 ]; then
                for op in com.oplus.olc com.oplus.sau com.oplus.sauhelper com.oplus.romupdate com.oplus.powermonitor com.heytap.mcs com.heytap.pictorial; do
                    if printf '%s\n' \"\$uia_pkgs\" | grep -qx \"package:\$op\"; then
                        $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \"\$op\" >/dev/null 2>&1 &&
                            echo \"[UI Activator] oplus trim: disabled \$op\"
                    fi
                done
            fi
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_TRIM_HEYTAP:-0}\" = 1 ]; then
                for hp in com.heytap.htms com.heytap.cloud com.heytap.accessory; do
                    if printf '%s\n' \"\$uia_pkgs\" | grep -qx \"package:\$hp\"; then
                        $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \"\$hp\" >/dev/null 2>&1 &&
                            echo \"[UI Activator] heytap trim: disabled \$hp\"
                    fi
                done
            fi
            # ColorOS Settings Quick look / Bystryi prosmotr intro card (tips_os_introduction):
            # OplusOperationManual's OSEventReceiver inserts tips_os_introduction into Settings'
            # settings-outward.db (target TipsWebActivity, which spins forever without OPPO cloud/HAL).
            # Disabling OSEventReceiver prevents re-insertion, and disabling TipsWebActivity causes
            # Settings' MessageEntryController.getMessageEntries() (isIntentSupport == false) to hide
            # and purge any existing tips_os_introduction row automatically. ONEOS_GUEST_HIDE_OS_INTRO=0 keeps it.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_HIDE_OS_INTRO:-1}\" = 1 ] &&
               $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages 2>/dev/null | grep -q '^package:com\\.coloros\\.operationManual\$'; then
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable --user 0 com.coloros.operationManual/com.oplus.operationManual.card.os.recommend.settings.OSEventReceiver >/dev/null 2>&1 || true
                $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable --user 0 com.coloros.operationManual/com.oplus.operationManual.business.tips.activity.TipsWebActivity >/dev/null 2>&1 &&
                    echo '[UI Activator] os intro card: disabled OplusOperationManual OSEventReceiver and TipsWebActivity'
            fi
            # Density and fold line of the inner panel (run 43), before HOME so the
            # setup wizard starts with them. With no init of its own the guest
            # takes ro.sf.lcd_density from the property area it shares with One
            # UI: Samsung's 480, so the 2256 px inner panel was 752 dp wide
            # (sw752), under the 840 dp Pixel's setup wizard needs for its
            # two-pane layouts (w840dp-h900dp sucTwoPaneLayoutStyle), and text was
            # about 14% over size on this 421 ppi panel. That prop (and
            # ro.config.density_override) is One UI's, so the guest gets a forced
            # density instead, kept per panel in the stage (display_settings.xml,
            # settings_secure): auto = the largest multiple of 20 that keeps the
            # short side at 840 dp (2256 px: 420, 859x954 dp), only if that is at
            # least 90% of the panel's real dpi and under the base density. Set
            # only while display 0 is the inner panel (after a folded start it is
            # the cover: the next session sets it), and never over a size chosen
            # in the guest (display_density_forced set). The cover keeps 480,
            # except after a folded start of a later session: WindowManagerService
            # gives display 0 (then the cover) display_density_forced at boot,
            # until the first lid event applies each panel's own (the fold test
            # logs the density at each event).
            # ONEOS_GUEST_DENSITY=off|auto|<dpi>. Google Calculator stays as it
            # is in portrait (sw600dp layout, as on a real Pixel Fold); its wide
            # pad is landscape-only.
            # Fold line: Pixel's product overlay gives WM Extensions yogi's own
            # hinge, fold-[1038,0,1038,2152], which fails its full-height check
            # here (WindowLayoutComponentImpl, 7 times), so apps saw no
            # FoldingFeature. Settings.Global display_features comes first
            # (RawFoldingFeatureProducer): the inner panel's middle line in its
            # rotation-0 coordinates, fold-[1128,0,1128,2504], with -flat because
            # the guest's hinge state cannot be trusted yet (run 41's fold test:
            # HALF_OPENED 3 s after a flat unfold would give apps a tabletop
            # layout). ONEOS_GUEST_POSTURE=live leaves the posture to the hinge.
            # The cover's 1080x2520 windows fail the full-height check: no feature.
            # Not for ColorOS: its fold pages (Wallpapers grid overlay, compact
            # window mode) were tuned at the density it has, and none of this was
            # seen there.
            if [ \"\$(cat $STAGE/data/oneos_fold_mode 2>/dev/null)\" = layout ] && [ $GUEST_FOLD_FORM = 1 ] && [ $GUEST_OPLUS = 1 ]; then
                echo '[UI Activator] density and fold line: left to ColorOS'
            elif [ \"\$(cat $STAGE/data/oneos_fold_mode 2>/dev/null)\" = layout ] && [ $GUEST_FOLD_FORM = 1 ]; then
                IN=\$(cat $STAGE/data/oneos_inner_display 2>/dev/null)
                case \"\$IN\" in ''|*[!0-9]*) IN=none ;; esac
                # DisplayDeviceInfo{\"Built-in Screen\": uniqueId=\"local:<id>\", 2256 x 2504, ..., density 480, 421.34116 x 421.20264 dpi, ...}
                L=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null | grep -m1 \"DisplayDeviceInfo.*uniqueId=.local:\$IN.,\")
                W=\$(echo \"\$L\" | sed -n 's/.*uniqueId=.local:[0-9]*., \([0-9]*\) x \([0-9]*\), .*/\1/p')
                H=\$(echo \"\$L\" | sed -n 's/.*uniqueId=.local:[0-9]*., \([0-9]*\) x \([0-9]*\), .*/\2/p')
                BD=\$(echo \"\$L\" | sed -n 's/.*, density \([0-9]*\), \([0-9]*\)[.0-9]* x [.0-9]* dpi.*/\1/p')
                XDPI=\$(echo \"\$L\" | sed -n 's/.*, density \([0-9]*\), \([0-9]*\)[.0-9]* x [.0-9]* dpi.*/\2/p')
                if [ -n \"\$W\" ] && [ -n \"\$H\" ] && [ -n \"\$BD\" ] && [ -n \"\$XDPI\" ]; then
                    if [ \$W -lt \$H ]; then S=\$W; else S=\$H; fi
                    D=$GUEST_DENSITY
                    [ \$D = auto ] && D=\$((S * 160 / 840 / 20 * 20))
                    CUR=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure display_density_forced 2>/dev/null)
                    AUTO=\$(cat $STAGE/data/oneos_auto_density 2>/dev/null)
                    if [ \$D = off ]; then
                        echo \"[UI Activator] density: left at base \$BD (ONEOS_GUEST_DENSITY=off)\"
                    elif [ -n \"\$CUR\" ] && [ \"\$CUR\" != null ] && [ -n \"\$AUTO\" ] && [ \"\$CUR\" != \"\$AUTO\" ]; then
                        echo \"[UI Activator] density: \$CUR kept (chosen in the guest; this panel wants \$D, base \$BD)\"
                    elif [ -L $STAGE/data/oneos_auto_density ]; then
                        echo \"[UI Activator] density: data/oneos_auto_density is a link, not made by OneOS; left at base \$BD\"
                    # Only ever lowered from a real base (One UI's shared 480): a base under 80% of the
                    # panel's dpi is SurfaceFlinger's 213 fallback on a fold without ro.sf.lcd_density
                    # (11-19 report 080a3fee, Z Fold7: inner 1968x2184 at 367 dpi ran at 213, sw1478dp),
                    # and is raised to the panel's 840 dp density like any other.
                    elif [ $GUEST_DENSITY = auto ] && { [ \$((D * 10)) -lt \$((XDPI * 9)) ] || { [ \$D -ge \$BD ] && [ \$((BD * 10)) -ge \$((XDPI * 8)) ]; }; }; then
                        echo \"[UI Activator] density: left at base \$BD (inner \${W}x\${H} at \$XDPI dpi too small for 840 dp: \$D)\"
                    elif ! $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | grep -q -x \"Physical size: \${W}x\${H}\" && [ $GUEST_VIVO = 0 ]; then
                        echo \"[UI Activator] density: not set, display 0 is not the inner panel (started folded); the next session sets it\"
                    elif ! $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | grep -q -x \"Physical size: \${W}x\${H}\"; then
                        # vivo OriginOS started folded (the owner uses it on the cover): at
                        # boot WindowManagerService gave the cover display_density_forced,
                        # the inner panel's (twelfth CN run: cover 420 after every fold),
                        # and a first session left the inner panel at its base 480. The
                        # cover's density OneOS set goes back to its base, and the inner
                        # panel gets its own at the first unfold (each panel keeps its own
                        # in display_settings.xml). A density chosen in the guest stays.
                        CD=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>/dev/null | sed -n 's/^Override density: \\([0-9]*\\)$/\\1/p' | head -n 1)
                        if [ -n \"\$CD\" ] && [ \"\$CD\" = \"\$AUTO\" ]; then
                            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density reset -d 0 >/dev/null 2>&1
                            echo \"[UI Activator] density: started folded, the cover's \$CD (the inner panel's) reset -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>&1 | tr '\\n' ' ')\"
                        fi
                        ( i=0
                          while [ \$i -lt 600 ]; do
                              sleep 2; i=\$((i + 1))
                              $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | grep -q -x \"Physical size: \${W}x\${H}\" || continue
                              $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density \$D -d 0 >/dev/null 2>&1
                              echo \$D > $STAGE/data/oneos_auto_density
                              echo \"[UI Activator] density: \$D on the inner panel at the first unfold -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>&1 | tr '\\n' ' ')\"
                              exit 0
                          done
                          echo '[UI Activator] density: not unfolded in 20 minutes; the next session sets it' ) &
                    else
                        # The density first: with a leading -d, wm only prints it.
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density \$D -d 0 >/dev/null 2>&1
                        echo \$D > $STAGE/data/oneos_auto_density
                        echo \"[UI Activator] density: \$D (inner \${W}x\${H}, xdpi \$XDPI, base \$BD, was \${CUR:-unforced}) -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>&1 | tr '\n' ' ')\"
                    fi
                    F=\"fold-[\$((W / 2)),0,\$((W / 2)),\$H]\"
                    [ $GUEST_POSTURE_LIVE = 1 ] || F=\"\$F-flat\"
                    CF=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global display_features 2>/dev/null)
                    [ \"\$CF\" = \"\$F\" ] || $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put global display_features \"\$F\" 2>/dev/null
                    echo \"[UI Activator] fold line: display_features \$CF -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global display_features 2>/dev/null)\"
                else
                    echo \"[UI Activator] density and fold line: inner panel \$IN not found in dumpsys display, left alone\"
                fi
            else
                # A bar phone or flip (ONEOS_GUEST_FORM=phone): One UI's dp scale
                # (host_display, from the switch). Where the guest runs the panel at its
                # full width, One UI's density x physical / One UI's width keeps One
                # UI's dp width there (S25 Ultra at FHD+: 450 x 1440 / 1080 = 600,
                # 384 dp, where the shared 450 gave 512 dp). On a phone One UI runs
                # at full width it is One UI's own density (Screen zoom included).
                # A density chosen in the guest stays: data/oneos_auto_density holds
                # the one OneOS set, a forced density that differs is the user's.
                HUD=\$(sed -n 's/^density=\([0-9]*\) .*/\1/p' $STAGE/host_display 2>/dev/null)
                HW=\$(sed -n 's/.* width=\([0-9]*\) .*/\1/p' $STAGE/host_display 2>/dev/null)
                HP=\$(sed -n 's/.* physical=\([0-9]*\)$/\1/p' $STAGE/host_display 2>/dev/null)
                GW=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: \([0-9]*\)x[0-9]*$/\1/p' | head -n 1)
                # The width the guest runs the panel at, for the next start's HyperOS base density
                # (guest_props.sh: One UI at FHD+ on a QHD panel, whole panel or One UI's width).
                case \"\$GW\" in ''|*[!0-9]*) ;; *) [ -L $STAGE/data/oneos_guest_width ] || echo \$GW > $STAGE/data/oneos_guest_width ;; esac
                case \"\$HUD:\$HW:\$HP:\$GW\" in
                    *[!0-9:]*|:*|*::*|*:)
                        echo \"[UI Activator] density: One UI's scale not recorded (\${HUD:-?} at \${HW:-?} of \${HP:-?} px, guest \${GW:-?} px), left at base\" ;;
                    *)
                        D=\$(( (HUD * GW + HW / 2) / HW ))
                        CUR=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure display_density_forced 2>/dev/null)
                        AUTO=\$(cat $STAGE/data/oneos_auto_density 2>/dev/null)
                        # The guest at another width than the whole panel (0.4.90; up to
                        # 0.4.89 it was left at the image's base density): the same panel
                        # in another mode when the shape is the main panel's
                        # (host_panel_size, within 1 %), and One UI's dp width is kept the
                        # same way (One UI at FHD+ and the guest too: One UI's own
                        # density). Any other display 0 is not this panel.
                        GWN=''; GSHAPE=1; GDH=''
                        if [ \$GW != \$HP ]; then
                            GDH=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: [0-9]*x\([0-9]*\)$/\1/p' | head -n 1)
                            GSHAPE=\$(awk -v w=\"\$GW\" -v h=\"\$GDH\" -v s=\"\$(cat $STAGE/host_panel_size 2>/dev/null)\" 'BEGIN { n = split(s, p, \" \"); d = w * p[2] - h * p[1]; if (d < 0) d = -d; print (n == 2 && h ~ /^[0-9]+\$/ && h + 0 > 0 && p[1] + 0 > 0 && d * 100 <= h * p[1]) ? 1 : 0 }')
                            GWN=\", which the guest runs at \$GW px,\"
                        fi
                        if [ \"\$GSHAPE\" != 1 ]; then
                            echo \"[UI Activator] density: guest display 0 is \${GW}x\${GDH:-?}, not the shape of One UI's panel (\$HP px wide, \$(cat $STAGE/host_panel_size 2>/dev/null | tr ' ' 'x')); left at base\"
                        elif [ $GUEST_OPLUS = 1 ]; then
                            # ColorOS's Settings puts its Display size back at every boot
                            # (SettingsReceiver -> restoreScreenZoomSettings): the entry at
                            # Settings.System display_density_index_manual in settingslib's list
                            # around the base density (Small at 0.85x, Default, up to three steps
                            # to 1.5x or 320 dp, each rounded down to an even dpi), unless the
                            # density already is that entry. One UI's exact scale is off that list,
                            # so it was undone at the next boot and set again by this (0.4.55
                            # reports: the size changed at every boot, whatever was chosen). OneOS
                            # takes the entry nearest One UI's scale and saves its index (and in
                            # data/oneos_auto_density_index); an index saved since is the user's
                            # (the Display size slider) and stays. Before 0.4.57 there was no
                            # index file: an unset index or Default's counts as not chosen.
                            GH=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: [0-9]*x\([0-9]*\)$/\1/p' | head -n 1)
                            BD=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>/dev/null | sed -n 's/^Physical density: \([0-9]*\)$/\1/p' | head -n 1)
                            MAN=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system display_density_index_manual 2>/dev/null)
                            case \"\$MAN\" in ''|*[!0-9]*) MAN= ;; esac
                            MARK=\$(cat $STAGE/data/oneos_auto_density_index 2>/dev/null)
                            # \"<Default's index> <nearest index> <its dpi> <list>\"
                            ZL=\$(awk -v b=\"\$BD\" -v w=\"\$GW\" -v h=\"\$GH\" -v d=\"\$D\" 'BEGIN {
                                if (b !~ /^[0-9]+\$/ || w !~ /^[0-9]+\$/ || h !~ /^[0-9]+\$/ || b + 0 == 0) exit
                                m = (w + 0 < h + 0) ? w : h
                                mx = int(160 * m / 320) / b; if (mx > 1.5) mx = 1.5; if (mx < 1) mx = 1
                                nl = int((mx - 1) / 0.09); if (nl > 3) nl = 3
                                n = 0; v[n++] = int(b * 0.85 + 0.001); v[0] -= v[0] % 2
                                v[n++] = b + 0
                                for (i = 1; i <= nl; i++) { x = int(b * (1 + i * (mx - 1) / nl) + 0.001); v[n++] = x - x % 2 }
                                k = 0; for (i = 1; i < n; i++) if ((v[i] - d) ^ 2 < (v[k] - d) ^ 2) k = i
                                s = v[0]; for (i = 1; i < n; i++) s = s \",\" v[i]
                                print 1, k, v[k], s
                            }')
                            DI=\$(echo \"\$ZL\" | cut -d' ' -f1); K=\$(echo \"\$ZL\" | cut -d' ' -f2); VK=\$(echo \"\$ZL\" | cut -d' ' -f3); ZS=\$(echo \"\$ZL\" | cut -d' ' -f4)
                            EFF=\$CUR; case \"\$EFF\" in ''|null|*[!0-9]*) EFF=\$BD ;; esac
                            if [ -z \"\$ZL\" ]; then
                                echo \"[UI Activator] density: ColorOS Display size list not worked out (base \${BD:-?}, \${GW}x\${GH:-?}), left as it is\"
                            elif [ -n \"\$MAN\" ] && { { [ -n \"\$MARK\" ] && [ \"\$MAN\" != \"\$MARK\" ]; } || { [ -z \"\$MARK\" ] && [ \"\$MAN\" != \"\$DI\" ]; }; }; then
                                echo \"[UI Activator] density: \$EFF kept (Display size \$MAN of \$ZS chosen in ColorOS; One UI's scale gives \$D)\"
                            elif [ \$D -lt 120 ] || [ \$D -gt 640 ]; then
                                echo \"[UI Activator] density: \$D from One UI's scale is outside 120-640, left as it is\"
                            elif [ -L $STAGE/data/oneos_auto_density ] || [ -L $STAGE/data/oneos_auto_density_index ]; then
                                echo \"[UI Activator] density: data/oneos_auto_density(_index) is a link, not made by OneOS; left as it is\"
                            else
                                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system display_density_index_manual \$K 2>/dev/null
                                echo \$K > $STAGE/data/oneos_auto_density_index
                                echo \$VK > $STAGE/data/oneos_auto_density
                                [ \"\$EFF\" = \"\$VK\" ] || $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density \$VK -d 0 >/dev/null 2>&1
                                echo \"[UI Activator] density: \$VK, Display size \$K of \$ZS (One UI \$HUD at \$HW of \$HP px\$GWN gives \$D; was \$EFF, index \${MAN:-unset}) -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>&1 | tr '\n' ' ')\"
                            fi
                        elif [ -n \"\$CUR\" ] && [ \"\$CUR\" != null ] && [ \"\$CUR\" != \"\$AUTO\" ]; then
                            echo \"[UI Activator] density: \$CUR kept (chosen in the guest; One UI's scale gives \$D)\"
                        elif [ \$D -lt 120 ] || [ \$D -gt 640 ]; then
                            echo \"[UI Activator] density: \$D from One UI's scale is outside 120-640, left at base\"
                        elif [ -L $STAGE/data/oneos_auto_density ]; then
                            echo \"[UI Activator] density: data/oneos_auto_density is a link, not made by OneOS; left at base\"
                        else
                            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density \$D -d 0 >/dev/null 2>&1
                            echo \$D > $STAGE/data/oneos_auto_density
                            echo \"[UI Activator] density: \$D (One UI \$HUD at \$HW of \$HP px\${GWN%,}, \$((HW * 160 / HUD)) dp; was \${CUR:-unforced}) -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>&1 | tr '\n' ' ')\"
                        fi ;;
                esac
            fi
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/input keyevent 224
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/input keyevent 82
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am unlock-user 0
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am start -a android.intent.action.MAIN -c android.intent.category.HOME
            # Setup is marked done before boot (guest_prepare.sh), so ColorOS shows
            # its swipe keyguard; there is no credential in the guest.
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm dismiss-keyguard 2>/dev/null || true
            # The guest's updaters could hand an OTA to the phone's own
            # update_engine: ColorOS's, Pixel's factory OTA and Infinity-X's
            # Updater.
            for p in com.google.android.factoryota com.infinity.updater; do
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 \$p >/dev/null 2>&1 || true
            done
            # Pixel's Google Camera needs Tensor (libgxp.so) and its own camera tuning; on a Galaxy its photo
            # mode crashes at start (Pixel 18 on the A36, 12-05: \"static_metadata_list can not be empty\").
            # Hidden where the guest has Samsung Camera (owner, 12-05); Settings > Apps can turn it back on.
            if $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path com.sec.android.app.camera >/dev/null 2>&1 &&
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.google.android.GoogleCamera >/dev/null 2>&1; then
                echo \"[UI Activator] Google Camera hidden (Samsung Camera is the camera here)\"
            fi
            # ColorOS's updater stays enabled for its About phone banner (owner, 0.5.20: the banner went
            # with the disabled app) but without network: chain3 (OEM deny) for its uid first, enabled after;
            # if the block does not take, it is disabled as before.
            if [ $GUEST_OPLUS = 1 ]; then
                G=\"$BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh\"
                \$G /system/bin/cmd connectivity set-chain3-enabled true >/dev/null 2>&1
                \$G /system/bin/cmd connectivity set-package-networking-enabled false com.oplus.ota >/dev/null 2>&1
                if \$G /system/bin/cmd connectivity get-package-networking-enabled com.oplus.ota 2>/dev/null | grep -q ':deny'; then
                    \$G /system/bin/pm enable --user 0 com.oplus.ota >/dev/null 2>&1
                    echo \"[UI Activator] ColorOS updater: enabled, network blocked (About phone banner kept)\"
                else
                    \$G /system/bin/pm disable-user --user 0 com.oplus.ota >/dev/null 2>&1
                    echo \"[UI Activator] ColorOS updater: network block not available, disabled\"
                fi
                # 0.5.57 (owner, A36: 'hide the quick glance stuff at all boots ... it cant go away on its own'): ColorOS
                # Tips (com.coloros.operationManual) puts a 'Quick glance - Experience the latest ColorOS features' card
                # at the top of Settings that never leaves. Off at every start (fresh guest data included).
                \$G /system/bin/pm disable-user --user 0 com.coloros.operationManual >/dev/null 2>&1 &&
                    echo \"[UI Activator] ColorOS Tips off (no Quick glance card in Settings)\"
            else
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.oplus.ota >/dev/null 2>&1 || true
            fi
            # Cover panel. With the fold layout (guest_start.sh wrote
            # data/oneos_fold_mode) ColorOS's DisplayManager switches the panels
            # on the lid switch and keeps the cover off while unfolded: only log
            # what it chose. Without it the cover only mirrors the inner panel
            # and its touches go nowhere: switch it off. The inner panel is display 0.
            if [ \"\$(cat $STAGE/data/oneos_fold_mode 2>/dev/null)\" = layout ]; then
                echo \"[UI Activator] fold layout: \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_state print-state 2>&1 | head -1); \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null | grep -m1 -o 'mCurrentLayout=.*' | cut -c1-300)\"
                # What folding does (Settings > Foldable features > Screen switching,
                # system continue_using_apps_when_folded): 0 = swipe up to continue,
                # ColorOS's default, 1 = continue using, 2 = turn screen off. With 0
                # the cover asks for a swipe and locks after 3 s, and cover touch is
                # dead (run 31: cover_touch_N.txt empty), so a fold ends on a locked
                # cover; the user switched to continue using by hand at 12:03. A
                # stage set to 2 keeps it. ONEOS_GUEST_FOLD_CONTINUE=0 leaves it alone.
                # AOSP (Pixel): system fold_lock_behavior_setting, stay_awake_on_fold_key
                # = continue using, selective_stay_awake_key = swipe up (set like
                # ColorOS's 0), sleep_on_fold_key kept like ColorOS's 2.
                if [ $GUEST_OPLUS = 1 ]; then FOLDN=continue_using_apps_when_folded; else FOLDN=fold_lock_behavior_setting; fi
                FOLDK=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system \$FOLDN 2>/dev/null)
                case \"${ONEOS_GUEST_FOLD_CONTINUE:-1}:\$FOLDN:\$FOLDK\" in
                    0:*|1:continue_using_apps_when_folded:1|1:continue_using_apps_when_folded:2|1:fold_lock_behavior_setting:stay_awake_on_fold_key|1:fold_lock_behavior_setting:sleep_on_fold_key|1:fold_lock_behavior_setting:selective_stay_awake_key) ;;
                    1:continue_using_apps_when_folded:*) $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system continue_using_apps_when_folded 1 2>/dev/null ;;
                    *) $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system fold_lock_behavior_setting stay_awake_on_fold_key 2>/dev/null ;;
                esac
                echo \"[UI Activator] fold behaviour: \$FOLDN \$FOLDK -> \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system \$FOLDN 2>/dev/null)\"
            else
                for id in \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null | grep -o 'type=INTERNAL, valid=true, isActive=true, displayId=[0-9]*' | grep -o '[0-9]*\$' | sort -u); do
                    [ \"\$id\" = 0 ] && continue
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd display disable-display \$id 2>/dev/null && echo \"[UI Activator] cover display \$id switched off\"
                done
            fi
            # HyperOS's home wallpaper (run 10: only the lock screen took a new
            # one). Until the first fold state commits, about 4 s after
            # MiWallpaper binds, the display mapper shows the cover as a second
            # display (#7); when it closes, MiWallpaper's EngineServiceManager
            # drops the home engines (1 and the cover's 4) with it, and every
            # later apply finds none (requireEngineService returns null).
            # Once display 0 is the only active built-in one, its process is
            # restarted once: WallpaperManagerService rebinds a wallpaper that
            # died (it reverts to the built-in one only after a second death
            # within 10 s, or a low-memory kill) and the engines register again.
            if [ $GUEST_MIUI = 1 ]; then
                n=0
                while [ \$n -lt 30 ]; do
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null |
                        grep -o 'type=INTERNAL, valid=true, isActive=true, displayId=[0-9]*' | grep -q -v 'displayId=0\$' || break
                    n=\$((n + 1)); sleep 1
                done
                WP=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pidof com.miui.miwallpaper 2>/dev/null)
                case \"\$WP\" in
                    ''|*[!0-9]*) echo \"[UI Activator] MiWallpaper: not running (\${WP:-no pid}), left alone\" ;;
                    *)
                        kill \$WP 2>/dev/null
                        n=0; NWP=
                        while [ \$n -lt 15 ]; do
                            sleep 1; n=\$((n + 1))
                            NWP=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pidof com.miui.miwallpaper 2>/dev/null)
                            [ -n \"\$NWP\" ] && [ \"\$NWP\" != \"\$WP\" ] && break
                        done
                        echo \"[UI Activator] MiWallpaper restarted once for its home engines: pid \$WP -> \${NWP:-none after 15 s}\"
                        ;;
                esac
            fi
            # Brightness below ColorOS's minimum level (a fresh stage has 102):
            # its default, about 135 nits with the Samsung panel curve.
            # ColorOS's scale only (AOSP's screen_brightness is 0..255).
            if [ $GUEST_OPLUS = 1 ]; then
            b=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system screen_brightness 2>/dev/null)
            [ \"\${b%%.*}\" -ge 222 ] 2>/dev/null || $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system screen_brightness 4570
            # Once with the fixed panel curve: the saved value was chosen while the
            # curve was wrong (run 28: 1702 looked like ~420 nits, is ~15).
            [ -f $STAGE/data/.oneos_curve2 ] || { $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system screen_brightness 4570; touch $STAGE/data/.oneos_curve2; }
            fi
            echo \"[UI Activator] refresh: min \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system min_refresh_rate) peak \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system peak_refresh_rate); brightness \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system screen_brightness)\"
            echo '[UI Activator] Home activated!'
            # Exynos native libraries (Samsung Camera MFP30IF/MFP20/SNAP, MediaCodec):
            # guest_props.sh set ro.boot.hardware=qcom solely so ColorOS's zygote64
            # evaluated Build.IS_QCOM_PLATFORM=true and preloaded libqti_performance.so.
            # Now that zygote64, system_server, SystemUI and Home are up (inheriting the
            # preloaded library and cached Java constant), restore the host's real
            # ro.boot.hardware so Samsung Camera uses Exynos ENN NPU instead of Qualcomm
            # SNPE (libsnpe_wrapper.so not found -> 68 s Night Mode timeout).
            if [ \"${ONEOS_GUEST_RESTORE_BOOT_HW:-$GUEST_RESTORE_HW_DEF}\" = 1 ] && [ -s $STAGE/host_boot_hardware ] && [ ! -L $STAGE/host_boot_hardware ]; then
                HBHW=\$(head -n 1 $STAGE/host_boot_hardware 2>/dev/null)
                case \"\$HBHW\" in
                    ''|*[!A-Za-z0-9._-]*) echo '[UI Activator] Native hardware prop: invalid saved value, left alone' ;;
                    *)
                        \"$RP\" -n ro.boot.hardware \"\$HBHW\" 2>/dev/null
                        echo \"[UI Activator] Native hardware prop restored: ro.boot.hardware=\$HBHW (now \$(getprop ro.boot.hardware); zygote64 already preloaded libqti_performance.so)\" ;;
                esac
            fi
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_OPLUS_PERF_PROPS:-1}\" = 1 ] && [ -x \"$RP\" ]; then
                enf=\"\"
                if [ \"\$(getprop sys.gcsupression.optimize.enable)\" != 0 ]; then
                    \"$RP\" -n sys.gcsupression.optimize.enable 0 2>/dev/null && enf=\"\$enf sys.gcsupression.optimize.enable=0\"
                fi
                if [ \"\$(getprop ro.soc.manufacturer)\" != QTI ]; then
                    pl=\$(getprop persist.sys.oplus.platformlevel)
                    case \"\$pl\" in ''|*-1*)
                        \"$RP\" -n persist.sys.oplus.platformlevel c:3,g:3 2>/dev/null && enf=\"\$enf persist.sys.oplus.platformlevel=c:3,g:3\" ;;
                    esac
                    if [ \"${ONEOS_GUEST_SF_LOW_LATENCY:-1}\" = 1 ] && [ \"\$(getprop debug.sf.oplus_display_trace.enable)\" != 0 ]; then
                        \"$RP\" -n debug.sf.oplus_display_trace.enable 0 2>/dev/null && enf=\"\$enf debug.sf.oplus_display_trace.enable=0\"
                    fi
                fi
                [ -z \"\$enf\" ] || echo \"[UI Activator] ColorOS perf props enforced:\$enf\"
            fi
            # ColorOS background freezer & <=8 GB RAM cache tuning (after user 0 unlock + Home
            # activated so SettingsProvider accepts device_config writes and Athena has already
            # initialized):
            # ColorOS HANS requires OPPO's kernel hans_socket_server driver and stays inactive on
            # Samsung kernels; guest_prepare.sh bypasses CachedAppOptimizer's HANS guard so AOSP's
            # cgroup v2 freezer handles idle freezing. Halving freeze_debounce_timeout (10000->5000 ms)
            # freezes cached apps twice as fast with standard kernel BINDER_FREEZE wakeup safety, and
            # capping max_cached_processes=20 + clearing Athena's mOverrideMaxCachedProcesses (-1) on
            # <=8 GB hosts (MemTotal < 11000000 kB, vs 32/96 for 16 GB Find X9 Ultra) trims stale
            # background cache pressure. ONEOS_GUEST_LOW_RAM_TUNE=0 leaves defaults untouched.
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_LOW_RAM_TUNE:-1}\" = 1 ]; then
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_config put activity_manager_native_boot use_freezer true >/dev/null 2>&1 || true
                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_config put activity_manager_native_boot freeze_debounce_timeout 5000 >/dev/null 2>&1 || true
                FRZ_NOW=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_config get activity_manager_native_boot use_freezer 2>/dev/null | tr -d ' \\t\\r\\n')
                LM_KB=\$(awk '/^MemTotal:/ { print \$2; exit }' /proc/meminfo 2>/dev/null)
                case \"\$LM_KB\" in
                    ''|*[!0-9]*)
                        echo \"[UI Activator] Background freezer: use_freezer=\${FRZ_NOW:-?} debounce=5000 ms (AOSP cgroup v2 freezer)\" ;;
                    *)
                        if [ \"\$LM_KB\" -lt 11000000 ]; then
                            timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_config put activity_manager max_cached_processes 20 >/dev/null 2>&1 || true
                            if [ -f $STAGE/data/oneos_edm_stub.dex ] && [ ! -L $STAGE/data/oneos_edm_stub.dex ]; then
                                timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSEdmStub --set-process-limit -1 >/dev/null 2>&1 || true
                                if kill -0 \$PID 2>/dev/null; then
                                    ( sleep 30; kill -0 \$PID 2>/dev/null && timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSEdmStub --set-process-limit -1 ) >/dev/null 2>&1 </dev/null &
                                fi
                            fi
                            echo \"[UI Activator] Background freezer & RAM: use_freezer=\${FRZ_NOW:-?} debounce=5000 ms, max_cached_processes=20, process_limit=-1 (host \${LM_KB} kB)\"
                        else
                            echo \"[UI Activator] Background freezer: use_freezer=\${FRZ_NOW:-?} debounce=5000 ms (host \${LM_KB} kB, default cache limit kept)\"
                        fi ;;
                esac
            fi
            # ColorOS lock screen depth effect (0.4.60, owner; 0.4.59 A36 768c5a1d, S23
            # 77b9dfc0): SystemUI saves the cut-out subject as /data/oplus/os/deep_scenery_image*,
            # but that folder is system's and SystemUI runs as an app uid here (EACCES, \"can
            # not show deep scenery\"). The Fold8 port's fix (fold8_coloros.sh) for every
            # ColorOS: the folder searchable, the two files SystemUI's own. Links left alone.
            # The exact package (0.4.63): list packages matches by substring, and the first
            # line was another com.android.systemui.* package (A56 fda1b80b: files given to
            # uid 15004, SystemUI ran as 15142, its save still EACCES).
            if [ $GUEST_OPLUS = 1 ]; then
                su_uid=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd package list packages -U com.android.systemui 2>/dev/null | sed -n 's/^package:com[.]android[.]systemui uid://p' | head -1 | tr -dc 0-9)
                depth=$STAGE/data/oplus/os
                if [ -n \"\$su_uid\" ] && [ -d \$depth ] && [ ! -L \$depth ] && [ ! -L $STAGE/data/oplus ]; then
                    chmod 701 \$depth
                    for n in deep_scenery_image0 deep_scenery_image_secondaryDisplay0; do
                        [ ! -L \$depth/\$n ] || continue
                        [ -f \$depth/\$n ] || : > \$depth/\$n
                        $BB chown -h \$su_uid:\$su_uid \$depth/\$n && chmod 600 \$depth/\$n
                    done
                    echo \"[UI Activator] depth effect: \$depth/deep_scenery_image* for SystemUI (uid \$su_uid)\"
                else
                    echo \"[UI Activator] depth effect: left alone (SystemUI uid '\$su_uid', \$depth)\"
                fi
            fi
            if [ $GUEST_OPLUS = 1 ] && [ -x \"$RP\" ]; then
                hyg=\"\"
                if [ \"${ONEOS_GUEST_WIFI_FULLDUMP:-0}\" != 1 ]; then
                    for k in persist.sys.oplus.wifi.fulldump.enable sys.oplus.wifi.dump.enable sys.oplus.wifi.dump.needupload; do
                        if [ \"\$(getprop \$k)\" != 0 ]; then
                            \"$RP\" -n \"\$k\" 0 2>/dev/null && hyg=\"\$hyg \$k=0\"
                        fi
                    done
                fi
                if [ \"${ONEOS_GUEST_USAP_POOL:-1}\" = 1 ] && [ \"\$(getprop sys.usap.enable)\" != true ]; then
                    \"$RP\" -n sys.usap.enable true 2>/dev/null && hyg=\"\$hyg sys.usap.enable=true\"
                fi
                [ -z \"\$hyg\" ] || echo \"[UI Activator] ColorOS post-boot hygiene enforced:\$hyg\"
            fi
            if [ $GUEST_OPLUS = 1 ] && [ -f \"$STAGE/oneos_exynos_steady.sh\" ] && [ ! -L \"$STAGE/oneos_exynos_steady.sh\" ]; then
                ONEOS_GUEST_EXYNOS_PERF=\"${ONEOS_GUEST_EXYNOS_PERF:-1}\" ONEOS_GUEST_EXYNOS_PERF_STEADY=\"${ONEOS_GUEST_EXYNOS_PERF_STEADY:-0}\" /system/bin/sh \"$STAGE/oneos_exynos_steady.sh\" \"$STAGE\" \"\$BB\"
            fi
            if [ \"${ONEOS_GUEST_RESET_SAMSUNG_HYPER:-1}\" = 1 ] && [ \"\$(getprop init.svc.perfsdkserver)\" = running ]; then
                setprop ctl.stop perfsdkserver 2>/dev/null || true
                : > \"$STAGE/perfsdk_stopped\"
                echo \"[UI Activator] PerfSDK: stopped perfsdkserver restarted on boot_completed\"
            fi
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_ONETRACE:-0}\" != 1 ]; then
                ot_msg=\"\"
                if [ -x \"$RP\" ] && [ \"\$(getprop debug.oplus.systrace_enhance)\" = true ]; then
                    \"$RP\" -n debug.oplus.systrace_enhance false 2>/dev/null && ot_msg=\"systrace_enhance=false\"
                fi
                if $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages -e 2>/dev/null | grep -q '^package:com\\.oplus\\.onetrace\$'; then
                    $BB timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.oplus.onetrace >/dev/null 2>&1 &&
                        $BB timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am force-stop com.oplus.onetrace >/dev/null 2>&1 &&
                        ot_msg=\"\${ot_msg:+\$ot_msg }com.oplus.onetrace=disabled\"
                fi
                [ -z \"\$ot_msg\" ] || echo \"[UI Activator] ColorOS telemetry trace off: \$ot_msg\"
            fi
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_ODM_AI:-1}\" = 1 ] && [ -f $STAGE/odm_ai/lib64/libaiboost.so ] && [ ! -L $STAGE/odm_ai/lib64/libaiboost.so ]; then
                ai_uid=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd package list packages -U com.oplus.aiunit 2>/dev/null | sed -n 's/^package:com[.]oplus[.]aiunit uid://p' | head -1 | tr -dc 0-9)
                oaa_id=26214402
                [ \"\$(getprop ro.soc.manufacturer)\" = QTI ] && oaa_id=26214401
                ai_root=$STAGE/data/user/0/com.oplus.aiunit
                ai_files=\$ai_root/files
                oaa_root=\$ai_files/OAA
                oaa_base=\$oaa_root/\$oaa_id
                oaa_ver=\$oaa_base/1000
                oaa_lib=\$oaa_ver/assets/libs/arm64-v8a
                if [ -n \"\$ai_uid\" ] && [ -d \"\$ai_files\" ] && [ ! -L \"\$ai_root\" ] && [ ! -L \"\$ai_files\" ] && [ ! -L \"\$oaa_root\" ] && [ ! -L \"\$oaa_base\" ] && [ ! -L \"\$oaa_ver\" ]; then
                    oaa_keep=0
                    if [ -d \"\$oaa_base\" ]; then
                        for ov in \"\$oaa_base\"/[0-9]*; do
                            [ -d \"\$ov\" ] && [ ! -e \"\$ov/.oneos_odm_ai\" ] && oaa_keep=1
                        done
                    fi
                    oaa_st=\$(cat $STAGE/odm_ai/.from_tar 2>/dev/null || stat -c %s:%Y $STAGE/odm_ai/lib64/libaiboost.so 2>/dev/null)
                    oaa_ctx=\$(ls -Zd \"\$oaa_root\" 2>/dev/null || ls -Zd \"\$ai_files\" 2>/dev/null)
                    oaa_ctx=\${oaa_ctx%% *}
                    case \"\$oaa_ctx\" in u:object_r:*) ;; *) oaa_ctx=u:object_r:privapp_data_file:s0 ;; esac
                    if [ \"\$oaa_keep\" = 1 ]; then
                        echo \"[UI Activator] OPPO AI OAA fallback: kept existing OAA/\$oaa_id payload\"
                    elif [ -f \"\$oaa_ver/.oneos_odm_ai\" ] && [ \"\$(cat \"\$oaa_ver/.oneos_odm_ai\" 2>/dev/null)\" = \"\$oaa_st\" ] && [ -f \"\$oaa_lib/libaiboost.so\" ]; then
                        echo \"[UI Activator] OPPO AI OAA fallback: OAA/\$oaa_id/1000 already up to date (uid \$ai_uid)\"
                    elif { [ -d \"\$oaa_root\" ] || { mkdir -p \"\$oaa_root\" && $BB chown \"\$ai_uid:\$ai_uid\" \"\$oaa_root\" && chmod 755 \"\$oaa_root\" && { $BB chcon \"\$oaa_ctx\" \"\$oaa_root\" 2>/dev/null || true; }; }; } &&
                         rm -rf \"\$oaa_ver\" && mkdir -p \"\$oaa_lib\" && cp $STAGE/odm_ai/lib64/libaiboost.so \"\$oaa_lib/\" &&
                         { [ ! -d $STAGE/odm_ai/lib64/aiframe ] || cp -R $STAGE/odm_ai/lib64/aiframe \"\$oaa_lib/\"; } &&
                         printf '{\"aiboostSource\":\"OAA_auto\"}\\n' > \"\$oaa_ver/manifest.json\" &&
                         printf '%s\\n' \"\$oaa_st\" > \"\$oaa_ver/.oneos_odm_ai\"; then
                        $BB chown -R \"\$ai_uid:\$ai_uid\" \"\$oaa_base\"
                        find \"\$oaa_base\" -type d -exec chmod 755 {} +
                        find \"\$oaa_base\" -type f -exec chmod 644 {} +
                        $BB chcon -R \"\$oaa_ctx\" \"\$oaa_base\" 2>/dev/null || true
                        echo \"[UI Activator] OPPO AI OAA fallback: seeded OAA/\$oaa_id/1000 for com.oplus.aiunit (uid \$ai_uid)\"
                    else
                        echo \"[UI Activator] OPPO AI OAA fallback: failed to stage OAA/\$oaa_id/1000\"
                    fi
                fi
            fi
            # Google Dialer and Nearby devices (run 44): 50 SecurityExceptions
            # (DialerAudioModeProvider, getRemoteAlias: Need
            # android.permission.BLUETOOTH_CONNECT) in the first call, until the
            # owner allowed it in a dialog in the middle of that call. Granted
            # once per stage (a marker in the guest's data, like the blur
            # default), so a later choice in the guest stays. Not BLUETOOTH_SCAN:
            # nothing in run 44 asked for it. Pixel guests only; the guest's own
            # package manager, nothing of One UI's. After HOME: it does not hold
            # up the first screen, and no call comes that early. The marker is
            # made and checked like the blur one (mkdir, -e and -L).
            if [ $GUEST_OPLUS = 0 ]; then
                DST=''
                if [ -L $STAGE/data/oneos_dialer_bt ]; then
                    DST='data/oneos_dialer_bt is a link, not made by OneOS; nothing granted'
                elif [ -e $STAGE/data/oneos_dialer_bt ]; then
                    DST='granted on an earlier boot of this stage, left to the guest'
                elif ! timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path com.google.android.dialer >/dev/null 2>&1; then
                    DST='com.google.android.dialer not installed (or pm path did not answer in 20 s), nothing granted'
                elif DR=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm grant --user 0 com.google.android.dialer android.permission.BLUETOOTH_CONNECT 2>&1); then
                    mkdir $STAGE/data/oneos_dialer_bt 2>/dev/null
                    DST='BLUETOOTH_CONNECT granted (once per stage)'
                else
                    DST=\"pm grant BLUETOOTH_CONNECT failed: \$(echo \"\$DR\" | tr '\n' ' ' | cut -c1-200)\"
                fi
                echo \"[UI Activator] dialer: \$DST; now \$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys package com.google.android.dialer 2>/dev/null | grep -m 1 -o 'android.permission.BLUETOOTH_CONNECT: granted=[a-z]*' || echo 'BLUETOOTH_CONNECT state not read')\"
            fi
            # Nothing's Gallery (com.nothing.gallery) opens only with read-media
            # and media management (MANAGE_MEDIA app-op) granted, which a Nothing
            # phone grants its own gallery up front; here it said \"either not a
            # pre-installed application or not running on Nothing device\" and
            # stopped (run 15). Granted once per stage, like the dialer's.
            if [ -L $STAGE/data/oneos_ntgallery ]; then
                echo '[UI Activator] Nothing Gallery: data/oneos_ntgallery is a link, not made by OneOS; nothing granted'
            elif [ ! -e $STAGE/data/oneos_ntgallery ] &&
                 timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path com.nothing.gallery >/dev/null 2>&1; then
                GR=''
                for perm in READ_MEDIA_IMAGES READ_MEDIA_VIDEO ACCESS_MEDIA_LOCATION; do
                    timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm grant --user 0 com.nothing.gallery android.permission.\$perm >/dev/null 2>&1 && GR=\"\$GR \$perm\"
                done
                timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/appops set --user 0 com.nothing.gallery MANAGE_MEDIA allow >/dev/null 2>&1 && GR=\"\$GR MANAGE_MEDIA\"
                mkdir $STAGE/data/oneos_ntgallery 2>/dev/null
                echo \"[UI Activator] Nothing Gallery: granted\${GR:- nothing} (once per stage)\"
            fi
            # Samsung Camera (samcam.tar): One UI grants its own camera these up
            # front. In a fresh ColorOS guest it asked for nothing and kept a black
            # preview (\"isEngineStartAvailable : Can't start Engine - failed to
            # grant permissions\"; F8U, Find N6 global, 0.4.38). Camera,
            # microphone, media and notifications, once per stage; not location
            # (geotags stay the user's choice).
            if [ -L $STAGE/data/oneos_samcam_perms ]; then
                echo '[UI Activator] Samsung Camera: data/oneos_samcam_perms is a link, not made by OneOS; nothing granted'
            elif [ ! -e $STAGE/data/oneos_samcam_perms ] &&
                 timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path com.sec.android.app.camera >/dev/null 2>&1; then
                GR=''
                for perm in CAMERA RECORD_AUDIO READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_AUDIO POST_NOTIFICATIONS; do
                    timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm grant --user 0 com.sec.android.app.camera android.permission.\$perm >/dev/null 2>&1 && GR=\"\$GR \$perm\"
                done
                mkdir $STAGE/data/oneos_samcam_perms 2>/dev/null
                echo \"[UI Activator] Samsung Camera: granted\${GR:- nothing} (once per stage)\"
            fi
            # Debloater (0.5.32): an app guest_prepare.sh hid that the guest had updated (its newer copy in
            # /data/app) stays installed as an ordinary app. The owner wants it removed for real, not turned
            # off (A36 test, 1.1 GB of updates): that copy is uninstalled here (pm uninstall: its APK, code and data go), so
            # nothing of it is left; Restore all brings back the image's own version, which Play updates again.
            # data/oneos_debloat_off holds apps an earlier test build only turned off; they are turned on again
            # once no longer listed, or uninstalled while still listed.
            DBW=''
            [ -s $STAGE/debloat.list ] && [ ! -L $STAGE/debloat.list ] && DBW=\$(cut -f1 $STAGE/debloat.list | grep -E '^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+\$' | sort -u)
            DBO=$STAGE/data/oneos_debloat_off
            if [ -L \$DBO ]; then
                echo '[UI Activator] Debloat: data/oneos_debloat_off is a link, not made by OneOS; left alone'
            elif [ -n \"\$DBW\" ] || [ -s \$DBO ]; then
                GONE=''; KEPT=''; ON=''
                for p in \$DBW; do
                    PP=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm path \$p 2>/dev/null | head -n 1)
                    case \"\$PP\" in
                        package:/data/app/*)
                            if timeout 60 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm uninstall \$p 2>/dev/null | grep -q Success; then
                                GONE=\"\$GONE \$p\"
                                [ -s \$DBO ] && { grep -v -x -F \"\$p\" \$DBO > \$DBO.new; mv \$DBO.new \$DBO; }
                            else
                                KEPT=\"\$KEPT \$p\"
                            fi ;;
                        package:*) KEPT=\"\$KEPT \$p(\${PP#package:})\" ;;
                    esac
                done
                if [ -s \$DBO ]; then
                    for p in \$(cat \$DBO); do
                        printf '%s\\n' \"\$DBW\" | grep -q -x -F \"\$p\" && continue
                        timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm enable --user 0 \$p >/dev/null 2>&1; ON=\"\$ON \$p\"
                    done
                    if [ -n \"\$ON\" ]; then
                        for p in \$ON; do grep -v -x -F \"\$p\" \$DBO > \$DBO.new; mv \$DBO.new \$DBO; done
                    fi
                fi
                [ -s \$DBO ] || rm -f \$DBO
                # What is left of each app no longer installed: OneOS's storage guards (guest_storage_guards.py) drop
                # installd's rmPackageDir and destroyAppData, which would act on One UI's data, so the code folder
                # and the app's data stayed (A36, 11-21: Photos, YouTube, YouTube Music and Meet uninstalled, 620 MB
                # of code and 290 MB of data left). They are in the stage, the guest's own /data: removed here, only
                # for a listed app the guest's package list (read whole, 50 packages or more) does not have.
                ALLP=\$(timeout 30 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages 2>/dev/null | sed -n 's/^package://p')
                FREED=0; LEFT=''
                if [ \"\$(printf '%s\\n' \"\$ALLP\" | grep -c .)\" -ge 50 ]; then
                    for p in \$DBW; do
                        printf '%s\\n' \"\$ALLP\" | grep -q -x -F \"\$p\" && continue
                        for d in $STAGE/data/app/~~*/\$p-* $STAGE/data/user/0/\$p $STAGE/data/user_de/0/\$p $STAGE/data/misc/profiles/cur/0/\$p $STAGE/data/misc/profiles/ref/\$p; do
                            [ -d \"\$d\" ] && [ ! -L \"\$d\" ] || continue
                            k=\$(du -sk \"\$d\" 2>/dev/null | cut -f1)
                            rm -rf \"\$d\" && FREED=\$((FREED + \${k:-0})) || LEFT=\"\$LEFT \$d\"
                            case \"\$d\" in $STAGE/data/app/~~*/*) rmdir \"\${d%/*}\" 2>/dev/null ;; esac
                        done
                    done
                fi
                echo \"[UI Activator] Debloat: updated copies removed:\${GONE:- none}; could not remove:\${KEPT:- none}; turned on again:\${ON:- none}; left-out apps' code and data freed: \$((FREED / 1024)) MB\${LEFT:+ (not removed:\$LEFT)}\"
            fi
            # Nothing's Settings shows the phone's own RAM and storage in About
            # phone only on Nothing's phones (Build.DEVICE Spacewar or Pong, or
            # its bool screen_size_for_mp); anywhere else its strings def_ram and
            # def_rom, 8GB and 128GB (run 15 on the 12 GB / 512 GB Fold8 Ultra).
            # Fabricated over them: this phone's sizes as the box gives them, RAM
            # from MemTotal up to the next usual size, storage from /data up to a
            # power of two. Re-made every session. ONEOS_GUEST_NT_ABOUT=0 leaves
            # Nothing's strings.
            if [ \"${ONEOS_GUEST_NT_ABOUT:-1}\" = 1 ] &&
               timeout 10 $BB nsenter -t \$PID -m /system/bin/sh -c '[ -f /system_ext/priv-app/NothingSettings/NothingSettings.apk ]' 2>/dev/null; then
                NRAM=\$(awk '/^MemTotal:/ { g = \$2 / 1048576; n = split(\"4 6 8 12 16 24 32 48 64\", s, \" \"); for (i = 1; i <= n; i++) if (s[i] + 0 >= g) { print s[i] \"GB\"; exit } }' /proc/meminfo)
                NROM=\$($BB df -k /data 2>/dev/null | awk 'NR == 2 { g = \$2 / 1000000; p = 16; while (p < g) p *= 2; if (p >= 1024) print p / 1024 \"TB\"; else print p \"GB\" }')
                # With the About overlay's own-phone mode (guest_props.sh wrote
                # nt_about.txt): the inner panel's diagonal for the screen line
                # (else display 0's, the cover when folded) and the battery's
                # design capacity (else the image's power profile).
                NSCR=\$(sed -n 's/^screen=\([0-9.]*\)\$/\1/p' $STAGE/nt_about.txt 2>/dev/null | head -n 1)
                NMAH=\$(sed -n 's/^battery=\([0-9]*\)\$/\1/p' $STAGE/nt_about.txt 2>/dev/null | head -n 1)
                NON=''
                for spec in \"OneOSNtRam:def_ram:\$NRAM\" \"OneOSNtRom:def_rom:\$NROM\" \"OneOSNtScreen:screen_physical_size:\$NSCR\" \"OneOSNtBattery:about_phone_hardware_battery_capacity_unit:\${NMAH:+\$NMAH mAh}\"; do
                    v=\${spec##*:}; [ -n \"\$v\" ] || continue
                    n=\${spec%%:*}; r=\${spec#*:}; r=\${r%%:*}
                    timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay fabricate --target com.android.settings --name \$n com.android.settings:string/\$r string \"\$v\" >/dev/null 2>&1 &&
                    timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay enable --user 0 com.android.shell:\$n >/dev/null 2>&1 && NON=\"\$NON \$r=\$v\"
                done
                # Nothing's ringtones were left half made by the sessions before
                # the generator's fixes (runs 16-18: 3 of 10, no haptic tracks),
                # and it takes a finished first boot as done. With no haptic
                # track yet, Nothing's own regenerate request, 30 s after HOME.
                NTG=$STAGE/data/media/0/NTGenerateRingtone
                if [ -d \$NTG ] && [ -z \"\$(ls \$NTG/GenerateVibr 2>/dev/null)\" ]; then
                    ( sleep 30; timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am broadcast -a com.nothing.settings.nt_generative_ringtone_reset -n com.nothing.generateringtoneservice/.BootReceiver >/dev/null 2>&1 && echo \"[UI Activator] Nothing ringtones: regenerate requested (no haptic tracks yet)\" ) </dev/null &
                fi
                # Nothing's launcher on the inner panel (run 16): one phone-wide
                # column of icons, no room at the sides, and the drawer's search
                # bar under the navigation handle. Its own dump (DeviceProfile:
                # two panels, grid, insets, taskbar) 40 s after HOME, folded or
                # not, to diag_launcher.txt.
                ( sleep 40; timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys activity com.nothing.launcher > $STAGE/diag_launcher.txt 2>&1 ) </dev/null >/dev/null 2>&1 &
                # The power key's double press (Essential Space, run 24: nothing
                # opened): the policy's multi-press behavior and target, the
                # overlays on android, 20 s after HOME (sessions can be a minute), to diag_power.txt.
                ( sleep 20; {
                      timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window policy 2>&1 | grep -i -E 'press|power|gesture|target' | head -n 40
                      echo '== overlays (android)'
                      timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list android 2>&1 | head -n 40
                      echo '== camera gesture settings'
                      for k in camera_double_tap_power_gesture_disabled double_tap_power_button_gesture_enabled double_tap_power_button_gesture; do
                          echo \"\$k=\$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure \$k 2>&1)\"
                      done
                  } > $STAGE/diag_power.txt 2>&1 ) </dev/null >/dev/null 2>&1 &
                # One UI's cameraserver waits 5 s in every connect (runs 19-21,
                # every app), right after its lookups of these services; the
                # worker and the Knox stand-in both answer. Each name checked from
                # One UI's side (the cameraserver's) and the guest's, timed, 45 s
                # after HOME, to diag_camsvc.txt.
                ( sleep 45; for n in activity appops permission processinfo sensor_privacy media.camera.proxy media.camera.worker edmnativehelper media.camera; do
                      t0=\$(date +%s%N); h=\$(timeout 8 /system/bin/service check \$n 2>&1 | tr -d '\n'); t1=\$(date +%s%N)
                      g=\$(timeout 8 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/service check \$n 2>&1 | tr -d '\n'); t2=\$(date +%s%N)
                      echo \"\$n | host \$(( (t1 - t0) / 1000000 )) ms: \$h | guest \$(( (t2 - t1) / 1000000 )) ms: \$g\"
                  done > $STAGE/diag_camsvc.txt 2>&1 ) </dev/null >/dev/null 2>&1 &
                # Samsung Camera's libraries as the guest's package manager has them
                # (ColorOS on the S25+: ClassNotFoundException oneos.semcompat.Sem,
                # the compat library declared and read; report 6ddd6a87), 50 s
                # after HOME, to diag_samcam.txt. Read-only.
                if [ -d $STAGE/samcam_build ]; then
                    ( sleep 50; {
                        timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys package com.sec.android.app.camera 2>&1 | grep -A14 -E 'usesLibraries|usesOptionalLibraries|usesLibraryFiles|usesLibraryInfos|sharedLibrar'
                        echo '== library declarations'
                        timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys package libraries 2>&1 | grep -E 'worker_wrapper_compat|semextendedformat|secimaging'
                        echo '== files'
                        timeout 10 $BB nsenter -t \$PID -m /system/bin/sh -c 'ls -laZ /system_ext/framework/oneos-camera-compat.jar /system_ext/framework/semextendedformat.jar /system_ext/framework/secimaging.jar' 2>&1
                      } > $STAGE/diag_samcam.txt 2>&1 ) </dev/null >/dev/null 2>&1 &
                fi
                # With a staged OneOSDisplayProbe.dex (patches/OneOSDisplayProbe.java,
                # diagnostics only): the default display's possible sizes as the
                # launcher gets them, from 15 s after HOME, five times 30 s apart (folded and not).
                if [ -f $STAGE/OneOSDisplayProbe.dex ] && [ ! -L $STAGE/data/oneos_display_probe.dex ]; then
                    cp -f $STAGE/OneOSDisplayProbe.dex $STAGE/data/oneos_display_probe.dex && chmod 644 $STAGE/data/oneos_display_probe.dex
                    ( sleep 15; for i in 1 2 3 4 5; do echo \"== \$(date +%T) device state \$(timeout 10 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_state print-state 2>&1 | tr '\n' ' ')\"; timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_display_probe.dex /system/bin/app_process /system/bin OneOSDisplayProbe 2>&1 | cut -c1-900; sleep 30; done > $STAGE/diag_displays.txt ) </dev/null >/dev/null 2>&1 &
                fi
                echo \"[UI Activator] Nothing About phone: RAM \${NRAM:-?}, storage \${NROM:-?}, screen \${NSCR:-?}, battery \${NMAH:-?} mAh; overlays on:\${NON:- none}\"
            fi
            # This phone's cutout, status bar height and corner radius (the switch
            # saved them in host_statusbar, phones with one panel). Infinity-X got
            # none of them before (GUEST_OPLUS): on the S25 Ultra its cutout and
            # corners were empty, the icons off.
            # Every system takes the cutout since 0.4.58. ColorOS and HyperOS kept
            # their image's phone's: the Find X9 Ultra's 0..160 px rect (a 160 px
            # bar where One UI's is 128 on the S25 Ultra and 101 on the A56) and the
            # Xiaomi's top-left 164 x 140 px one (A56, HyperOS f73b6e6f: \"M 0,0 H 164
            # V 140 H 0 V 0 Z @left\", the clock right of x 164). ColorOS's own
            # SystemUI still places its icons and capsule from
            # ro.oplus.display.screenhole.positon (guest_props.sh).
            # Fabricated overlays are mutable: enabled, they come above every
            # static overlay, the image's device ones in product included. The
            # guest's DisplayManager takes the cutout and corners again on the
            # overlay change and SystemUI the height; later sessions start with
            # them. Re-made every session (a resolution change moves the height).
            # ONEOS_GUEST_HOST_CUTOUT=0 leaves them out, and disables those an
            # earlier session made.
            # 0.5.56 (owner, A36 EvoX: \"overlays like status bar height take 20-30 s after every boot\", the status bar
            # black until then): every session made each overlay again here, after Home, and every fabricate rewrote
            # it, so SystemUI reloaded its resources then. Fabricated overlays stay in the guest's /data, on from
            # the first frame of the next boot: one that is on with the same arguments as last made is left as it
            # is (oneos_ovl_state). A first session, or a changed value, still makes it here.
            OVL_PRE=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list --user 0 2>/dev/null | sed -n 's/^.*\\[x\\] com\\.android\\.shell:\\(OneOS[A-Za-z0-9_]*\\).*$/\\1/p' | tr '\\n' ' ')
            ovl_same() { [ -n \"\$1\" ] && case \" \$OVL_PRE \" in *\" \$1 \"*) [ \"\$(cat $STAGE/data/oneos_ovl_state/\$1 2>/dev/null)\" = \"\$2\" ] ;; *) false ;; esac; }
            ovl_save() { mkdir -p $STAGE/data/oneos_ovl_state 2>/dev/null && printf '%s' \"\$2\" > $STAGE/data/oneos_ovl_state/\$1; }
            gxo() {
                if [ \"\$1\" = fabricate ]; then
                    _ovn=''; _ovp=''; for _ovx in \"\$@\"; do [ \"\$_ovp\" = --name ] && _ovn=\$_ovx; _ovp=\$_ovx; done
                    ovl_same \"\$_ovn\" \"\$*\" && return 0
                    timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay \"\$@\" >/dev/null 2>&1 || return 1
                    [ -z \"\$_ovn\" ] || ovl_save \"\$_ovn\" \"\$*\"
                    return 0
                fi
                timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay \"\$@\" >/dev/null 2>&1
            }
            gdim() {
                if [ \"\$1\" != --unregister ] && ovl_same \"\$1\" \"\$*\"; then echo \"registered com.android.shell:\$1 (unchanged)\"; return 0; fi
                _ovr=\$(timeout 30 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_overlay_dimen.dex /system/bin/app_process /system/bin OneOSOverlayDimen \"\$@\" 2>&1 | grep -E '^(registered|failed)' | tail -n 1)
                case \"\$_ovr\" in registered*) [ \"\$1\" = --unregister ] || ovl_save \"\$1\" \"\$*\" ;; esac
                echo \"\$_ovr\"
            }
            # 0.5.18, Nothing OS (reports, A35: \"screen brightness is low compared to One UI\"): Nothing keeps its
            # slider at most at config_screenBrightnessSettingMaximumFloat 0.294 (mScreenBrightnessMaximum in every
            # Nothing session; every other guest 1.0 on the same panels), the rest being its own phones' sunlight
            # boost, which a Galaxy never gets. The whole range, as the other guests have it; the framework reads it
            # at start, so from the next session on.
            if [ -f $STAGE/data/oneos_overlay_dimen.dex ] && { [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] || [ -e $STAGE/rootfs/system/system_ext/framework/nt-telephony-common.jar ]; }; then
                r=\$(gdim OneOSNtBrightness android android:dimen/config_screenBrightnessSettingMaximumFloat=f:1.0)
                case \"\$r\" in
                    registered*) gxo enable --user 0 com.android.shell:OneOSNtBrightness && echo \"[UI Activator] Nothing brightness: whole range (from the next session)\" ;;
                    *) echo \"[UI Activator] Nothing brightness overlay not made: \$r\" ;;
                esac
            fi
            # Wi-Fi-only Galaxy (Tab S9 FE SM-X510: ro.radio.noril=yes, ro.carrier=wifi-only): vendor ships
            # DisableVoiceCapableOverlay (config_voice_capable=false) but phone images keep config_sms_capable
            # and config_mobile_data_capable true, so TelephonyManager.getActiveModemCount() returns 1 while
            # PhoneGlobals skips PhoneFactory.makeDefaultPhones() (no android.hardware.telephony feature).
            # OplusPhoneGlobals.onCreate() then calls PhoneFactory.getPhone(0) and crash-loops com.android.phone
            # every ~600 ms (burning CPU and triggering heat_cap throttling). Setting all three capability booleans
            # false makes getActiveModemCount() return 0 so com.android.phone starts cleanly.
            if [ $HOST_WIFI_ONLY = 1 ]; then
                WOON=''
                gxo fabricate --target android --name OneOSWifiOnlyVoice android:bool/config_voice_capable 0x12 0x0 &&
                    gxo enable --user 0 com.android.shell:OneOSWifiOnlyVoice && WOON=\"\$WOON OneOSWifiOnlyVoice\"
                gxo fabricate --target android --name OneOSWifiOnlySms android:bool/config_sms_capable 0x12 0x0 &&
                    gxo enable --user 0 com.android.shell:OneOSWifiOnlySms && WOON=\"\$WOON OneOSWifiOnlySms\"
                gxo fabricate --target android --name OneOSWifiOnlyData android:bool/config_mobile_data_capable 0x12 0x0 &&
                    gxo enable --user 0 com.android.shell:OneOSWifiOnlyData && WOON=\"\$WOON OneOSWifiOnlyData\"
                echo \"[UI Activator] Wi-Fi-only device: telephony capability overlays on:\${WOON:- none}\"
            fi
            # Mid-range Galaxy A/M with an AOSP-based guest (owner, A36 Pixel 18 12-06: app open/close \"sluggish as
            # fuck\", scrolling fine): Google's launcher puts a blurred scrim under an opening or closing app
            # (config_enableAppLaunchBlur; with it the launcher's depth blur of the home screen, 30 dp = 84 px). The
            # Adreno 710 composed those on the GPU past the 8.3 ms of a 120 Hz frame: 723 missed frames in 20 s of
            # opening and closing apps, each while a blur was on screen, the GPU at its top clock. Off: frames 33/42 ms
            # apart went from ~300 to 7 in 30 s (owner: \"definitely way better going in/out\"). Drawer, shade and
            # home blur stay as Google made them (the guest's own Reduce blur setting turns those off).
            # ONEOS_GUEST_LIGHT_BLUR=0 leaves it.
            case \"\$(getprop ro.product.model)\" in
                SM-A*|SM-M*)
                    if [ $GUEST_AOSP_SYSUI = 1 ] && [ \"${ONEOS_GUEST_LIGHT_BLUR:-1}\" = 1 ]; then
                        if gxo fabricate --target android --name OneOSNoLaunchBlur android:bool/config_enableAppLaunchBlur 0x12 0x0 &&
                           gxo enable --user 0 com.android.shell:OneOSNoLaunchBlur; then
                            echo \"[UI Activator] app open/close blur off (mid-range Galaxy)\"
                        else
                            echo \"[UI Activator] app open/close blur overlay not made (no config_enableAppLaunchBlur in this image?)\"
                        fi
                    fi ;;
            esac
            # The corner radius for the guests the block below leaves out (0.4.76,
            # host_corner_radius; see where the switch saves it): ColorOS on any
            # phone, every guest on a Fold. Made after the block.
            CRAD=''
            if [ \"${ONEOS_GUEST_HOST_CUTOUT:-1}\" = 1 ] && [ -f $STAGE/host_corner_radius ] && [ ! -L $STAGE/host_corner_radius ] &&
               [ -f $STAGE/data/oneos_overlay_dimen.dex ] && { [ \"$GUEST_AOSP_SYSUI$GUEST_MIUI\" = 00 ] || [ $GUEST_FOLD_FORM = 1 ]; }; then
                CRAD=\$(head -n 1 $STAGE/host_corner_radius)
                case \"\$CRAD\" in ''|*[!0-9]*) CRAD='' ;; esac
                [ $GUEST_MIUI = 1 ] && [ -n \"\$CRAD\" ] && CRAD=\$((CRAD / 2))
            fi
            # SystemUI restarts asked below, done once (see the status bar top padding).
            SUIR=''
            if [ \"${ONEOS_GUEST_HOST_CUTOUT:-1}\" = 1 ] && [ -f $STAGE/host_statusbar ] && [ ! -L $STAGE/host_statusbar ]; then
                HCS=\$(sed -n 's/^spec=//p' $STAGE/host_statusbar | head -n 1)
                # The cutout in pixels of the whole panel when the switch made it
                # (rect_px: One UI's rect, hole_px: the lens in it; host_holes): One
                # UI's @dp spec is worked out in a guest at the shared
                # ro.sf.lcd_density, on an Ultra the FHD+ 450 on the 1440 px panel,
                # 3/4 of the camera (S24 Ultra, Nothing OS 3066a57c: 695,0:746,96
                # for One UI's 686,0:754,128). ONEOS_GUEST_CUTOUT_PX=0 keeps the
                # @dp spec as below.
                HRP=\$(sed -n 's/^rect_px=//p' $STAGE/host_statusbar | head -n 1)
                HHP=\$(sed -n 's/^hole_px=//p' $STAGE/host_statusbar | head -n 1)
                # One UI gives the punch hole as a rectangle from the top edge
                # to the camera's bottom (M 0,0 H -a V b H a V 0 H 0 Z @dp): its own
                # SystemUI only spaces by it. Nothing OS's draws the cutout, and a
                # rectangle from the top down to the camera showed on the S24, S25
                # and S26 Ultras (0.4.36 reports 81f8194c, 8d299b5f, c90a0f14). The
                # cutout is the circle of the rectangle's width at its bottom (the
                # hole); the rect approximation stays One UI's.
                # ONEOS_GUEST_CUTOUT_ROUND=0 keeps One UI's rectangle for both.
                HCSC=\$HCS
                if [ \"${ONEOS_GUEST_CUTOUT_ROUND:-1}\" = 1 ]; then
                    HCSC=\$(printf '%s\\n' \"\$HCS\" | awk '{ n = split(\$0, t, \" \") } n == 14 && t[1] == \"M\" && t[2] == \"0,0\" && t[3] == \"H\" && t[5] == \"V\" && t[7] == \"H\" && t[14] == \"@dp\" { a = t[8] + 0; b = t[6] + 0; if (a > 0 && b >= 2 * a) { printf \"M 0,%.4f a %.4f,%.4f 0 1,0 0,%.4f a %.4f,%.4f 0 1,0 0,-%.4f Z @dp\", b - 2 * a, a, a, 2 * a, a, a, 2 * a; next } } { print }')
                    [ -n \"\$HCSC\" ] || HCSC=\$HCS
                fi
                CUT=\$HCSC CUTR=\$HCS CUTU=dp
                if [ \"${ONEOS_GUEST_CUTOUT_PX:-1}\" = 1 ] && [ -n \"\$HRP\" ] && [ -n \"\$HHP\" ]; then
                    CUT=\$HHP CUTR=\$HRP CUTU=px
                    [ \"${ONEOS_GUEST_CUTOUT_ROUND:-1}\" = 1 ] || CUT=\$HRP
                    # A notch wider than tall (A34 teardrop, hole 468,0:612,75: 144 x 75 px) is not a lens: the circle
                    # of its height left HyperOS laying the clock and icons around 75 px of a 144 px notch (A34
                    # HyperOS 9241289b, status bar glitch). Keep One UI's rect for it.
                    HNW=\$(sed -n 's/^hole=//p' $STAGE/host_statusbar | head -n 1 | awk -F'[,:]' 'NF == 4 { w = \$3 - \$1; h = \$4 - \$2; if (h > 0 && w * 10 > h * 13) print 1 }')
                    [ \"\$HNW\" = 1 ] && CUT=\$HRP && echo \"[UI Activator] cutout: a notch wider than tall, One UI's rect kept\"
                fi
                case \"\$CUT\$CUTR\" in *[!-0-9A-Za-z._,@\\ ]*) CUT='' CUTR='' ;; esac
                HSB=\$(sed -n 's/^height=//p' $STAGE/host_statusbar | head -n 1)
                HRC=\$(sed -n 's/^radius=//p' $STAGE/host_statusbar | head -n 1)
                # HyperOS animates app launches as cards with the window corner radius; at this phone's own
                # (A36: 118 px) they stayed round far into the launch (owner 11-19: \"so much rounded before they
                # fill\"); half of it looked right on the A36 (60 px).
                HRCF=\$HRC
                [ $GUEST_MIUI = 1 ] && case \"\$HRC\" in ''|*[!0-9]*) ;; *) HRC=\$((HRC / 2)) ;; esac
                # Which of these overlays were already on when the guest started (an earlier session made them),
                # for HyperOS's restart below.
                PREALL=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list 2>/dev/null | grep -F 'com.android.shell:OneOS')
                PRE=\$(printf '%s\\n' \"\$PREALL\" | grep -F '[x] com.android.shell:OneOS')
                # 0.5.32 (A36, 11-21: app open/close corners missing, and every HyperOS session found these off at
                # start although the last one saved them on): their state as the guest started, for the next report.
                [ $GUEST_MIUI = 1 ] && echo \"[UI Activator] HyperOS overlays at start: \$(printf '%s\\n' \"\$PREALL\" | tr '\\n' ' ' | cut -c1-400)\"
                OVS=''
                if [ -n \"\$CUT\" ] && [ -n \"\$CUTR\" ] &&
                   gxo fabricate --target android --name OneOSCutout android:string/config_mainBuiltInDisplayCutout string \"\$CUT\" &&
                   gxo fabricate --target android --name OneOSCutoutRect android:string/config_mainBuiltInDisplayCutoutRectApproximation string \"\$CUTR\"; then
                    OVS='OneOSCutout OneOSCutoutRect'
                fi
                # Height, corner radius and the corner padding are dimensions,
                # which cmd overlay fabricate cannot make (integer types 16-31
                # only: \"dataType is out of range\"), so up to 0.4.32 they failed
                # on every phone and only the cutout applied (A56 Pixel session
                # 5d1d3007: a 92 px bar for One UI's 101, the clock 30 px from a
                # 118 px corner). OneOSOverlayDimen (patches/, in the guest's
                # /data) registers them; enabled like the rest. Bar phones only:
                # on a Fold the switch measured whichever panel was on, and one
                # value would be wrong on the other. AOSP SystemUI and HyperOS's
                # (its bar 140 px and corners 142 px on the A56, f73b6e6f); ColorOS
                # sizes its bar from the hole property.
                # Where the guest runs the panel at another width than the whole
                # one (0.4.90, see guest_panel_fit.sh; the main panel's shape
                # only): the height and the padding are the guest's pixels, the
                # switch measured them on the whole panel. SBK is \"<guest
                # width> <panel width>\" then. The radius and the cutout stay the
                # whole panel's: the framework scales both itself for a display
                # below its largest mode. (No such session in the reports yet; if
                # a guest takes the smaller size for the panel's only one, its
                # dumpsys display in the report says so, and these two need the
                # same factor.)
                DIMS=''; SBK=''; HSBG=\$HSB
                if [ \"$GUEST_AOSP_SYSUI$GUEST_MIUI\" != 00 ] && [ $GUEST_FOLD_FORM = 0 ] && [ -f $STAGE/data/oneos_overlay_dimen.dex ]; then
                    SBK=\$(awk -v g=\"\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: \([0-9]*\)x\([0-9]*\)$/\1 \2/p' | head -n 1)\" -v s=\"\$(cat $STAGE/host_panel_size 2>/dev/null)\" 'BEGIN { if (split(g, a, \" \") != 2 || split(s, p, \" \") != 2 || a[1] + 0 <= 0 || a[2] + 0 <= 0 || p[1] + 0 <= 0 || a[1] == p[1]) exit; d = a[1] * p[2] - a[2] * p[1]; if (d < 0) d = -d; if (d * 100 <= a[2] * p[1]) print a[1], p[1] }')
                    case \"\$SBK:\$HSB\" in
                        :*|*:|*:*[!0-9]*) ;;
                        *) HSBG=\$(awk -v v=\"\$HSB\" -v k=\"\$SBK\" 'BEGIN { split(k, a, \" \"); printf \"%d\", v * a[1] / a[2] + 0.5 }') ;;
                    esac
                    # The corner radius the same way (S24+ PixelOS, guest at 1080 on the 1440 px panel: One UI's
                    # radius is the panel's, a third too round at the guest's width).
                    HRCG=\$HRC
                    case \"\$SBK:\$HRC\" in
                        :*|*:|*:*[!0-9]*) ;;
                        *) HRCG=\$(awk -v v=\"\$HRC\" -v k=\"\$SBK\" 'BEGIN { split(k, a, \" \"); printf \"%d\", v * a[1] / a[2] + 0.5 }') ;;
                    esac
                    # 0.5.59 (A34 HyperOS 7ed8f4f8: clock and battery half cut off): HyperOS lays its clock row out for a
                    # bar of 36 dp at least; One UI's 75 px on the A34 (420 dpi) is 28.6 dp. At least 36 dp at the
                    # guest's density for HyperOS (the A36's 101 px are 36 dp there, the size the owner approved).
                    if [ $GUEST_MIUI = 1 ]; then
                        GDN=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>/dev/null | sed -n 's/^[A-Za-z]* density: \([0-9]*\)\$/\1/p' | tail -n 1)
                        MSB=\$(awk -v d=\"\$GDN\" 'BEGIN { if (d + 0 > 0) printf \"%d\", (36 * d + 159) / 160 }')
                        case \"\$HSBG:\$MSB\" in
                            *[!0-9:]*|:*|*:) ;;
                            *) [ \$HSBG -ge \$MSB ] || { echo \"[UI Activator] status bar: \$HSBG px is under 36 dp at \$GDN dpi; \$MSB px for HyperOS\"; HSBG=\$MSB; } ;;
                        esac
                    fi
                    case \"\$HSB\" in
                        ''|*[!0-9]*) ;;
                        *) r=\$(gdim OneOSStatusBarHeight android android:dimen/status_bar_height_default=\$HSBG android:dimen/status_bar_height_portrait=\$HSBG)
                           case \"\$r\" in registered*) OVS=\"\$OVS OneOSStatusBarHeight\" ;; *) DIMS=\"\$DIMS height: \$r;\" ;; esac ;;
                    esac
                    case \"\$HRC\" in
                        ''|*[!0-9]*) ;;
                        *) r=\$(gdim OneOSCornerRadius android android:dimen/rounded_corner_radius=\$HRCG android:dimen/rounded_corner_radius_top=\$HRCG android:dimen/rounded_corner_radius_bottom=\$HRCG)
                           case \"\$r\" in registered*) OVS=\"\$OVS OneOSCornerRadius\" ;; *) DIMS=\"\$DIMS radius: \$r;\" ;; esac
                           # HyperOS's island (SystemUI's DynamicIslandController answers the plugin's
                           # cutout_y with dimen/cut_out_center_y, Xiaomi's own phone's value) centred on
                           # this phone's camera hole: the middle of One UI's cutout rect (A36: 24..92 -> 58;
                           # it sat at 76 and the hole showed above the island, owner 11-19).
                           if [ $GUEST_MIUI = 1 ]; then
                               CY=\$(echo \"\$CUTR\" | tr -c '0-9,-' ' ' | tr ' ' '\\n' | sed -n 's/^-*[0-9]*,\\([0-9][0-9]*\\)\$/\\1/p' | sort -n | sed -n '1p;\$p' | tr '\\n' ' ')
                               CY=\$(echo \"\$CY\" | awk 'NF == 2 && \$2 > \$1 { printf \"%d\", (\$1 + \$2) / 2 }')
                               # A notch from the top edge (HNW, A34): the middle of the bar instead, the island sits in it.
                               [ \"\$HNW\" = 1 ] && [ -n \"\$HSBG\" ] && CY=\$((HSBG / 2))
                               if [ -n \"\$CY\" ]; then
                                   r=\$(gdim OneOSIslandCenter com.android.systemui com.android.systemui:dimen/cut_out_center_y=\$CY)
                                   case \"\$r\" in registered*) OVS=\"\$OVS OneOSIslandCenter\" ;; *) DIMS=\"\$DIMS island \$CY px: \$r;\" ;; esac
                               fi
                           fi
                           # Where the corner's curve leaves the status bar's icons
                           # room: at a third of the bar's height (the top of the
                           # clock's digits). Only over the 8dp the static RRO
                           # gives (24 px), both sides alike. AOSP SystemUI only.
                           PAD=\$(awk -v r=\"\${HRCF:-\$HRC}\" -v h=\"\${HSBG:-0}\" -v k=\"\$SBK\" 'BEGIN { if (split(k, a, \" \") == 2) r = r * a[1] / a[2]; y = h / 3; p = 0; if (y < r) p = r - sqrt(r * r - (r - y) * (r - y)); printf \"%d\", p + 0.5 }')
                           # HyperOS too (11-19, A36): Xiaomi's own SystemUI overlay gives 100 px, the
                           # clock started at 113 px; this phone's curve gives 36 (\"perfect\", owner).
                           if { [ $GUEST_AOSP_SYSUI = 1 ] || [ $GUEST_MIUI = 1 ]; } && [ \"\${PAD:-0}\" -gt 24 ]; then
                               r=\$(gdim OneOSCornerPadding com.android.systemui com.android.systemui:dimen/rounded_corner_content_padding=\$PAD com.android.systemui:dimen/ongoing_appops_dot_min_padding=\$PAD)
                               case \"\$r\" in registered*) OVS=\"\$OVS OneOSCornerPadding\" ;; *) DIMS=\"\$DIMS padding \$PAD px: \$r;\" ;; esac
                           fi
                           # 0.5.15, Nothing OS (any phone): its status bar reads neither of those. Its clock sat on the
                           # A36 corner curve (28 px from the edge) and its icons 9 px above the camera hole (owner,
                           # 2026-11-15). Start and end: the padding above less Nothing's own 15 px; top: twice the gap
                           # from the bar's middle to the hole's (One UI's cutout rectangle), so the row centres on it.
                           if [ $GUEST_AOSP_SYSUI = 1 ] && { [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] || [ -e $STAGE/rootfs/system/system_ext/framework/nt-telephony-common.jar ]; }; then
                               NPS=0; [ \"\${PAD:-0}\" -gt 15 ] && NPS=\$((PAD - 15))
                               NPT=\$(printf '%s\\n' \"\$HRP\" | awk -v h=\"\${HSBG:-0}\" -v k=\"\$SBK\" '{ for (i = 1; i <= NF; i++) if (split(\$i, q, \",\") == 2) { y = q[2] + 0; if (n == 0 || y < lo) lo = y; if (n == 0 || y > hi) hi = y; n++ } }
                                   END { f = 1; if (split(k, a, \" \") == 2 && a[2] > 0) f = a[1] / a[2]; t = 0; if (n > 1 && h > 0) t = int(2 * ((lo + hi) / 2 * f - h / 2) + 3.5); if (t < 0) t = 0; print t }')
                               case \"\$NPT\" in ''|*[!0-9]*) NPT=0 ;; esac
                               if [ \$NPS -gt 0 ] || [ \$NPT -gt 0 ]; then
                                   r=\$(gdim OneOSNtStatusBar com.android.systemui com.android.systemui:dimen/status_bar_padding_start=\$NPS com.android.systemui:dimen/status_bar_padding_end=\$NPS com.android.systemui:dimen/status_bar_padding_top=\$NPT)
                                   case \"\$r\" in registered*) OVS=\"\$OVS OneOSNtStatusBar\" ;; *) DIMS=\"\$DIMS Nothing status bar \$NPS/\$NPT px: \$r;\" ;; esac
                               fi
                           fi
                           # 0.5.17 (owner, A36): Nothing's screen-off animation closes into the power button at
                           # physical_power_button_center_screen_location_y (620 px, Nothing's phone; One UI keeps the
                           # same 620, so it says nothing about a Galaxy). A phone measured on the device (A36: 1050 of
                           # 2340 px), else 45% of the height One UI runs the panel at: a Galaxy bar phone's key sits
                           # just under its volume rocker (owner: \"universal for each device\"). Bar phones only.
                           # Scaled to the resolution the guest runs at; its SystemUI reads it at start, so from
                           # the next session on.
                           # 12-06: every AOSP SystemUI the same (owner, A36 Pixel 18: the lock animation went to
                           # Google's 620 px; live with 1050: \"lock location is correct now\"). Nothing keeps its name.
                           if [ $GUEST_AOSP_SYSUI = 1 ]; then
                               PKN=OneOSPowerKey
                               { [ -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] || [ -e $STAGE/rootfs/system/system_ext/framework/nt-telephony-common.jar ]; } && PKN=OneOSNtPowerKey
                               PBY=''
                               case \"$(getprop ro.product.device 2>/dev/null)\" in
                                   a36xq) PBY=1050 ;;
                                   *) [ $GUEST_FOLD_FORM = 0 ] && [ -n \"$HDH\" ] && PBY=\$(( $HDH * 45 / 100 )) ;;
                               esac
                               if [ -n \"\$PBY\" ]; then
                                   PBY=\$(awk -v y=\"\$PBY\" -v k=\"\$SBK\" 'BEGIN { if (split(k, a, \" \") == 2 && a[2] > 0) y = y * a[1] / a[2]; print int(y + 0.5) }')
                                   r=\$(gdim \$PKN com.android.systemui com.android.systemui:dimen/physical_power_button_center_screen_location_y=\$PBY)
                                   case \"\$r\" in registered*) OVS=\"\$OVS \$PKN\" ;; *) DIMS=\"\$DIMS power key \$PBY px: \$r;\" ;; esac
                               fi
                           fi ;;
                    esac
                    # 0.5.35, PixelOS on the A36 (owner, 11-21: \"Statusbar isnt aligned to cam cutout and on the sides
                    # too\"): AOSP and Pixel SystemUI centre the bar's row in the height under status_bar_padding_top,
                    # 0 here, so the clock and icons sat at y 19..81 (centre 50) where the camera hole's centre is 58
                    # (One UI's cutout rect 24..92 in a 101 px bar). Twice that gap, as for Nothing above (its own
                    # 15 px bias aside): with 15 px the row went to 27..89. Nothing OS keeps its own overlay.
                    if [ $GUEST_AOSP_SYSUI = 1 ] && [ ! -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] && [ ! -e $STAGE/rootfs/system/system_ext/framework/nt-telephony-common.jar ]; then
                        SBT=\$(printf '%s\\n' \"\$HRP\" | awk -v h=\"\${HSBG:-0}\" -v k=\"\$SBK\" '{ for (i = 1; i <= NF; i++) if (split(\$i, q, \",\") == 2) { y = q[2] + 0; if (n == 0 || y < lo) lo = y; if (n == 0 || y > hi) hi = y; n++ } }
                            END { f = 1; if (split(k, a, \" \") == 2 && a[2] > 0) f = a[1] / a[2]; t = 0; if (n > 1 && h > 0) t = int(2 * ((lo + hi) / 2 * f - h / 2) + 0.5); if (t < 0) t = 0; print t }')
                        case \"\$SBT\" in ''|*[!0-9]*) SBT=0 ;; esac
                        if [ \$SBT -gt 0 ]; then
                            r=\$(gdim OneOSStatusBarTop com.android.systemui com.android.systemui:dimen/status_bar_padding_top=\$SBT)
                            case \"\$r\" in registered*) OVS=\"\$OVS OneOSStatusBarTop\" ;; *) DIMS=\"\$DIMS status bar top \$SBT px: \$r;\" ;; esac
                        fi
                    fi
                    # HyperOS (owner, S26 Ultra, 2026-12-03: the island sat on the camera hole, the clock and icons
                    # lower): with status_bar_padding_top at its 0 HyperOS's bar put the icons' row at y 55..104
                    # (centre 79.5) and the clock's at 82, the hole's centre being 70 (One UI's bar 149 px, cutout
                    # rect 0..139). With a value the row's centre is (bar height - 24) / 2 + value / 2: measured
                    # 52.5, 58.5, 62.5 and 68.5 for -21, -8, -1 and 12 px. So the value is 2 x the hole's centre -
                    # the bar's height + 23 (13 px there: icons at 69.5, clock at 72), the island's own centre
                    # (CY above) being the hole's. Only that one phone was measured.
                    if [ $GUEST_MIUI = 1 ]; then
                        case \"\${CY:-}:\${HSBG:-}\" in
                            :*|*:|*[!0-9:]*) ;;
                            *) SBT=\$(( 2 * CY - HSBG + 23 ))
                               if [ \$SBT -gt 0 ]; then
                                   r=\$(gdim OneOSStatusBarTop com.android.systemui com.android.systemui:dimen/status_bar_padding_top=\$SBT)
                                   case \"\$r\" in registered*) OVS=\"\$OVS OneOSStatusBarTop\" ;; *) DIMS=\"\$DIMS status bar top \$SBT px: \$r;\" ;; esac
                               fi ;;
                        esac
                    fi
                fi
                ON=''
                for o in \$OVS; do gxo enable --user 0 com.android.shell:\$o && ON=\"\$ON \$o\"; done
                # SystemUI reads status_bar_padding_top only when it lays the bar out: turned on now (off when the
                # guest started, so the first session on new files), SystemUI restarted once. Later sessions start
                # with it on.
                # 0.5.56 (owner, A36 EvoX: \"after overlay application my wallpaper reverts to default\"): this
                # restart and the lock screen one below came seconds apart, and the framework takes a wallpaper
                # service (SystemUI's ImageWallpaper) that dies twice within 10 s for a crashing one and puts the
                # default wallpaper back. One restart for all of them, below.
                case \" \$ON \" in *\" OneOSStatusBarTop \"*)
                    if ! printf '%s\\n' \"\$PRE\" | grep -q -x -F '[x] com.android.shell:OneOSStatusBarTop'; then
                        SUIR=\"\$SUIR status bar top padding (\$SBT px);\"
                    fi ;;
                esac
                # 0.5.18 (owner, A36): Nothing's SystemUI reads the power key's place (the screen-off animation) once,
                # when it starts, and in a guest it starts before these overlays hold: the animation went to Nothing's
                # own 620 px every session, and right only after a SystemUI restart (owner: \"power animation good\",
                # double tap to wake still working). Nothing OS with the power key overlay on: SystemUI restarted
                # once, here, every session.
                case \" \$ON \" in *\" OneOSNtPowerKey \"*) SUIR=\"\$SUIR Nothing power key place and status bar;\" ;; esac
                # 0.5.31 (owner's A36, HyperOS 4 Global r4, 11-20: \"the px adjustment for the status bar icons and
                # the roundness of app open/close animations are not applied this session\"): HyperOS's SystemUI
                # (the icons' corner padding) and launcher (the window corner radius of its open/close cards) read
                # these once, when they start. A session that starts with them on (an earlier session made them) is
                # right; the first one on new files enabled them at 23:30 after both started at 23:29, while
                # WindowManager had them (status bar 101 px, corners 59 px). Overlays turned on here that were off
                # when the guest started: both restarted once.
                if [ $GUEST_MIUI = 1 ]; then
                    NEWON=''
                    for o in \$ON; do printf '%s\\n' \"\$PRE\" | grep -q -x -F \"[x] com.android.shell:\$o\" || NEWON=\"\$NEWON \$o\"; done
                    if [ -n \"\$NEWON\" ]; then
                        for pk in com.android.systemui com.miui.home; do
                            sp=\$(timeout 10 $BB nsenter -t \$PID -m /system/bin/pidof \$pk 2>/dev/null)
                            case \"\$sp\" in ''|*[!0-9\ ]*) ;; *) kill \$sp 2>/dev/null && echo \"[UI Activator] HyperOS: \$pk restarted for the overlays turned on now:\$NEWON\" ;; esac
                        done
                    fi
                fi
                echo \"[UI Activator] status bar: One UI's cutout '\${HCS:-none}', as \$CUTU: '\${CUT:-none}', rect '\${CUTR:-none}'; height \${HSB:-?} px\${SBK:+ (\$HSBG px at the \${SBK% *} px the guest runs)}, corner radius \${HRCG:-?} px (One UI \${HRC:-?} px on the panel); overlays on:\${ON:- none}\${DIMS:+ (not made:\$DIMS)}\"
            elif [ \"${ONEOS_GUEST_HOST_CUTOUT:-1}\" = 1 ] && [ -f $STAGE/host_no_cutout ] && [ ! -L $STAGE/host_no_cutout ]; then
                # Single internal panel with no cutout (e.g. Tab S9 FE, camera in the bezel): override the
                # phone image's display cutout so it does not reserve a phantom notch at the top of the screen.
                NCON=''
                gxo fabricate --target android --name OneOSCutout android:string/config_mainBuiltInDisplayCutout string ' ' &&
                    gxo enable --user 0 com.android.shell:OneOSCutout && NCON=\"\$NCON OneOSCutout\"
                gxo fabricate --target android --name OneOSCutoutRect android:string/config_mainBuiltInDisplayCutoutRectApproximation string ' ' &&
                    gxo enable --user 0 com.android.shell:OneOSCutoutRect && NCON=\"\$NCON OneOSCutoutRect\"
                gxo fabricate --target android --name OneOSCutoutFill android:bool/config_fillMainBuiltInDisplayCutout 0x12 0x0 &&
                    gxo enable --user 0 com.android.shell:OneOSCutoutFill && NCON=\"\$NCON OneOSCutoutFill\"
                echo \"[UI Activator] status bar: host panel has no cutout; cleared guest cutout overlays on:\${NCON:- none}\"
            else
                # No host cutout this session (ONEOS_GUEST_HOST_CUTOUT=0, or a
                # phone with two panels): an earlier session's overlays go off.
                OFF=''
                for o in \$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list --user 0 2>/dev/null | sed -n 's/^.*\\[x\\] com\\.android\\.shell:\\(OneOS[A-Za-z]*\\)\$/\\1/p' | sort -u); do
                    case \$o in
                        OneOSCornerRadius) [ -n \"\$CRAD\" ] && continue
                            gxo disable --user 0 com.android.shell:\$o && OFF=\"\$OFF \$o\" ;;
                        OneOSCutout|OneOSCutoutRect|OneOSCutoutFill|OneOSStatusBarHeight|OneOSStatusBarTop|OneOSCornerPadding|OneOSNtStatusBar|OneOSNtPowerKey|OneOSIslandCenter)
                            gxo disable --user 0 com.android.shell:\$o && OFF=\"\$OFF \$o\" ;;
                    esac
                done
                [ -z \"\$OFF\" ] || echo \"[UI Activator] status bar: no host cutout this session; overlays off:\$OFF\"
            fi
            # 0.5.35, PixelOS on the A36 (owner, 11-22: \"fingerprint icon is soo bad\"): Pixel SystemUI sizes the
            # in-display sensor's icon as udfps_icon_size (6000 um) / pixel_pitch, and pixel_pitch comes from a
            # Pixel's own vendor overlay; on One UI's vendor it stayed -1, so the icon was -6000 px and its padding
            # far wider than the 226 px sensor (a light block over a dark circle). The panel's pitch from its dpi
            # (A36: 25400 / 386.37 = 65.74 um, icon 91 px, tested live). SystemUI reads it when it starts.
            # 0.5.35, the same SystemUI and the phone's in-display sensor (/data/system/oneos_udfps: x y r, the panel's
            # own pixels): the sensor sits lower on a Galaxy than on a Pixel (A36: centre at 89 % of the height, a
            # Pixel's about 82 %), and two lock screen parts placed against it went wrong (owner, A36 PixelOS):
            # - the indication line (\"Recognizing face...\") under the sensor circle, overlapping it: its area is
            #   moved to just above the circle (keyguard_indication_margin_bottom = height - circle top + 10 px);
            # - the large clock, centred between the smartspace and the circle, sat low (\"clock is also sitting
            #   down\"): keyguard_smartspace_top_offset (read only by ClockSection's large clock and its preview)
            #   moves that top line so the clock's centre comes to 44.57 % of the height, where the owner approved
            #   it live (\"clock is perfect now\"; A36: -223 px). Only ever up, never down.
            # SystemUI reads all three when it starts: one restart for whichever were turned on now.
            if [ $GUEST_AOSP_SYSUI = 1 ]; then
                PPG=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup com.android.systemui com.android.systemui:dimen/pixel_pitch 2>/dev/null | tr -d '\r' | head -n 1)
                case \"\$PPG\" in
                    -*|0|0.0)
                        XDPI=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null | sed -n 's/.*xDpi=\\([0-9.]*\\).*/\\1/p' | head -n 1)
                        PPN=\$(awk -v d=\"\$XDPI\" 'BEGIN { if (d + 0 >= 200 && d + 0 <= 800) printf \"%.2f\", 25400 / d }')
                        if [ -n \"\$PPN\" ]; then
                            r=\$(gdim OneOSPixelPitch com.android.systemui com.android.systemui:dimen/pixel_pitch=f:\$PPN)
                            case \"\$r\" in
                                registered*)
                                    if gxo enable --user 0 com.android.shell:OneOSPixelPitch; then
                                        echo \"[UI Activator] fingerprint icon: pixel_pitch \$PPN um from the panel's \$XDPI dpi (was \$PPG)\"
                                        SUIR=\"\$SUIR fingerprint icon size;\"
                                    fi ;;
                                *) echo \"[UI Activator] fingerprint icon: pixel_pitch overlay not made: \$r\" ;;
                            esac
                        else
                            echo \"[UI Activator] fingerprint icon: no panel dpi ('\$XDPI'), pixel_pitch left at \$PPG\"
                        fi ;;
                esac
                if [ ! -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] && [ ! -e $STAGE/rootfs/system/system_ext/framework/nt-telephony-common.jar ] &&
                   [ -f $STAGE/data/system/oneos_udfps ] && [ ! -L $STAGE/data/system/oneos_udfps ]; then
                    set -- \$(head -c 64 $STAGE/data/system/oneos_udfps)
                    UY=\${2:-}; UR=\${3:-}
                    DSP=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null)
                    # The guest's height and the panel's (a guest run below the panel's size scales the sensor).
                    LH=\$(printf '%s\\n' \"\$DSP\" | sed -n 's/.*mBaseDisplayInfo=.* real [0-9]* x \\([0-9]*\\),.*/\\1/p' | head -n 1)
                    NH=\$(printf '%s\\n' \"\$DSP\" | sed -n 's/.*DisplayDeviceInfo{\"[^\"]*\": uniqueId=\"[^\"]*\", [0-9]* x \\([0-9]*\\),.*/\\1/p' | head -n 1)
                    DEN=\$(printf '%s\\n' \"\$DSP\" | grep -m 1 'mBaseDisplayInfo=' | grep -oE 'density [0-9]+' | head -n 1 | cut -d' ' -f2)
                    lk() { timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup \"\$1\" \"\$2\" 2>/dev/null | tr -d '\r' | head -n 1; }
                    IMB=\$(lk com.android.systemui com.android.systemui:dimen/keyguard_indication_margin_bottom)
                    STO=\$(lk com.android.systemui com.android.systemui:dimen/keyguard_smartspace_top_offset)
                    ESH=\$(lk com.android.systemui com.android.systemui:dimen/enhanced_smartspace_height)
                    SBH=\$(lk android android:dimen/status_bar_height_default)
                    # 0.5.56 (owner, A36 Evolution X: \"the evoX fp animations overlay isnt aligned to our circle\"): its
                    # UdfpsAnimation window (gravity top) is placed at sensor y - radius - size/2 + udfps_animation_offset,
                    # in a window that starts under the status bar, so the animation sat (status bar - radius) px off the
                    # circle. The offset that centres it is radius - status bar height (A36: 113 - 101 = 12 px, owner:
                    # \"now animation sits perfectly\"). Only where SystemUI has that resource (Evolution X, crDroid).
                    UAO=\$(lk com.android.systemui com.android.systemui:dimen/udfps_animation_offset)
                    case \"\$UAO\" in
                        *[0-9]*px|*[0-9]*dip|*[0-9]*dp)
                            UAV=\$(awk -v r=\"\$UR\" -v lh=\"\$LH\" -v nh=\"\$NH\" -v den=\"\$DEN\" -v sbh=\"\$SBH\" 'BEGIN {
                                n = sbh + 0; if (sbh ~ /di?p/) n = n * den / 160
                                f = (nh + 0 > 0 && lh + 0 > 0) ? lh / nh : 1
                                if (r + 0 <= 0 || n <= 0 || den + 0 < 100) { print \"-\"; exit }
                                printf \"%d\", r * f - n + (r * f - n < 0 ? -0.5 : 0.5) }')
                            case \"\$UAV\" in
                                -|'') echo \"[UI Activator] fingerprint animation: not placed (radius \$UR, status bar \$SBH, density \$DEN)\" ;;
                                *) r=\$(gdim OneOSUdfpsAnim com.android.systemui com.android.systemui:dimen/udfps_animation_offset=\$UAV)
                                   case \"\$r\" in registered*) gxo enable --user 0 com.android.shell:OneOSUdfpsAnim && echo \"[UI Activator] fingerprint animation: centred on the sensor (offset \$UAV px = radius - status bar, was \$UAO)\" ;;
                                       *) echo \"[UI Activator] fingerprint animation overlay not made: \$r\" ;; esac ;;
                            esac ;;
                    esac
                    set -- \$(awk -v y=\"\$UY\" -v r=\"\$UR\" -v lh=\"\$LH\" -v nh=\"\$NH\" -v den=\"\$DEN\" -v imb=\"\$IMB\" -v sto=\"\$STO\" -v esh=\"\$ESH\" -v sbh=\"\$SBH\" '
                        function px(v) { n = v + 0; if (v ~ /di?p/) n = n * den / 160; return n }
                        BEGIN { if (y + 0 <= 0 || r + 0 <= 0 || lh + 0 < 800 || den + 0 < 100 || esh == \"\" || sbh == \"\" || sto == \"\") { print \"-\"; exit }
                            f = (nh + 0 > 0) ? lh / nh : 1; top = (y - r) * f
                            if (top < lh * 0.6 || top >= lh) { print \"-\"; exit }
                            m = int(lh - top + 10.5); m0 = px(imb)
                            o = int(2 * 0.4457 * lh - top - px(sbh) / 2 - px(esh) + 0.5); o0 = px(sto)
                            printf \"%s %s %d %d\\n\", (m > m0 + 0.5) ? m : \"-\", (o < o0 - 0.5) ? o : \"-\", top, lh }')
                    if [ \"\$1\" = - ] && [ \"\${2:--}\" = - ]; then
                        echo \"[UI Activator] lock screen: nothing to move for the sensor (\$(cat $STAGE/data/system/oneos_udfps 2>/dev/null); height \$LH/\$NH, density \$DEN; margin \$IMB, offset \$STO)\"
                    else
                        if [ \"\$1\" != - ]; then
                            r=\$(gdim OneOSIndicationBottom com.android.systemui com.android.systemui:dimen/keyguard_indication_margin_bottom=\$1)
                            case \"\$r\" in registered*) gxo enable --user 0 com.android.shell:OneOSIndicationBottom && SUIR=\"\$SUIR lock screen text;\" && echo \"[UI Activator] lock screen: indication line above the sensor circle (bottom margin \$1 px, was \$IMB; circle top \$3 of \$4)\" ;; *) echo \"[UI Activator] lock screen: indication overlay not made: \$r\" ;; esac
                        fi
                        if [ \"\${2:--}\" != - ]; then
                            r=\$(gdim OneOSLargeClockRaise com.android.systemui com.android.systemui:dimen/keyguard_smartspace_top_offset=\$2)
                            case \"\$r\" in registered*) gxo enable --user 0 com.android.shell:OneOSLargeClockRaise && SUIR=\"\$SUIR large clock;\" && echo \"[UI Activator] lock screen: large clock raised (smartspace top offset \$2 px, was \$STO)\" ;; *) echo \"[UI Activator] lock screen: clock overlay not made: \$r\" ;; esac
                        fi
                    fi
                fi
            fi
            # Motorola's optical fingerprint on a Galaxy (Hello UI 17, owner's A36, 12-20: the circle took every touch and
            # the sensor never scanned). Motorola's SystemUI starts a scan from its fingerprint driver's key (an input
            # device with vendor 0xBEEF, keycode 281, PhoneWindowManager.isUdfpsKey -> handleUdfpsKey), not from the
            # touch: with its framework's config_udfps_full_keys_supported (true in this build) every touch DOWN on
            # the circle is skipped, and with SystemUI's config_udfps_use_aosp_trigger_finger_down off as well.
            # Its pointer-down then goes only through Motorola's local-HBM path (config_udfps_local_hbm_supported:
            # MotoHbmController -> SensorOverlays -> PanelsService, which answered on the A36). All three read when
            # SystemUI starts: made once, kept in oneos_ovl_state so ovl_early.sh has them before SystemUI on every
            # later start, and SystemUI restarted the first time. Live on the A36: onPointerDown reached Samsung's HAL
            # and enrolment completed. Only where Motorola's SystemUI has the flag; ONEOS_GUEST_MOTO_UDFPS=0 leaves it.
            if [ \"${ONEOS_GUEST_MOTO_UDFPS:-1}\" = 1 ] && [ -f $STAGE/data/system/oneos_fp_lhbm ]; then
                MUT=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup com.android.systemui com.android.systemui:bool/config_udfps_use_aosp_trigger_finger_down 2>/dev/null | tr -d '\\r' | head -n 1)
                case \"\$MUT\" in
                    true|false)
                        MUC=''; MUF=''
                        for mus in 'OneOSMotoUdfpsTrig com.android.systemui com.android.systemui:bool/config_udfps_use_aosp_trigger_finger_down 0xffffffff' \\
                                   'OneOSMotoUdfpsKeys android android:bool/config_udfps_full_keys_supported 0x0' \\
                                   'OneOSMotoUdfpsLhbm android android:bool/config_udfps_local_hbm_supported 0xffffffff'; do
                            set -- \$mus
                            ovl_same \"\$1\" \"fabricate --target \$2 --name \$1 \$3 0x12 \$4\" || MUC=1
                            if gxo fabricate --target \"\$2\" --name \"\$1\" \"\$3\" 0x12 \"\$4\" && gxo enable --user 0 \"com.android.shell:\$1\"; then :; else MUF=\"\$MUF \$1\"; fi
                        done
                        if [ -n \"\$MUF\" ]; then
                            echo \"[UI Activator] Moto fingerprint: !!! not made:\$MUF (the circle will not scan)\"
                        elif [ -n \"\$MUC\" ]; then
                            SUIR=\"\$SUIR Moto fingerprint from the touch;\"
                            echo '[UI Activator] Moto fingerprint: scans from the touch (AOSP trigger on, full keys off, local HBM on)'
                        fi ;;
                esac
            fi
            if [ -n \"\$SUIR\" ]; then
                sp=\$(timeout 10 $BB nsenter -t \$PID -m /system/bin/pidof com.android.systemui 2>/dev/null)
                case \"\$sp\" in ''|*[!0-9\ ]*) ;; *) kill \$sp 2>/dev/null && echo \"[UI Activator] SystemUI restarted for:\$SUIR\" ;; esac
            fi
            if [ -n \"\$CRAD\" ]; then
                r=\$(gdim OneOSCornerRadius android android:dimen/rounded_corner_radius=\$CRAD android:dimen/rounded_corner_radius_top=\$CRAD android:dimen/rounded_corner_radius_bottom=\$CRAD)
                case \"\$r\" in
                    registered*) if gxo enable --user 0 com.android.shell:OneOSCornerRadius; then
                                     echo \"[UI Activator] corner radius: this phone's \$CRAD px for the guest's windows (overlay OneOSCornerRadius on)\"
                                 else
                                     echo \"[UI Activator] corner radius: !!! OneOSCornerRadius (\$CRAD px) registered but not enabled\"
                                 fi ;;
                    *) echo \"[UI Activator] corner radius: !!! not made (\$CRAD px): \${r:-no answer}\" ;;
                esac
            fi
            # OxygenOS's status bar on another phone's panel, the second way (0.4.90).
            # Its SystemUI takes the width it sorts the camera hole by from the
            # framework's resource itself, not from DisplayManager (\"ScreenSizeHelper-->
            # StableDisplayWidthSize = config_stableDeviceDisplayWidth: 1272\"), so the
            # size written into display-manager-state.xml since 0.4.81
            # (guest_prepare.sh) changed dumpsys display and nothing on the screen:
            # in the seven OxygenOS sessions after it mStableDisplaySize was the
            # panel's and the status bar still said \"isHoleType stableDisplayWidth:
            # 1272 ... HOLE_LEFT_TYPE\" (Galaxy A35 b06d044f: the clock 607 px in,
            # right of a centred camera; HOLE_RIGHT_TYPE on the 1440 px Ultras).
            # The resource gets the size the guest runs its display at, as two
            # fabricated overlays like the cutout's; later sessions start with them.
            # Only where the image sets one (ColorOS has none and goes by its
            # display), bar phones only (a fold has two panels, one such size).
            # ONEOS_GUEST_STABLE_SIZE=0 leaves it and turns the overlays off.
            if [ $GUEST_OPLUS = 1 ] && [ $GUEST_AOSP_SYSUI = 0 ] && [ $GUEST_FOLD_FORM = 0 ]; then
                gsd() { timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:integer/config_stableDeviceDisplay\$1 2>/dev/null | tr -d '\r' | head -n 1; }
                if [ \"${ONEOS_GUEST_STABLE_SIZE:-1}\" = 1 ]; then
                    SDW=\$(gsd Width)
                    SDS=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm size -d 0 2>/dev/null | sed -n 's/^Physical size: \([0-9]*\)x\([0-9]*\)$/\1 \2/p' | head -n 1)
                    SGW=\${SDS% *}; SGH=\${SDS#* }
                    SDNEED=0
                    # No answer from the lookup on an OxygenOS image: its resource is
                    # the 1272 of every report, so the overlays are made all the same.
                    case \"\$SDW\" in
                        '') [ $GUEST_OXYGEN = 1 ] && SDNEED=1 ;;
                        *[!0-9]*) ;;
                        *) [ \"\$SDW\" -gt 0 ] && [ \"\$SDW\" != \"\$SGW\" ] && SDNEED=1 ;;
                    esac
                    if [ -z \"\$SDS\" ]; then
                        echo \"[UI Activator] stable display size: the guest's display size was not read; left as it is (the image's width: '\$SDW')\"
                    elif [ \$SDNEED = 1 ]; then
                        SDON=''
                        gxo fabricate --target android --name OneOSStableWidth android:integer/config_stableDeviceDisplayWidth 0x10 \$(printf '0x%x' \$SGW) &&
                            gxo enable --user 0 com.android.shell:OneOSStableWidth && SDON=\"\$SDON OneOSStableWidth\"
                        gxo fabricate --target android --name OneOSStableHeight android:integer/config_stableDeviceDisplayHeight 0x10 \$(printf '0x%x' \$SGH) &&
                            gxo enable --user 0 com.android.shell:OneOSStableHeight && SDON=\"\$SDON OneOSStableHeight\"
                        echo \"[UI Activator] stable display size: the image's resource said \${SDW:-nothing (not read)} px wide, the guest's display is \${SGW}x\${SGH}; overlays on:\${SDON:- none}; now \$(gsd Width) x \$(gsd Height)\"
                    elif [ \"\$SDW\" = \"\$SGW\" ]; then
                        echo \"[UI Activator] stable display size: \$SDW px wide already, the guest's display (\${SGW}x\${SGH})\"
                    else
                        echo \"[UI Activator] stable display size: the image sets none (lookup '\$SDW'); its status bar goes by the display (\${SGW}x\${SGH})\"
                    fi
                else
                    SDOFF=''
                    for o in \$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list --user 0 2>/dev/null | sed -n 's/^.*\\[x\\] com\\.android\\.shell:\\(OneOSStable[A-Za-z]*\\)$/\\1/p'); do
                        gxo disable --user 0 com.android.shell:\$o && SDOFF=\"\$SDOFF \$o\"
                    done
                    [ -z \"\$SDOFF\" ] || echo \"[UI Activator] stable display size: ONEOS_GUEST_STABLE_SIZE=${ONEOS_GUEST_STABLE_SIZE:-1}; overlays off:\$SDOFF\"
                fi
            fi
            # 0.5.57: Evolution X's About > Model card (owner, A36: show the Samsung device and the maintainer as OneOS -
            # the OneOS maintainer with its picture; remove the Support button). Its config_deviceImageDrawable names a Settings
            # drawable (empty: it downloads the picture of ro.evolution.device, a Redmi): here ic_device_diagnostics
            # (Device diagnostics, not on a Galaxy), laid over with this phone's picture (guest_prepare, from SamDecryptor).
            # The maintainer comes from Settings' evolution_maintainer_cache: written once per codename with OneOS, no donate
            # link (no Support button) and a check time far ahead (never downloads Evolution X's own entry for it).
            # Market name and codename: guest_props. ONEOS_GUEST_MODEL_CARD=0: off.
            DPI=''
            for f in $STAGE/data/local/tmp/oneos_devpic.png $STAGE/data/local/tmp/oneos_devpic.webp; do [ -s \$f ] && DPI=/data\${f#$STAGE/data}; done
            if [ \"${ONEOS_GUEST_MODEL_CARD:-1}\" = 1 ] && [ -n \"\$DPI\" ]; then
                MCO=''
                gxo fabricate --target com.android.settings --name OneOSDevImg com.android.settings:drawable/ic_device_diagnostics drawable \$DPI &&
                    gxo enable --user 0 com.android.shell:OneOSDevImg && MCO=\"\$MCO OneOSDevImg\"
                gxo fabricate --target com.android.settings --name OneOSDevImgName com.android.settings:string/config_deviceImageDrawable string ic_device_diagnostics &&
                    gxo enable --user 0 com.android.shell:OneOSDevImgName && MCO=\"\$MCO OneOSDevImgName\"
                MCD=\$(getprop ro.product.device | tr -cd 'A-Za-z0-9_-')
                MCP=$STAGE/data/user_de/0/com.android.settings/shared_prefs
                MCF=\$MCP/evolution_maintainer_cache.xml
                MCS='maintainer: kept'
                if [ -z \"\$MCD\" ] || [ ! -d \$MCP ]; then
                    MCS='maintainer: Settings has no prefs yet (next start)'
                elif ! grep -q \"name=.maintainer_cnb_\$MCD.>OneOS\" \$MCF 2>/dev/null; then
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/am force-stop com.android.settings >/dev/null 2>&1
                    { if [ -s \$MCF ]; then
                          sed -e 's#<map />#<map>#' -e '/<.map>/d' -e \"/cnb_\$MCD/d\" -e '/name=.cache_version./d' \$MCF
                      else
                          printf '%s\\n' \"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\" '<map>'
                      fi
                      echo '    <int name=\"cache_version\" value=\"3\" />'
                      printf '    <string name=\"%s\">%s</string>\\n' maintainer_cnb_\$MCD 'OneOS' github_cnb_\$MCD oneos oem_cnb_\$MCD Samsung
                      printf '    <boolean name=\"%s\" value=\"true\" />\\n' has_entry_cnb_\$MCD maintained_cnb_\$MCD
                      printf '    <long name=\"cnb_%s_last_check\" value=\"4102444800000\" />\\n' \$MCD
                      echo '</map>'
                    } > \$MCF.oneos && chown 1000:1000 \$MCF.oneos && chmod 660 \$MCF.oneos &&
                        chcon \$(stat -c %C \$MCP) \$MCF.oneos 2>/dev/null; mv -f \$MCF.oneos \$MCF && MCS=\"maintainer: OneOS for \$MCD\"
                fi
                echo \"[UI Activator] Evolution X Model card: picture \$DPI, overlays on:\${MCO:- none}; \$MCS\"
            fi
            # 0.5.57 (owner, A36 Evolution X on the charger: the screen did not go off, a lit wallpaper that flickered):
            # LineageOS-based images keep the display on while charging (doze_on_charge, on by default), with its
            # ambient wallpaper. Off once for a new stage, as One UI has it; the user's own choice later is kept.
            if [ $GUEST_AOSP_SYSUI = 1 ] && [ ! -d $STAGE/data/oneos_doze_charge_default ]; then
                DOC=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure doze_on_charge 2>/dev/null)
                if [ \"\$DOC\" != 0 ] &&
                   timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure doze_on_charge 0 >/dev/null 2>&1; then
                    echo \"[UI Activator] display on while charging (doze_on_charge \$DOC) off, set once\"
                fi
                mkdir $STAGE/data/oneos_doze_charge_default 2>/dev/null
            fi
            # 0.5.69 (LineageOS 24 built for the OnePlus 15, S23 Ultra user, 12-11): its Settings has
            # config_show_smooth_display false and the device overlay that would set it is not on a Galaxy, so both
            # Display's Smooth display and Developer options' Force peak refresh rate were hidden (the screen still
            # ran up to 120 Hz on its own). Settings' own flag through a fabricated overlay, like the doze ones; Settings
            # still hides the switch on a 60 Hz panel. A36: the overlay changed Settings' lookup live.
            if [ $GUEST_AOSP_SYSUI = 1 ]; then
                SSD=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup com.android.settings com.android.settings:bool/config_show_smooth_display 2>/dev/null | tr -d '\r' | head -n 1)
                if [ \"\$SSD\" = false ]; then
                    gxo fabricate --target com.android.settings --name OneOSSmoothDisplay com.android.settings:bool/config_show_smooth_display 0x12 0xffffffff &&
                        gxo enable --user 0 com.android.shell:OneOSSmoothDisplay &&
                        echo \"[UI Activator] Settings: Smooth display (refresh rate) shown (config_show_smooth_display was false)\"
                fi
            fi
            # 0.5.76 (Galaxy A15 SM-A155F, LineageOS 24 built for the OnePlus 15, rust10l R3365): wired 3.5 mm headphones
            # never detected. The MediaTek jack is an input device ('mt6789-mt6366 Headset Jack'; getevent in the guest:
            # SW_MICROPHONE_INSERT 1/0 on every plug) and there is no h2w switch, but the image's framework-res has
            # config_useDevInputEventForAudioJack false (One UI: true), so WiredAccessoryManager only watched the absent
            # h2w uevent. Set true where the kernel has a jack input device and no h2w; read at system_server start, so
            # from the next session. ONEOS_GUEST_JACK_INPUT=0 leaves it.
            if [ \"${ONEOS_GUEST_JACK_INPUT:-1}\" = 1 ] && [ ! -e /sys/class/switch/h2w ] &&
               grep -q '^N: Name=.*Jack' /proc/bus/input/devices 2>/dev/null; then
                UDJ=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:bool/config_useDevInputEventForAudioJack 2>/dev/null | tr -d '\r' | head -n 1)
                if [ \"\$UDJ\" = false ]; then
                    if gxo fabricate --target android --name OneOSJackInput android:bool/config_useDevInputEventForAudioJack 0x12 0xffffffff &&
                       gxo enable --user 0 com.android.shell:OneOSJackInput; then
                        echo \"[UI Activator] wired headphones: the jack's input events used (config_useDevInputEventForAudioJack was false; from the next session)\"
                    else
                        echo \"[UI Activator] wired headphones: jack overlay not made\"
                    fi
                fi
            fi
            # AOD (Pixel on the Z Fold8 Ultra, 0.4.59 test): a Pixel names its doze
            # service and \"AOD available\" in its vendor overlay, and a guest runs on
            # One UI's vendor, so the guest's dream manager had getDozeComponent()=null
            # and never dozed (no AOD; the power key went straight to sleep) though
            # doze_always_on was 1. An AOSP SystemUI guest whose framework names no doze
            # component gets SystemUI's own DozeService and AOD available through
            # fabricated overlays, like the cutout's. ONEOS_GUEST_DOZE=0 leaves it.
            if [ \"${ONEOS_GUEST_DOZE:-1}\" = 1 ] && [ $GUEST_AOSP_SYSUI = 1 ]; then
                DZC=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:string/config_dozeComponent 2>/dev/null | tr -d '\r' | head -n 1)
                case \"\$DZC\" in
                    */*) echo \"[UI Activator] AOD: the guest names its doze service (\$DZC)\" ;;
                    *)
                        DZON=''
                        gxo fabricate --target android --name OneOSDozeComponent android:string/config_dozeComponent string com.android.systemui/com.android.systemui.doze.DozeService &&
                            gxo enable --user 0 com.android.shell:OneOSDozeComponent && DZON=\"\$DZON OneOSDozeComponent\"
                        gxo fabricate --target android --name OneOSDozeAod android:bool/config_dozeAlwaysOnDisplayAvailable 0x12 0xffffffff &&
                            gxo enable --user 0 com.android.shell:OneOSDozeAod && DZON=\"\$DZON OneOSDozeAod\"
                        echo \"[UI Activator] AOD: no doze service named (lookup '\$DZC'); overlays on:\${DZON:- none}; now \$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:string/config_dozeComponent 2>/dev/null | head -n 1)\" ;;
                esac
                # 0.5.56 (owner, A36 Evolution X: \"lift to wake isnt working i turned it on too\"): Android's lift to
                # wake wants a wake gesture sensor a Galaxy does not have, and SystemUI's pick-up pulse is off unless
                # config_dozePulsePickup says so (a Pixel's vendor overlay; One UI's vendor does not). Every Galaxy has
                # Samsung's Pick Up Gesture sensor (the standard type): on with it the phone woke when lifted (\"YES IT
                # WAKES UP THE SCREEN\"). Read live; only where the sensor is there.
                if timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys sensorservice 2>/dev/null | grep -q 'type: android.sensor.pick_up_gesture'; then
                    PKU=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:bool/config_dozePulsePickup 2>/dev/null | tr -d '\r' | head -n 1)
                    if [ \"\$PKU\" = false ] || [ \"\$PKU\" = true ]; then
                        gxo fabricate --target android --name OneOSDozePickup android:bool/config_dozePulsePickup 0x12 0xffffffff &&
                            gxo enable --user 0 com.android.shell:OneOSDozePickup &&
                            [ \"\$PKU\" = false ] && echo \"[UI Activator] lift to wake: the phone's Pick Up Gesture sensor for the guest's pick-up pulse (config_dozePulsePickup was false)\"
                    fi
                fi
                # 0.5.35, PixelOS on the A36 (owner, 11-21: \"Aod is too bright for AOD\"): SystemUI asked for the
                # display ON while dozing (mDozeScreenStateOverrideFromDreamManager=2) because doze_display_state_supported
                # is false: a Pixel's vendor overlay sets it, One UI's vendor does not. The panel then showed AOD at
                # the normal screen brightness instead of its own low-power AOD mode. Read on each doze, so live.
                # Nothing OS keeps its own (its AOD was tuned on the A36).
                if [ ! -e $STAGE/rootfs/system_ext/framework/nt-telephony-common.jar ] && [ ! -e $STAGE/rootfs/system/system_ext/framework/nt-telephony-common.jar ]; then
                    # 0.5.56, Evolution X on the A36 (owner, live, 12-01): with the panel's doze state the screen went
                    # bright, then dim on every lock (SystemUI holds the panel in normal mode for 4 s on its way to AOD,
                    # then Samsung's low-power mode takes its own fixed level), the power key faded and glitched, and
                    # with AOD off the screen flickered on its way off. Evolution X has its own AOD brightness slider;
                    # so for it: no panel doze state (AOD at the slider's brightness the whole time), the slider in
                    # charge (doze_brightness_force, set once per stage, with a usable level if it sat at the bottom)
                    # and no screen-off animation before AOD (config_displayBlanksAfterDoze; read when SystemUI starts).
                    # Owner: \"now everything is perfect\". Other guests keep the panel's doze state (PixelOS: \"Aod is
                    # too bright\" without it, 11-21), as before.
                    EVOX=0
                    grep -qs '^ro.evolution.version=' $STAGE/rootfs/product/etc/build.prop $STAGE/rootfs/system/product/etc/build.prop && EVOX=1
                    if [ \$EVOX = 1 ]; then
                        gxo disable --user 0 com.android.shell:OneOSDozeDisplayState
                        if [ ! -d $STAGE/data/oneos_doze_brightness_default ]; then
                            timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system doze_brightness_force 1 >/dev/null 2>&1
                            DZB=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system doze_brightness 2>/dev/null | tr -d '\r')
                            case \"\$DZB\" in ''|null|-*|0|1) timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put system doze_brightness 40 >/dev/null 2>&1 ;; esac
                            mkdir $STAGE/data/oneos_doze_brightness_default 2>/dev/null
                            echo \"[UI Activator] AOD: Evolution X's brightness slider in charge (doze_brightness_force 1, level \${DZB:-unset}, 40 if it was at the bottom; once per stage)\"
                        fi
                        if gxo fabricate --target android --name OneOSDozeBlank android:bool/config_displayBlanksAfterDoze 0x12 0xffffffff &&
                           gxo enable --user 0 com.android.shell:OneOSDozeBlank; then
                            echo \"[UI Activator] AOD: Evolution X at its slider's brightness, no panel doze state, straight to AOD on the power key\"
                        fi
                    elif [ $GUEST_P18 = 1 ] && [ \"\${ONEOS_GUEST_P18_AOD:-1}\" = 1 ]; then
                        # 12-06, Pixel 18 on the A36 (owner, live): with the panel's doze state AOD came up dim and then
                        # ramped to Samsung's fixed low-power level (\"flickers a few times then settles\"), and every
                        # local HBM write in that low-power mode made the panel driver report the panel dead and power
                        # it off and on (dmesg \"Report Panel Dead\", HWC DOZE -> OFF -> DOZE: one flicker each; the
                        # fingerprint failed until AOD settled). So AOD stays in the panel's normal mode (\"stays same
                        # brightness\"). There the guest moved between 60 and 120 Hz on every AOD frame burst, which an
                        # OLED shows as flicker at that brightness; a 60 Hz zone at brightness 0 (AOD only: the slider's
                        # lowest is above it; DisplayModeDirector's low zone, set through device_config) stopped it
                        # (\"flicker gone\"), awake stays at 120 Hz. Screen-off fingerprint unlock on, so SystemUI
                        # listens on AOD; oneos_aodfp.sh (below the UI activator) brings it the press. The values are
                        # local overrides as well (device_config override): plain puts were reset by the next flag sync
                        # after a few minutes, and AOD flickered again for a moment every 5-10 minutes (owner, 12-06).
                        gxo disable --user 0 com.android.shell:OneOSDozeDisplayState
                        timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh -c 'for kv in refresh_rate_in_zone=0 peak_refresh_rate_brightness_thresholds=1 peak_refresh_rate_ambient_thresholds=-1; do device_config override display_manager \${kv%%=*} \${kv#*=}; device_config put display_manager \${kv%%=*} \${kv#*=}; done' >/dev/null 2>&1
                        if [ ! -d $STAGE/data/oneos_screen_off_fp_default ]; then
                            SOF=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure screen_off_udfps_enabled 2>/dev/null | tr -d '\r')
                            [ \"\$SOF\" = null ] && timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure screen_off_udfps_enabled 1 >/dev/null 2>&1
                            mkdir $STAGE/data/oneos_screen_off_fp_default 2>/dev/null
                        fi
                        echo \"[UI Activator] AOD: Pixel 18 in the panel's normal mode, 60 Hz at AOD brightness, screen-off fingerprint \$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure screen_off_udfps_enabled 2>/dev/null | tr -d '\r')\"
                    else
                        DDS=\$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup com.android.systemui com.android.systemui:bool/doze_display_state_supported 2>/dev/null | tr -d '\r' | head -n 1)
                        if [ \"\$DDS\" = false ]; then
                            gxo fabricate --target com.android.systemui --name OneOSDozeDisplayState com.android.systemui:bool/doze_display_state_supported 0x12 0xffffffff &&
                                gxo enable --user 0 com.android.shell:OneOSDozeDisplayState &&
                                echo \"[UI Activator] AOD: the panel's own doze state (doze_display_state_supported was false)\"
                        fi
                    fi
                fi
            fi
            # Now Playing (12-06, Pixel 18 on the A36, owner: working): Google's music detector refused by Samsung's
            # sound-trigger HAL loads on the framework's fake module instead (services_patched.jar,
            # patches/guest_soundtrigger_ambient.py: only while oneos.ambient_st is 1), whose injection client
            # OneOSAmbientTrigger reports music every oneos.ambient_interval seconds (default 60); ASI records and
            # matches the song itself. ASI is restarted once so it picks its module again. Private Compute Services'
            # Now Playing relay flags on (device_personalization_services): off, the Now Playing app could not reach
            # ASI, so the Cloud Search choice was never kept and its sheet came back every time (owner).
            # Opt in (owner: a flag, if a user wants it): the app's Now Playing feature flag on the Pixel 18
            # card sets ONEOS_GUEST_NOW_PLAYING=1 for the launch (root's launch verb); off, nothing of this runs.
            if [ \"${ONEOS_GUEST_NOW_PLAYING:-0}\" = 1 ] && [ -f $STAGE/data/oneos_ambient_trigger.dex ] &&
               timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh -c 'test -f /product/etc/firmware/music_detector.sound_model && pm path com.google.android.as >/dev/null' 2>/dev/null; then
                timeout 30 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh -c 'for f in PcsNowPlaying__enable_now_playing_relay_service NowPlaying__enable_now_playing_ipc NowPlaying__enable_now_playing_updates; do device_config put device_personalization_services \$f true; device_config override device_personalization_services \$f true; done; setprop oneos.ambient_st 1' >/dev/null 2>&1
                if ! timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/ps -A -o ARGS 2>/dev/null | grep -q '^app_process /system/bin oneos.OneOSAmbientTrigger'; then
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh -c 'cd /; CLASSPATH=/data/oneos_ambient_trigger.dex exec /system/bin/app_process /system/bin oneos.OneOSAmbientTrigger' </dev/null >/dev/null 2>&1 &
                    sleep 3
                    timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh -c 'for p in \$(pidof com.google.android.as); do kill \$p; done' >/dev/null 2>&1
                fi
                echo \"[UI Activator] Now Playing: on the fake sound-trigger module (helper \$(timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/ps -A -o PID,ARGS 2>/dev/null | grep 'app_process /system/bin oneos.OneOSAmbientTrigger' | awk '{print \$1}' | head -n 1)), Private Compute Services relay on\"
            else
                timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/setprop oneos.ambient_st 0 >/dev/null 2>&1
            fi
            # Fold test (fold layout only). On every lid switch event record what
            # the guest did: device state, layout, both touch mappers and
            # backlights, a screenshot of display 0, and after folding 10 s of
            # raw touches from the cover touchscreen (pull-run-logs.sh takes
            # $STAGE/diag_*).
            # Cover touch IC. Run 31: folding lit the cover and the guest mapped
            # sec_touchscreen2 DIRECT, but the cover never reacted and getevent on
            # it stayed empty (diag_fold/cover_touch_*.txt). Samsung's touch ICs
            # only scan while One UI's sysinput HAL says their panel is on, and One
            # UI switched the cover IC off at its last unfold before the session
            # (run 30 all.log 10:13:06: set_fold_state,0 to both ICs, then TSP_SUB
            # enabled@1,0 and @1,1; the HAL writes /sys/class/sec/tspN/enabled,
            # display state 2 ON / 1 OFF, event 0 early / 1 late around the panel
            # power change). tsp2 is sec_touchscreen2, port 148, the cover. Nothing
            # in the guest talks to that HAL, so the monitor plays One UI's part
            # for the cover IC only: fold = set_fold_state,1, 2,0, wait for the
            # cover backlight, 2,1; unfold = set_fold_state,0, 1,0, 1,1. The inner
            # IC (tsp1) is never written, so it stays on for the whole session and
            # unfolding always gives touch back. ONEOS_COVER_TSP=0 leaves both ICs
            # alone (run 31 behaviour).
            # OneOS: and only on a foldable, never by chance: fold form, a flip
            # lid switch and a sec_touchscreen2 must all be there. On a bar phone
            # (S Ultra) the one touch IC is a single /sys/class/sec/tsp, which
            # the TSP1 match below would find.
            if [ \"\$(cat $STAGE/data/oneos_fold_mode 2>/dev/null)\" = layout ]; then
                FD=$STAGE/diag_fold; mkdir -p \$FD
                FLIP=''; TS2=''; TSP1=''; TSP2=''; TSPLOG=''
                for e in /sys/class/input/event*; do
                    case \"\$(cat \$e/device/name 2>/dev/null)\" in
                        flip) FLIP=/dev/input/\${e##*/} ;;
                        sec_touchscreen2) TS2=/dev/input/\${e##*/} ;;
                    esac
                done
                if [ \"${ONEOS_COVER_TSP:-1}\" = 1 ] && [ $GUEST_ONEUI = 0 ] && [ \"${ONEOS_GUEST_FORM:-fold}\" = fold ] && [ -n \"\$FLIP\" ] && [ -n \"\$TS2\" ]; then
                    for d in /sys/class/sec/tsp*; do
                        [ \"\$(cat \$d/input/name 2>/dev/null)\" = sec_touchscreen2 ] && [ -w \$d/enabled ] && TSP2=\$d
                        [ \"\$(cat \$d/input/name 2>/dev/null)\" = sec_touchscreen ] && [ -w \$d/enabled ] && TSP1=\$d
                    done
                fi
                # The inner IC is only ever switched ON, and only when One UI left
                # it off: a session started folded (One UI powers the inner IC
                # down while folded; seen on the phone before run 32: tsp1
                # enabled 0, tsp2 1) would otherwise keep inner touch dead after
                # unfolding. Same sequence One UI uses when the inner panel comes on.
                # The double tap keeper (guest_start.sh) puts the IC of a panel that
                # is off into low-power mode and marks it (oneos_dt2w_armed.<tsp>
                # in the guest data). Folding or unfolding with the screen off
                # leaves the panel dark, and the 2,1 below, up to 3 s later, took
                # the IC out of that mode again: no double tap after a fold in the
                # pocket (ColorOS, 11-10). A marked IC of a panel whose connector
                # says Off is left to the keeper, which switches it on when the
                # panel lights; so is a marked IC while the keeper's record says
                # the guest sleeps with its clock on (oneos_dt2w_aod = 1, build
                # 107: the IC is armed under a lit panel then). No keeper, no
                # marker: as before.
                dt2w_holds() {
                    [ -e $STAGE/data/oneos_dt2w_armed.\$1 ] || return 1
                    [ \"\$(cat /sys/class/drm/card0-\$2/dpms 2>/dev/null)\" = Off ] || [ \"\$(cat $STAGE/data/oneos_dt2w_aod 2>/dev/null)\" = 1 ]
                }
                inner_tsp_on() {
                    [ -n \"\$TSP1\" ] && [ \"\$(cat \$TSP1/enabled 2>/dev/null)\" = 0 ] || return 0
                    grep -q -w set_fold_state \$TSP1/cmd_list 2>/dev/null && echo set_fold_state,0 > \$TSP1/cmd
                    echo 2,0 > \$TSP1/enabled
                    i=0; while [ \$i -lt 15 ] && [ \"\$(cat /sys/class/backlight/panel0-backlight/brightness 2>/dev/null)\" = 0 ]; do sleep 0.2; i=\$((i + 1)); done
                    if dt2w_holds \${TSP1##*/} DSI-1; then
                        echo \"inner touch IC \$TSP1: the guest sleeps and the double tap keeper holds it in low-power mode, left there\"
                        return 0
                    fi
                    echo 2,1 > \$TSP1/enabled
                    echo \"inner touch IC \$TSP1 switched on: enabled \$(cat \$TSP1/enabled 2>&1)\"
                }
                # 1 = folded, 0 = unfolded. Writes the cover IC's own enabled and
                # cmd nodes (and the inner IC's only to switch it on, above); the
                # backlights are only read.
                cover_tsp() {
                    [ -n \"\$TSP2\" ] || return 0
                    if [ \"\$1\" = 1 ]; then
                        grep -q -w set_fold_state \$TSP2/cmd_list 2>/dev/null && echo set_fold_state,1 > \$TSP2/cmd
                        echo 2,0 > \$TSP2/enabled
                        i=0; while [ \$i -lt 15 ] && [ \"\$(cat /sys/class/backlight/panel1-backlight/brightness 2>/dev/null)\" = 0 ]; do sleep 0.2; i=\$((i + 1)); done
                        if dt2w_holds \${TSP2##*/} DSI-2; then
                            echo \"cover touch IC \$TSP2: folded while the guest sleeps, the double tap keeper holds it in low-power mode, left there\"
                            return 0
                        fi
                        echo 2,1 > \$TSP2/enabled
                    else
                        grep -q -w set_fold_state \$TSP2/cmd_list 2>/dev/null && echo set_fold_state,0 > \$TSP2/cmd
                        echo 1,0 > \$TSP2/enabled; echo 1,1 > \$TSP2/enabled
                        inner_tsp_on
                    fi
                    echo \"cover touch IC \$TSP2 set for folded=\$1: enabled \$(cat \$TSP2/enabled 2>&1), cmd \$(cat \$TSP2/cmd_result 2>&1)\"
                }
                echo \"[UI Activator] fold test: lid switch \${FLIP:-not found}, cover touch \${TS2:-not found}, cover touch IC \${TSP2:-not used}\"
                # Started folded (device state 0 = CLOSE): no lid event will come.
                if [ \"\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_state print-state 2>/dev/null | head -1)\" = 0 ]; then
                    echo \"[UI Activator] \$(cover_tsp 1 2>&1)\"
                else
                    echo \"[UI Activator] \$(inner_tsp_on 2>&1)\"
                fi
                # The sampling below (eight dumpsys calls, a screenshot, 10 s of raw
                # cover touches) ran 3 s after every lid event of a session, on a
                # phone that is used all day (owner, 11-10: daily driving, heat):
                # now for the first six lid events of a session only; after that one
                # line per event, and the touch IC handling as before.
                # ONEOS_FOLD_DIAG=all samples every event, =0 none, a number that many.
                FDN='${ONEOS_FOLD_DIAG:-6}'; case \"\$FDN\" in all) FDN=1000000 ;; ''|*[!0-9]*) FDN=6 ;; esac
                [ -n \"\$FLIP\" ] && [ \$PASS = 1 ] && ( n=0; getevent -lq \$FLIP 2>/dev/null | while read typ code val rest; do
                    [ \"\$code\" = SW_LID ] || continue
                    n=\$((n + 1)); ts=\$(date +%T)
                    case \"\$val\" in
                        00000001) TSPLOG=\$(cover_tsp 1 2>&1) ;;
                        00000000) TSPLOG=\$(cover_tsp 0 2>&1) ;;
                    esac
                    if [ \$n -gt \$FDN ]; then
                        echo \"== \$ts event \$n: SW_LID \$val (00000001 = folded), not sampled; \$TSPLOG\" >> \$FD/fold_test.log
                        continue
                    fi
                    # Sampled in the background. Inline (run 31) the 3 s wait and the
                    # 10 s cover touch capture held the next lid event in the pipe: a
                    # fold undone within a second (event 7, the cover shows for about
                    # 1 s in the recording) was logged as folded in state 3 and its
                    # unfold never made the log. Each block is written in one go so
                    # overlapping samples do not interleave.
                    ( sleep 3
                      { echo \"== \$ts event \$n: SW_LID \$val (00000001 = folded), sampled \$(date +%T)\"
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_state print-state 2>&1
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys device_state 2>/dev/null | grep -E 'mCommittedState|mPendingState|mBaseState|mOverrideState' | head -4
                        # Run 44: the hinge reading behind HALF_OPENED (the fold
                        # line stays -flat until an unfold settles in OPENED) and the
                        # density each panel got (inner 420, cover 480 expected).
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys device_state 2>/dev/null | grep -A2 mLastHingeAngleSensorEvent
                        echo \"density: \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/wm density -d 0 2>&1 | tr '\n' ' ')\"
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys power 2>/dev/null | grep -m1 -E 'mWakefulness='
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display 2>/dev/null | grep -m1 -o 'mCurrentLayout=.*' | cut -c1-400
                        $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys input 2>/dev/null | grep -E '^  Device [0-9]+: sec_touchscreen|Touch Input Mapper \\(mode'
                        for b in panel0 panel1; do echo \"\$b-backlight \$(cat /sys/class/backlight/\$b-backlight/brightness 2>/dev/null)\"; done
                        [ -n \"\$TSP2\" ] && echo \"\$TSPLOG; after 3 s enabled \$(cat \$TSP2/enabled 2>&1), inhibited \$(cat \$TSP2/input/inhibited 2>&1)\"
                        # What the touch driver made of it (refused while it thinks
                        # the phone is open, already on, failed to power up).
                        [ -n \"\$TSP2\" ] && dmesg 2>/dev/null | grep -i -E 'sec_input|enabled|fold' | tail -n 20
                      } > \$FD/.event_\$n 2>&1
                      cat \$FD/.event_\$n >> \$FD/fold_test.log; rm -f \$FD/.event_\$n
                      $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/screencap -p /data/local/tmp/fold_\$n.png 2>/dev/null
                      cp $STAGE/data/local/tmp/fold_\$n.png \$FD/ 2>/dev/null
                      [ \"\$val\" = 00000001 ] && [ -n \"\$TS2\" ] && timeout 10 getevent -lt \$TS2 > \$FD/cover_touch_\$n.txt 2>&1
                      # Folded: the cover's size, cutout and the status bar inset apps
                      # get, about 15 s on (an app opened by then). Nothing run 11: apps
                      # on the cover started about 60 px down, under the drawn bar, and
                      # the 20/40/90 s rounds had only the inner panel to show.
                      if [ \"\$val\" = 00000001 ]; then
                          sleep 2
                          { echo \"== \$ts event \$n: folded, window state \$(date +%T)\"
                            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window displays 2>/dev/null |
                                grep -E 'init=|mDisplayCutout=|type=statusBars frame|type=displayCutout|overrideConfig=' | head -n 12 | cut -c1-400
                          } > \$FD/.event_\${n}c 2>&1
                          cat \$FD/.event_\${n}c >> \$FD/fold_test.log; rm -f \$FD/.event_\${n}c
                      fi
                      # Unfolded: the state again about 10 s on, to see whether a
                      # HALF_OPENED settles in OPENED (2) (run 44).
                      if [ \"\$val\" = 00000000 ]; then
                          sleep 7
                          { echo \"== \$ts event \$n: unfolded, sampled again \$(date +%T)\"
                            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd device_state print-state 2>&1
                            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys device_state 2>/dev/null | grep -E 'mCommittedState|mBaseState' | head -2
                            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys device_state 2>/dev/null | grep -A2 mLastHingeAngleSensorEvent
                          } > \$FD/.event_\${n}b 2>&1
                          cat \$FD/.event_\${n}b >> \$FD/fold_test.log; rm -f \$FD/.event_\${n}b
                      fi
                    ) &
                done ) </dev/null >/dev/null 2>&1 &
            fi
            # Wallpapers page probe. Run 31: on Home screen, Lock screen & style
            # the My theme header (dark card, All Flux themes) filled the first
            # screen, about 2400 px tall where its layout and the fragment ask for
            # 386dp = 984 px; the RRO card row below it was fine. Once that page is
            # the top app (oom_score_adj 0), save its view tree with frames
            # and a screenshot to diag_pages. Read-only, two captures at most,
            # polling a /proc file only; ONEOS_WALLPAPER_PROBE=0 skips it. Run 32:
            # dumpsys activity top 4 s later caught Settings Font instead (the user
            # had moved on), so dump every com.oplus.wallpapers activity, stopped
            # ones included, 2 s after it comes to the front.
            if [ '${ONEOS_WALLPAPER_PROBE:-1}' = 1 ]; then
                ( WD=$STAGE/diag_pages; mkdir -p \$WD; n=0; i=0; last=''
                  while [ \$n -lt 2 ] && [ \$i -lt 400 ]; do
                      i=\$((i + 1)); sleep 3
                      wp=\$(pidof com.oplus.wallpapers | awk '{print \$1}')
                      [ -n \"\$wp\" ] && [ \"\$wp\" != \"\$last\" ] || continue
                      [ \"\$(cat /proc/\$wp/oom_score_adj 2>/dev/null)\" = 0 ] || continue
                      sleep 2
                      n=\$((n + 1)); last=\$wp
                      timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys activity activity com.oplus.wallpapers > \$WD/wallpapers_top_\$n.txt 2>&1
                      timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/screencap -p /data/local/tmp/wallpapers_\$n.png 2>/dev/null
                      cp $STAGE/data/local/tmp/wallpapers_\$n.png \$WD/ 2>/dev/null
                  done ) </dev/null >/dev/null 2>&1 &
            fi
            # SIM attach APN (run 42). Each SIM's slot, the guest's sub id and the
            # preferred APN its telephony provider resolves (guest_prepare.sh
            # seeded One UI's for sub = slot + 1). Pixel guest, in the background.
            if [ $GUEST_OPLUS = 0 ]; then
                ( sleep 15
                  $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/content query --uri content://telephony/siminfo --projection _id:sim_id --where 'sim_id>=0' 2>/dev/null | grep '^Row: ' | while IFS= read -r row; do
                      sub=\$(echo \"\$row\" | sed -n 's/^Row: [0-9]* _id=\([0-9]*\),.*/\1/p')
                      slot=\$(echo \"\$row\" | sed -n 's/.* sim_id=\([0-9]*\).*/\1/p')
                      [ -n \"\$sub\" ] || continue
                      p=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/content query --uri content://telephony/carriers/preferapn/subId/\$sub --projection _id:name:apn 2>/dev/null | grep -m 1 '^Row: ' | sed 's/^Row: [0-9]* //')
                      echo \"[UI Activator] SIM slot \${slot:-?}: sub \$sub, preferred APN \${p:-none}\"
                  done ) </dev/null &
                # Comfort View (run 43: its switch did nothing; services.jar now
                # turns it into a color matrix, OneOSComfortView level 175): its
                # settings, SurfaceFlinger's color matrix, the overlay that decides
                # config_cv_available and the bridge's log, 60 s after Home, in
                # diag_display. Read only.
                ( sleep 60; WD=$STAGE/diag_display; mkdir -p \$WD
                  for k in cv_enabled cv_preferred_intensity cv_dynamic_enabled; do echo \"\$k=\$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get system \$k 2>&1)\"; done > \$WD/cv.txt
                  timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys SurfaceFlinger 2>&1 | grep -i -E -A6 'color ?matrix|colortransform' > \$WD/sf_color.txt
                  timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay lookup android android:bool/config_cv_available > \$WD/cv_overlay.txt 2>&1
                  timeout 10 logcat -d -s OneOSComfortView DisplayTransformManager 2>/dev/null | tail -n 20 > \$WD/cv_log.txt ) </dev/null >/dev/null 2>&1 &
            fi
            echo '[UI Activator] Creating missing app data dirs...'
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/local/tmp/fix_app_dirs.sh 2>/dev/null || true

            # Bring apps: install what bring-collect left for this guest and lay its One UI data over it.
            # The script is the one guest_start.sh wrote; it runs beside this pass, is safe to cut short,
            # and logs to oneos_bring.log in the guest data (also after a guest soft reboot: one run at a time).
            if [ -f $STAGE/data/oneos_bring_restore.sh ] && [ -d $STAGE/data/oneos_bring ]; then
                ( $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_bring_restore.sh ) </dev/null >/dev/null 2>&1 &
                echo '[UI Activator] Bring apps: restore started (oneos_bring.log in the guest data)'
            fi

            # Galaxy Z Fold8, Find N6 set: AOD, widgets, taskbar and the hinge relay in the guest.
            if { [ \"${ONEOS_PROFILE:-}\" = f8 ] || [ \"${ONEOS_PROFILE:-}\" = f8u ]; } && grep -q coloros17-findn6 \"$STAGE/.oneos_stage\" && [ -f \"$STAGE/data/oneos_fold8/runtime.sh\" ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_fold8/runtime.sh runtime >\"$STAGE/fold8_runtime.log\" 2>&1 || echo '[UI Activator] Fold8 runtime setup failed; see fold8_runtime.log'
            fi

            # ColorOS wallpaper AOD (0.4.97): runs earlier before dismissing bootanim while awake.

            # Pixel Fold8 / Fold8 Ultra: start the system-UID sensor reader in the guest namespace
            # (fold8_pixel.sh prepare made runtime.sh only for those two sets).
            if { [ \"${ONEOS_PROFILE:-}\" = f8 ] || [ \"${ONEOS_PROFILE:-}\" = f8u ]; } && grep -qE '\"set\": \"(pixel-f8u?|lineage|infinityx)\",' \"$STAGE/.oneos_stage\" && [ -f \"$STAGE/data/oneos_pixel_hinge/runtime.sh\" ]; then
                $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_pixel_hinge/runtime.sh runtime >\"$STAGE/pixel_hinge_runtime.log\" 2>&1 || echo '[UI Activator] Pixel hinge relay unavailable; native sensor fallback active'
            fi

            # Populate network permissions for all installed packages
            for uid in \$($BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/pm list packages -U 2>/dev/null | grep -o 'uid:[0-9]*' | cut -d: -f2 | sort -u); do
                [ -n \"\$uid\" ] || continue
                b0=\$(printf \"%02x\" \$((uid & 0xff)))
                b1=\$(printf \"%02x\" \$(((uid >> 8) & 0xff)))
                b2=\$(printf \"%02x\" \$(((uid >> 16) & 0xff)))
                b3=\$(printf \"%02x\" \$(((uid >> 24) & 0xff)))
                bpftool map update pinned /sys/fs/bpf/netd_shared/map_netd_uid_permission_map key hex \$b0 \$b1 \$b2 \$b3 value hex 0c 2>/dev/null || true
            done

            # Ensure default routing
            DEF_IF=\$(ip route | grep -o 'dev [^ ]*' | head -n 1 | awk '{print \$2}')
            [ -n \"\$DEF_IF\" ] && ip route add default dev \"\$DEF_IF\" 2>/dev/null || true

            # Mount emulated primary storage
            $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/sm mount \"emulated;0\" 2>/dev/null || true
            # Wifi: ColorOS boots scan-only (wifi_on=0) and One UI's supplicant
            # has exited. Turning Wi-Fi on makes the guest ask servicemanager for
            # the supplicant, so the host init starts Samsung's. wifi_on then
            # persists in the staged /data.
            if [ \"\$(cat $STAGE/host_wifi_on 2>/dev/null)\" = 1 ]; then
                (
                    $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd wifi set-wifi-enabled enabled 2>&1 | head -2
                    n=0
                    while [ \$n -lt 15 ]; do
                        service check android.hardware.wifi.supplicant.ISupplicant/default 2>/dev/null | grep -q ': found' && break
                        n=\$((n + 1)); sleep 1
                    done
                    SVC=\$(cat $STAGE/host_supplicant_svc 2>/dev/null)
                    if [ \$n -ge 15 ] && [ -n \"\$SVC\" ]; then
                        echo \"[UI Activator] wifi: supplicant not started on request, ctl.start \$SVC\"
                        setprop ctl.start \$SVC
                    fi
                    echo \"[UI Activator] wifi: supplicant \$(service check android.hardware.wifi.supplicant.ISupplicant/default 2>/dev/null | cut -d: -f2) after \${n}s\"
                    # Run 42 (Pixel): scans ran, no network was joined and the
                    # Internet page looked empty. 45 s after Wi-Fi came on, the
                    # guest's own status, scan results, saved networks and scanner
                    # state in diag_wifi (network names only there, never in this
                    # log). In the background. None of it needs verbose logging (set
                    # above; run 43: switching it on here gave the debug text).
                    if [ $GUEST_OPLUS = 0 ]; then
                        rm -rf $STAGE/diag_wifi
                        ( sleep 45; mkdir -p $STAGE/diag_wifi
                          for c in status list-scan-results list-networks is-verbose-logging; do echo \"== cmd wifi \$c\"; timeout 15 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd wifi \$c 2>&1; done > $STAGE/diag_wifi/wifi.txt
                          { echo '== dumpsys wifi (verbose)'; timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys wifi 2>&1 | grep -m2 -i verbose; } >> $STAGE/diag_wifi/wifi.txt
                          timeout 20 $BB nsenter -t \$PID -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys wifiscanner > $STAGE/diag_wifi/wifiscanner.txt 2>&1 ) </dev/null >/dev/null 2>&1 &
                        echo '[UI Activator] wifi: status, scan results and saved networks to diag_wifi in 45 s'
                    fi
                )
            fi
            break
        fi
    fi
done
# This boot's pass is done: wait for a soft reboot of the guest, or for its
# system_server to be replaced without one. The latter happens after a guest
# framework crash/watchdog restart: softreboot.gen does not change, but helpers
# tied to the old PID (notably edmnativehelper) exit. Without checking the PID
# here the activator waits forever and every later camera open loses five
# seconds to the missing Knox service.
while [ \"\$(cat $STAGE/tmp/softreboot.gen 2>/dev/null)\" = \"\$GEN\" ]; do
    sleep 2
    [ -f $STAGE/data/oneos_rec_stop ] && exit 0
    [ -f $STAGE/guest_mntns ] || exit 0
    NPID=\$(pidof system_server | awk '{print \$1}')
    if [ -n \"\$NPID\" ] && [ \"\$NPID\" != \"\$PID\" ]; then
        echo \"[UI Activator] guest system_server changed \$PID -> \$NPID without a soft-reboot generation; starting another pass\"
        break
    fi
done
NGEN=\$(cat $STAGE/tmp/softreboot.gen 2>/dev/null); PASS=\$((PASS + 1))
rm -f \"$STAGE/guest_boot_done\"
if [ \"\$NGEN\" != \"\$GEN\" ]; then
    GEN=\$NGEN
    echo \"[UI Activator] soft reboot of the guest (generation \$GEN): pass \$PASS, waiting for its new boot\"
else
    echo \"[UI Activator] guest framework restart: pass \$PASS, waiting for its new boot\"
fi
done
"
cat > "$STAGE/tmp/ui_activator.sh" <<UIAEOF && chmod 0700 "$STAGE/tmp/ui_activator.sh"
$UIA
UIAEOF
unset UIA
$BB sh "$STAGE/tmp/ui_activator.sh" </dev/null >/data/local/tmp/ui_activator.log 2>&1 &

# Samsung CPU/GPU votes survive the host framework; capability-detected on every profile.
# 0.4.38: only with the heat cap off (Cool down when hot, Advanced). With it on, the heat cap
# below caps from 45 C and lifts One UI's stale vote itself; the worker only releases under
# 38 C and caps after a release, so a hot guest had no cap at all (F8U, Find N6 global:
# 55.6 C skin at full clock).
if [ "${ONEOS_HEAT_CAP:-1}" != 1 ]; then
    STAGE="$STAGE" BB="$BB" "$BB" nohup /system/bin/sh "$STAGE/fold8_coloros.sh" performance-worker </dev/null >>"$STAGE/performance_handover.log" 2>&1 &
else
    echo "$(date +%T) heat cap on: the worker is not started (the heat cap owns the limits)" >> "$STAGE/performance_handover.log"
fi

# Session sampler (run 44: nothing was recorded after the 90 s round; window
# blur went off and on with the guest's thermal status, not the setting, while
# One UI's last CPU cap stayed). Every 30 s until the return, one line in
# $STAGE/diag_series.txt: time, the guest's thermal status and skin
# temperature (its thermal service on the shared HAL), each cpufreq policy's
# scaling_max_freq/cpuinfo_max_freq, WindowManager's mBlurEnabled,
# disable_window_blurs, battery level and status. Read only, each guest call
# with a timeout; until the guest's system_server runs only the kernel's
# values. It stops once return_to_oneui.sh has started (data/oneos_rec_stop,
# its first step; its pkill of system_server matches this command line too)
# or the guest's namespace record is gone. Out of the app cgroup, like the
# watcher, so it outlives the app that started the switch. Also, in
# $STAGE/cpu_top.log (collected with the stage's logs), the six busiest
# processes over one second and the CPU totals (HyperOS run 11: 42-44 C skin
# all session and nothing said which process kept the CPU busy).
# 0.5.51 (owner: "Disable all logs when we are talking live"): not with Full session logs off.
if [ "${ONEOS_FULL_LOGS:-1}" = 1 ]; then
$BB sh -c "
    echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    F=$STAGE/diag_series.txt
    T=$STAGE/cpu_top.log
    echo \"# \$(date) OneOS session sampler: every 30 s, CPU totals and the six busiest processes over 1 s (%CPU of one core)\" > \$T
    echo \"# \$(date) OneOS session sampler, one line every 30 s: time, thermal status, skin C, policyN=scaling_max_freq/cpuinfo_max_freq kHz, mBlurEnabled, disable_window_blurs, battery %,status\" > \$F
    while true; do
        [ -f $STAGE/data/oneos_rec_stop ] && { echo \"# \$(date +%T) the return started: sampler stopped\" >> \$F; exit 0; }
        [ -s $STAGE/guest_mntns ] || { echo \"# \$(date +%T) no guest namespace record: sampler stopped\" >> \$F; exit 0; }
        t0=\$(date +%s)
        P=\$(pidof system_server | awk '{print \$1}')
        st=''; sk=''; bl=''; dw=''
        if [ -n \"\$P\" ]; then
            TH=\$(timeout 10 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys thermalservice 2>/dev/null)
            st=\$(echo \"\$TH\" | sed -n 's/^Thermal Status: *\([0-9][0-9]*\).*/\1/p' | head -n 1)
            sk=\$(echo \"\$TH\" | sed -n '/^Current temperatures from HAL/,/^[^[:space:]]/p' | sed -n 's/.*mValue=\([-0-9.]*\), mType=[0-9]*, mName=SKIN,.*/\1/p' | head -n 1)
            bl=\$(timeout 10 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window windows 2>/dev/null | grep -m 1 -o 'mBlurEnabled=[a-z]*' | sed 's/.*=//')
            dw=\$(timeout 10 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get global disable_window_blurs 2>/dev/null)
        fi
        c=''
        for p in /sys/devices/system/cpu/cpufreq/policy*; do
            [ -r \$p/scaling_max_freq ] && c=\"\$c \${p##*/}=\$(cat \$p/scaling_max_freq 2>/dev/null)/\$(cat \$p/cpuinfo_max_freq 2>/dev/null)\"
        done
        bc=\$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)
        bs=\$(cat /sys/class/power_supply/battery/status 2>/dev/null | tr ' ' _)
        echo \"\$(date +%T) thermal=\${st:--} skin=\${sk:--}\$c blur=\${bl:--} disable_window_blurs=\${dw:--} battery=\${bc:-?}%,\${bs:-?}\" >> \$F
        TOP=\$(timeout 10 top -b -n 1 -d 1 -m 6 -s 1 -o %CPU,PID,NAME 2>/dev/null)
        echo \"\$(date +%T) \$(echo \"\$TOP\" | grep -m 1 'cpu ' | tr -s ' ') |\$(echo \"\$TOP\" | awk '\$1 ~ /^[0-9.]+\$/ && \$2 ~ /^[0-9]+\$/ { printf \" %s %s\", \$1, \$3 }')\" >> \$T
        # A shell tool at half a core or more: its command line and its parent's (A06 One UI 9.5 02847e30: an awk
        # at a full core all session, never named; the guest's system_server starved and died).
        for bp in \$(echo \"\$TOP\" | awk '\$1 ~ /^[0-9.]+\$/ && \$1 >= 50 && (\$3 == \"awk\" || \$3 == \"busybox\" || \$3 == \"sh\" || \$3 == \"cat\") { print \$2 }'); do
            pp=\$(awk '{ print \$4 }' /proc/\$bp/stat 2>/dev/null)
            echo \"\$(date +%T)   \$bp: \$(tr '\\0' ' ' < /proc/\$bp/cmdline 2>/dev/null | cut -c1-200) <- \$pp: \$(tr '\\0' ' ' < /proc/\$pp/cmdline 2>/dev/null | cut -c1-200)\" >> \$T
        done
        s=\$((t0 + 30 - \$(date +%s))); [ \$s -gt 0 ] || s=1
        sleep \$s
    done
" </dev/null >/dev/null 2>&1 &
fi
echo "Session sampler: every 30 s to $STAGE/diag_series.txt"

# ColorOS's Screen colour mode on a Galaxy (owner 12-02, A36 ColorOS: "no Vivid/vibrant colour mode"; also asked
# on the A57 and S25 Ultra). guest_prepare.sh declares oplus.software.display.colormode_support where Samsung's
# mDNIe has a mode node, so Settings > Display shows Screen colour mode; this bridge sets the guest's colour
# saturation when it changes (Vivid 1.15, Natural 0.8). ONEOS_GUEST_COLOR_MODE=0 leaves both out.
if [ $GUEST_OPLUS = 1 ] && [ "${ONEOS_GUEST_COLOR_MODE:-1}" = 1 ] && [ -w /sys/class/mdnie/mdnie/mode ] && command -v abx2xml >/dev/null 2>&1; then
    cat > "$STAGE/oneos_colormode.sh" <<'COLORMODEEOF'
#!/system/bin/sh
# ColorOS's Screen colour mode on a Galaxy's panel: oneos_colormode.sh <stage> <busybox>. Settings > Display > Screen
# colour mode writes oplus_customize_color_mode (secure; 0 Vivid, 1 Natural; Pro mode 6, 20 sRGB, 21 P3) for OPPO's
# display service, which a Galaxy has not. Samsung's mDNIe modes only moved this panel's white point (A36 12-03: "just
# warmer"), so the colour itself goes through the guest's SurfaceFlinger saturation (transaction 1022, as Android's own
# colour modes use it): Vivid 1.15, Natural 0.8, Cinematic 1.0 (owner's pick, 12-03); the panel keeps One UI's mDNIe mode.
# Sleeps 30 s while screen is off; when lit, only calls SurfaceFlinger when mode or guest SF PID changes (or retrying boot).
STAGE=$1
BB=${2:-busybox}
F=$STAGE/data/system/users/0/settings_secure.xml
L=$STAGE/colormode.log
echo "$(date +%T) start (panel stays in One UI's mDNIe mode: $(cat /sys/class/mdnie/mdnie/mode 2>/dev/null))" >> $L
last=''; lastm=''; s=''; applied_sf=''; retries=0; logged_fail=0
bl_on() {
    for _b in /sys/class/backlight/panel0-backlight/brightness /sys/class/backlight/panel/brightness /sys/class/backlight/panel0/brightness; do
        [ -r "$_b" ] || continue
        _v=$(cat "$_b" 2>/dev/null)
        case "$_v" in ''|0|*[!0-9]*) ;; *) return 0 ;; esac
    done
    return 1
}
guest_sf_pid() {
    _gns=$(cat "$STAGE/guest_mntns" 2>/dev/null)
    [ -n "$_gns" ] || return 1
    for _p in $(pidof surfaceflinger 2>/dev/null); do
        if [ "$(readlink "/proc/$_p/ns/mnt" 2>/dev/null)" = "$_gns" ]; then
            echo "$_p"
            return 0
        fi
    done
    return 1
}
apply() {
    _cur_sf="$1"
    [ -n "$_cur_sf" ] && [ -n "$s" ] || return 1
    $BB nsenter -t "$_cur_sf" -m /system/bin/sh /data/oneos_genv.sh /system/bin/service call SurfaceFlinger 1022 f $s >/dev/null 2>&1
}
while :; do
    [ -f $STAGE/data/oneos_rec_stop ] && break
    [ -s $STAGE/guest_mntns ] || break
    if ! bl_on; then
        sleep 30
        continue
    fi
    changed=0
    m=$(stat -c %Y $F 2>/dev/null)
    if [ -n "$m" ] && [ "$m" != "$lastm" ]; then
        lastm=$m
        # Text or Android binary XML: SettingsProvider writes either (A36 12-03: text, and abx2xml read nothing).
        if [ "$(head -c 5 $F 2>/dev/null)" = "<?xml" ]; then x=$(cat $F 2>/dev/null); else x=$(abx2xml $F - 2>/dev/null); fi
        v=$(printf '%s\n' "$x" | sed -n 's/.*name="oplus_customize_color_mode" value="\([0-9]*\)".*/\1/p' | head -n 1)
        [ -n "$v" ] || v=0
        if [ "$v" != "$last" ]; then
            last=$v
            changed=1
            retries=0
            logged_fail=0
            case $v in 0|6) s=1.15 ;; 1|20) s=0.8 ;; 21) s=1.0 ;; *) s='' ;; esac
        fi
    fi
    if [ -n "$s" ]; then
        cur_sf=$(guest_sf_pid)
        need_apply=0
        if [ "$changed" = 1 ]; then
            need_apply=1
        elif [ -n "$cur_sf" ] && [ "$cur_sf" != "$applied_sf" ]; then
            need_apply=1
            if [ -n "$applied_sf" ]; then
                retries=0
                logged_fail=0
            fi
        elif [ -z "$applied_sf" ] && [ "$retries" -lt 24 ]; then
            need_apply=1
        fi
        if [ "$need_apply" = 1 ]; then
            if [ -n "$cur_sf" ] && apply "$cur_sf"; then
                applied_sf="$cur_sf"
                retries=0
                logged_fail=0
                echo "$(date +%T) ColorOS colour mode $last: saturation $s (sf=$cur_sf)" >> $L
            else
                retries=$((retries + 1))
                if [ "$logged_fail" = 0 ] && [ "$retries" -ge 24 ]; then
                    echo "$(date +%T) ColorOS colour mode $last: not applied (${s:-no saturation for it})" >> $L
                    logged_fail=1
                fi
            fi
        fi
    elif [ "$changed" = 1 ]; then
        echo "$(date +%T) ColorOS colour mode $last: not applied (no saturation for it)" >> $L
    fi
    sleep 5
done
echo "$(date +%T) stop" >> $L
COLORMODEEOF
    chmod 700 "$STAGE/oneos_colormode.sh"
    $BB sh -c "echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null; exec /system/bin/sh $STAGE/oneos_colormode.sh $STAGE $BB" </dev/null >/dev/null 2>&1 &
    echo "Screen colour mode: ColorOS's setting drives Samsung's mDNIe ($STAGE/colormode.log)"
fi

# Fingerprint from AOD, Pixel 18 on an optical in-display sensor (12-06, owner, A36: "fingerprint on aod doesnt work").
# On AOD Samsung's touch IC is in its low-power gesture mode and reports nothing at the sensor until One UI has asked
# for it (fod_enable,1,1,0 + fod_lp_mode,1 + set_fod_rect; ColorOS needed the same, 11-18); then it reports each
# press as "FOD PRESS"/"FOD RELEASE" (a uevent and a kernel line), never as a touch. A Pixel gets that press from its
# own touch firmware; here this helper hands it to SystemUI (cmd statusbar udfps simFingerDown/simFingerUp), whose
# fingerprint path lights the spot and asks Samsung's HAL as for any touch. The IC sends a press in bursts 30 ms
# apart, so the finger is up only after 300 ms without a press (2 s at most). Needs the panel's normal mode on AOD
# (UI activator, above): a local HBM write in the low-power mode reports the panel dead. Live: "fingerprint opens on
# first attempt". The commands go again every 20 s (One UI's own service may change them); gone with the guest.
# ONEOS_GUEST_AOD_FP=0 leaves it out.
if [ $GUEST_P18 = 1 ] && [ "${ONEOS_GUEST_AOD_FP:-1}" = 1 ] && [ -f "$STAGE/data/system/oneos_fp_lhbm" ] &&
   [ -w /sys/class/sec/tsp/cmd ] && grep -q 'fod_lp_mode' /sys/class/sec/tsp/cmd_list 2>/dev/null &&
   [ -s "$STAGE/data/system/oneos_udfps" ]; then
    cat > "$STAGE/oneos_aodfp.sh" <<'AODFPEOF'
#!/system/bin/sh
# Fingerprint from AOD: oneos_aodfp.sh <stage> <busybox>. Samsung's touch IC press on the sensor -> SystemUI's udfps.
STAGE=$1
BB=${2:-busybox}
L=$STAGE/aodfp.log
T=/sys/class/sec/tsp
D=$STAGE/aodfp.d
mkdir -p $D; echo 0 > $D/tok; echo up > $D/st
set -- $(cat $STAGE/data/system/oneos_udfps)
X=$1; Y=$2; R=$3
RECT="$((X - R)),$((Y - R)),$((X + R)),$((Y + R))"
fod() { for c in fod_enable,1,1,0 fod_lp_mode,1 set_fod_rect,$RECT; do echo $c > $T/cmd 2>/dev/null; done; }
fod
echo "$(date +%T) start: sensor $X,$Y r$R, the touch IC $(cat $T/cmd_result 2>/dev/null)" > $L
n=0
sb() {
    G=''
    for p in $(pidof system_server); do [ -e /proc/$p/root/data/oneos_genv.sh ] && G=$p; done
    [ -n "$G" ] && $BB timeout 10 $BB nsenter -t $G -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd statusbar udfps $1 >/dev/null 2>&1
    n=$((n + 1)); [ $n -le 20 ] && echo "$(date +%T) $1" >> $L
}
up() { if [ "$(cat $D/tok)" = "$1" ] && [ "$(cat $D/st)" = down ]; then echo up > $D/st; sb simFingerUp; fi; }
# The IC's settings again every 20 s, and the end of the session.
( while [ -s $STAGE/guest_mntns ] && [ ! -f $STAGE/data/oneos_rec_stop ]; do sleep 20; fod; done
  for p in $(pidof dmesg); do grep -q ONEOS_AODFP /proc/$p/environ 2>/dev/null && kill $p; done ) &
ONEOS_AODFP=1 /system/bin/dmesg -w 2>/dev/null | while read -r l; do
    case "$l" in
        *"sec_cmd_send_gesture_uevent: FOD PRESS"*)
            t=$(($(cat $D/tok) + 1)); echo $t > $D/tok
            # Awake, the IC reports the finger as a touch and SystemUI has it already.
            if [ "$(cat $D/st)" = up ] && [ "$(cat $T/enabled 2>/dev/null)" != 1 ]; then
                echo down > $D/st; sb simFingerDown
                ( sleep 2; up $t ) &
            fi ;;
        *"sec_cmd_send_gesture_uevent: FOD RELEASE"*)
            t=$(cat $D/tok); ( sleep 0.3; up $t ) & ;;
    esac
done
echo "$(date +%T) stop" >> $L
AODFPEOF
    chmod 700 "$STAGE/oneos_aodfp.sh"
    $BB sh -c "echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null; exec /system/bin/sh $STAGE/oneos_aodfp.sh $STAGE $BB" </dev/null >/dev/null 2>&1 &
    echo "Fingerprint from AOD: Samsung's touch IC press on the sensor goes to SystemUI ($STAGE/aodfp.log)"
fi

# 0.5.67 (owner, A36 Pixel 18 12-10: "how tf ColorOS became so smooth"): ColorOS, made for Snapdragon, has its
# framework tell Qualcomm's perf HAL what draws (ANDR-PERF locks, UIFirst: S22+ and S26+ ColorOS reports), which
# marks those threads low-latency and boosted in WALT, the kernel's scheduler. Pixel's framework is made for
# Tensor and never calls it (no ANDR-PERF line in a Pixel 18 session). This helper does the marking itself:
# every 3 s it reads the top-app group and marks the main and RenderThread threads of each app it has not seen
# (pid and start time), and the window animation threads of SystemUI and system_server. Live on the A36, Pixel 18:
# "definitely slightly better". Qualcomm WALT kernels only; ColorOS marks its own. ONEOS_GUEST_UX_BOOST=0 leaves it.
# 0.5.78 (pull request #520, digoxi): also the display threads, the guest's SurfaceFlinger (found by its root, never
# One UI's) and the vendor composer's, read again only when one of them restarts or its thread count changes, and
# the top-app list read without a cat and a tr every 3 s. The composer is the phone's own process: the return stops
# this loop first (data/oneos_rec_stop) and restarts the composer later (return_to_oneui.sh), so One UI's starts
# unmarked. ONEOS_GUEST_UX_BOOST_DISPLAY=0 marks the app threads only.
if [ $GUEST_OPLUS = 0 ] && [ "${ONEOS_GUEST_UX_BOOST:-1}" = 1 ] && [ -w /proc/sys/walt/sched_low_latency ] &&
   [ -w /proc/sys/walt/sched_per_task_boost ] && [ -d /dev/cpuset/top-app ]; then
    cat > "$STAGE/oneos_uxboost.sh" <<'UXBOOSTEOF'
#!/system/bin/sh
# WALT low latency + per-task boost for the drawing threads: oneos_uxboost.sh <stage> [display threads 0|1].
STAGE=$1
DISP=${2:-1}
W=/proc/sys/walt
L=$STAGE/uxboost.log
SEEN=' '
SF_PID=''
SF_KEY=''
COMP_PID=''
COMP_KEY=''
tick=0
disp_n=0
n=0
mark() { echo "$1 1" > $W/sched_low_latency 2>/dev/null; echo "$1 1" > $W/sched_per_task_boost 2>/dev/null; }
mark_display() {
    _sp=$1; _prev=$2
    read -r st < "/proc/$_sp/stat" 2>/dev/null || return 1
    set -- ${st##*) }
    _key="$_sp:${20}:${18}"
    [ "$_key" = "$_prev" ] && return 1
    _sm=0
    for t in /proc/$_sp/task/*; do
        read -r tn < "$t/comm" 2>/dev/null || continue
        case "$tn" in
            surfaceflinger|RenderEngine|TimerDispatch|app|"RE Completion"|composer-servic|composer|DISPLAY_THREAD|SDM_EventThread)
                mark "${t##*/}"; _sm=$((_sm + 1)) ;;
        esac
    done
    if [ $_sm -gt 0 ]; then
        disp_n=$((disp_n + 1))
        [ $disp_n -le 40 ] && echo "$(date +%T) display pid $_sp: $_sm thread(s)" >> $L
    fi
    return 0
}
echo "$(date +%T) start" > $L
last=''
while [ -s $STAGE/guest_mntns ] && [ ! -f $STAGE/data/oneos_rec_stop ]; do
    disp_check=0
    if [ "$DISP" = 1 ]; then
        if [ -n "$SF_PID" ] && [ ! -e "/proc/$SF_PID/root/data/oneos_genv.sh" ]; then
            SF_PID=''; SF_KEY=''; disp_check=1
        fi
        if [ -z "$SF_PID" ]; then
            for _p in $(pidof surfaceflinger 2>/dev/null); do
                [ -e "/proc/$_p/root/data/oneos_genv.sh" ] && { SF_PID=$_p; disp_check=1; break; }
            done
        fi
        if [ -n "$COMP_PID" ] && [ ! -d "/proc/$COMP_PID" ]; then
            COMP_PID=''; COMP_KEY=''; disp_check=1
        fi
        if [ -z "$COMP_PID" ] && { [ $disp_check -eq 1 ] || [ $((tick % 10)) -eq 0 ]; }; then
            for _cn in vendor.qti.hardware.display.composer-service vendor.qti.hardware.display.composer3-service android.hardware.graphics.composer3-service.qti; do
                _cp=$(pidof "$_cn" 2>/dev/null)
                if [ -n "$_cp" ]; then
                    COMP_PID=${_cp%% *}; disp_check=1; break
                fi
            done
        fi
        if [ $disp_check -eq 1 ] || [ $((tick % 10)) -eq 0 ]; then
            if [ -n "$SF_PID" ] && mark_display "$SF_PID" "$SF_KEY"; then SF_KEY=$_key; fi
            if [ -n "$COMP_PID" ] && mark_display "$COMP_PID" "$COMP_KEY"; then COMP_KEY=$_key; fi
        fi
        tick=$((tick + 1))
    fi
    cur=''
    if [ -r /dev/cpuset/top-app/cgroup.procs ]; then
        while read -r _p || [ -n "$_p" ]; do cur="$cur $_p"; done < /dev/cpuset/top-app/cgroup.procs
    fi
    if [ "$cur" != "$last" ]; then
        last=$cur
        NEW=' '
        for p in $cur; do
            read -r st < /proc/$p/stat 2>/dev/null || continue
            set -- ${st##*) }
            k="$p:${20}"
            NEW="$NEW$k "
            case "$SEEN" in *" $k "*) continue ;; esac
            # 0.5.69: the guest's own processes only. top-app also holds One UI's side, OneOS's helpers
            # (logcat, sleep, getevent started from the app while it was in front): S24U EvoX 0.5.68 report
            # marked 40 of them and logged no guest app.
            [ -e /proc/$p/root/data/oneos_genv.sh ] || continue
            read -r c < /proc/$p/cmdline 2>/dev/null
            case "$c" in /*|'') continue ;; esac
            m=0
            for t in /proc/$p/task/*; do
                read -r tn < $t/comm 2>/dev/null || continue
                case "$c:$tn" in
                    system_server:android.anim|system_server:android.anim.lf|system_server:android.display) ;;
                    system_server:*) continue ;;
                    *:RenderThread|*:wmshell.anim|*:wmshell.main|*:shell-transitio) ;;
                    *) [ "${t##*/}" = "$p" ] || continue ;;
                esac
                mark "${t##*/}"; m=$((m + 1))
            done
            n=$((n + 1)); [ $n -le 40 ] && echo "$(date +%T) $c: $m thread(s)" >> $L
        done
        # Only what is in top-app now: the list grew by every helper's sleep pid all session and was
        # searched for each process every 3 s.
        SEEN=$NEW
    fi
    sleep 3
done
echo "$(date +%T) stop" >> $L
UXBOOSTEOF
    chmod 700 "$STAGE/oneos_uxboost.sh"
    UXD=0; [ "${ONEOS_GUEST_UX_BOOST_DISPLAY:-1}" = 1 ] && UXD=1
    $BB sh -c "echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null; exec /system/bin/sh $STAGE/oneos_uxboost.sh $STAGE $UXD" </dev/null >/dev/null 2>&1 &
    if [ $UXD = 1 ]; then
        echo "UX boost: drawing, SurfaceFlinger and composer threads low-latency in WALT ($STAGE/uxboost.log)"
    else
        echo "UX boost: the drawing threads of the app in use, SystemUI and window animations low-latency in WALT ($STAGE/uxboost.log)"
    fi
fi

# 0.5.66 (owner, A36 Pixel 18 12-10: "feels like 60 Hz" in a dark room): the 12-06 60 Hz zone for AOD (brightness 0,
# UI activator above) also caught the awake screen at the lowest auto brightness (16/255 read as 0 by
# DisplayModeDirector): 60 Hz pinned, switching off, while in use. The zone is off from the start (refresh_rate_in_zone
# 0) and this watcher turns it on only while the guest is not awake (AOD), from its wakefulness.
# 0.5.68: dumpsys power (a process in the guest and a binder dump) only when the panel's backlight or dpms value
# changes (read every 2 s by the shell itself, no process), or once a minute; system_server's pid kept while it lives.
# ONEOS_GUEST_P18_AOD=0 leaves the AOD handling out, this with it.
if [ $GUEST_P18 = 1 ] && [ "${ONEOS_GUEST_P18_AOD:-1}" = 1 ]; then
    cat > "$STAGE/oneos_aodzone.sh" <<'AODZEOF'
#!/system/bin/sh
# oneos_aodzone.sh <stage> <busybox>: DisplayModeDirector's 60 Hz low zone on AOD only (Pixel 18).
STAGE=$1
BB=${2:-busybox}
L=$STAGE/aodzone.log
last=''; n=0; G=''; sig0=''; t=0
echo "$(date +%T) start" > $L
while [ -s $STAGE/guest_mntns ] && [ ! -f $STAGE/data/oneos_rec_stop ]; do
    sleep 2
    if [ -z "$G" ] || [ ! -e /proc/$G/root/data/oneos_genv.sh ]; then
        G=''; sig0=''; last=''
        for p in $(pidof system_server); do [ -e /proc/$p/root/data/oneos_genv.sh ] && G=$p; done
        [ -n "$G" ] || continue
    fi
    sig=''
    for f in /sys/class/backlight/*/brightness /sys/class/drm/card0-*/dpms; do v=''; read -r v < $f 2>/dev/null; sig="$sig $v"; done
    t=$((t + 1))
    [ "$sig" = "$sig0" ] && [ $t -lt 30 ] && continue
    sig0=$sig; t=0
    w=$($BB timeout 10 $BB nsenter -t $G -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys power 2>/dev/null | sed -n 's/^ *mWakefulness=//p' | head -n 1)
    case "$w" in Awake) z=0 ;; Dozing|Asleep) z=60 ;; *) continue ;; esac
    [ "$z" = "$last" ] && continue
    $BB timeout 10 $BB nsenter -t $G -m /system/bin/sh /data/oneos_genv.sh /system/bin/device_config override display_manager refresh_rate_in_zone $z >/dev/null 2>&1 &&
        $BB timeout 10 $BB nsenter -t $G -m /system/bin/sh /data/oneos_genv.sh /system/bin/device_config put display_manager refresh_rate_in_zone $z >/dev/null 2>&1 &&
        last=$z
    n=$((n + 1)); [ $n -le 40 ] && echo "$(date +%T) $w: refresh_rate_in_zone $z" >> $L
done
echo "$(date +%T) stop" >> $L
AODZEOF
    chmod 700 "$STAGE/oneos_aodzone.sh"
    $BB sh -c "echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null; exec /system/bin/sh $STAGE/oneos_aodzone.sh $STAGE $BB" </dev/null >/dev/null 2>&1 &
    echo "Pixel 18: 60 Hz zone on AOD only ($STAGE/aodzone.log)"
fi

# Heat cap (S25 Ultra af6c2b17; owner 2026-10-27: cap only when hot). One UI's
# heat control (SSRM) stops with One UI's system_server, and nothing in the
# guest caps the CPU: that session ran both clusters at full clock up to 54 C
# skin. Every 10 s the guest's SKIN temperature (its thermal service on the
# shared HAL, read as the sampler reads it) sets a level: from 45 C (Samsung's
# SEVERE) every cpufreq policy's scaling_max_freq is 80% of its
# cpuinfo_max_freq, from 47 C 65%, from 50 C 50%; a level ends 2 C under where
# it began. The first reading under 45 C lifts a cap One UI left (run 45: half
# clock for a whole session); after that the policies are written only when the
# level changes, each change logged in $STAGE/heat_cap.log. Only scaling_max_freq
# (the sysfs request) is written: the kernel's own thermal limits stay. It stops
# with the return (data/oneos_rec_stop) or when the guest's namespace record is
# gone, giving the policies their full clock back if it had capped them;
# return_to_oneui.sh stops it as well and does the same (heat_cap.active), for
# One UI's SSRM to set its own. ONEOS_HEAT_CAP=0 (Advanced: Cool down when hot
# off): no cap. Out of the app cgroup, like the sampler.
# Guest thermal status (Pixel; owner's go, 2026-11-06). Samsung's thermal HAL
# told Pixel CRITICAL at 49.6 C skin, and Pixel's JobScheduler holds every
# ordinary job from SEVERE on (ThermalStatusRestriction, fixed in its code):
# Play installs, the live wallpaper download, theme packs and icon styles never
# started while the phone was warm (test build 6, 14:46-14:50). The same loop
# gives the guest a status from the skin temperature instead: NONE under 47 C,
# LIGHT from 47, MODERATE from 50, SEVERE from 53 (1 C hysteresis), and from
# 56 C the HAL's own again, CRITICAL and SHUTDOWN included (cmd thermalservice
# override-status / reset; again after a guest system_server restart). The
# kernel's thermal limits and the cap above stay. It runs without the cap too
# (only the status then); ONEOS_GUEST_THERMAL_MAP=0 leaves the HAL's.
rm -f "$STAGE/heat_cap.active" "$STAGE/charge_bridge.active"
HEAT_CAP=0; [ "${ONEOS_HEAT_CAP:-1}" = 1 ] && HEAT_CAP=1
GUEST_THERMAL_MAP=0
# 0.5.56: Evolution X (evox17-*) too, the same Pixel framework and JobScheduler (EvoX audit, 12-01).
# 12-21 Hello UI on every One UI 9 phone: Hello UI (helloui17-*, AOSP framework) too.
[ "${ONEOS_GUEST_THERMAL_MAP:-1}" = 1 ] && grep -qE '^  "image": "(pixel|evox|helloui)' "$STAGE/.oneos_stage" 2>/dev/null && GUEST_THERMAL_MAP=1
# ColorOS too (0.5.20): Samsung's HAL says SEVERE from 45 C skin, and ColorOS throttles its frames and
# animations at SEVERE (A36 11-17, charging at 43-45 C: "superrrr laggy"; status NONE live: smooth again).
[ "${ONEOS_GUEST_THERMAL_MAP:-1}" = 1 ] && [ "$GUEST_OPLUS" = 1 ] && GUEST_THERMAL_MAP=1
# Samsung sec_battery charging bridge: One UI's SDHMS updates /sys/class/power_supply/battery/lcd
# (0=screen off full charge current, 1=screen on) and /sys/class/power_supply/battery/siop_level
# (0..100). Stopping One UI leaves lcd=1 even with screen off and leaves siop_level stuck at any
# throttled level (30/50/70) set during the switch, causing charging to stall or lose % on warmth.
CHARGE_BRIDGE=0
if [ "${ONEOS_CHARGE_BRIDGE:-1}" = 1 ] &&
    { [ -w /sys/class/power_supply/battery/siop_level ] || [ -w /sys/class/power_supply/battery/lcd ]; }; then
    CHARGE_BRIDGE=1
    : > "$STAGE/charge_bridge.active"
fi
if [ $HEAT_CAP = 1 ] || [ $GUEST_THERMAL_MAP = 1 ] || [ $CHARGE_BRIDGE = 1 ]; then
    [ $HEAT_CAP = 1 ] && : > "$STAGE/heat_cap.active"
    rm -f "$STAGE/cpufreq_max_limit.released" "$STAGE/policy0_scaling_min_freq.before"
    $BB sh -c "
    : oneos_heat_cap
    echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    F=$STAGE/heat_cap.log
    CFL=/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit
    OVER=/sys/devices/system/cpu/cpufreq_limit/over_limit
    BLCD=/sys/class/power_supply/battery/lcd
    BSIOP=/sys/class/power_supply/battery/siop_level
    if [ $HEAT_CAP = 1 ]; then
        echo \"# \$(date) OneOS heat cap: from 45, 47, 50 C skin every CPU policy at 80, 65, 50% of its top clock (2 C hysteresis); charging with the screen on, from 39.5, 42 C battery (or 44, 48 C direct charger) 80, 65%\" > \$F
    else
        echo \"# \$(date) OneOS heat cap off (Cool down when hot): the guest thermal/charging bridge only\" > \$F
    fi
    [ $GUEST_THERMAL_MAP = 1 ] && echo \"# guest thermal status from skin: NONE, LIGHT 47, MODERATE 50, SEVERE 53, the HAL status from 56 C (1 C hysteresis)\" >> \$F
    [ $CHARGE_BRIDGE = 1 ] && echo \"# sec_battery bridge: lcd synced to backlight, siop_level 100 (<42 C), 70 (42-43.9 C), 50 (44-45.9 C), 30 (>=46 C), 1 C hysteresis\" >> \$F
    full() {
        c=''
        if [ \"$HOST_LOW_POWER\" = 0 ] && [ -w \$CFL ] && [ \"\$(cat \$CFL 2>/dev/null)\" != -1 ]; then
            v=\$(cat \$CFL 2>/dev/null)
            echo -1 > \$CFL 2>/dev/null && echo \"\$v\" > $STAGE/cpufreq_max_limit.released
            c=\" cpufreq_max_limit=\$v->\$(cat \$CFL 2>/dev/null)\"
        fi
        if [ \"$HOST_LOW_POWER\" = 0 ] && [ -w \$OVER ] && [ \"\$(cat \$OVER 2>/dev/null)\" != -1 ]; then
            ov=\$(cat \$OVER 2>/dev/null)
            echo -1 > \$OVER 2>/dev/null
            c=\"\$c over_limit=\$ov->\$(cat \$OVER 2>/dev/null)\"
        fi
        for p in /sys/devices/system/cpu/cpufreq/policy*; do
            hw=\$(cat \$p/cpuinfo_max_freq 2>/dev/null)
            case \"\$hw\" in ''|*[!0-9]*) continue ;; esac
            echo \$hw > \$p/scaling_max_freq 2>/dev/null
            c=\"\$c \${p##*/}=\$(cat \$p/scaling_max_freq 2>/dev/null)/\$hw\"
        done
        echo \"\$(date +%T) \$1: full clock:\$c\" >> \$F
    }
    lvl=0; chl=0; chbl=0; slvl=0; llcd=-1; first=1; sfirst=1; tl=-1; lp=''; htick=0; prev_on=-1; p0_saved=''
    while true; do
        if [ -f $STAGE/data/oneos_rec_stop ] || [ ! -s $STAGE/guest_mntns ]; then
            [ \$lvl = 0 ] || full stopped
            if [ -z \"\$p0_saved\" ] && [ -f $STAGE/policy0_scaling_min_freq.before ] && [ ! -L $STAGE/policy0_scaling_min_freq.before ]; then
                p0_saved=\$(cat $STAGE/policy0_scaling_min_freq.before 2>/dev/null)
            fi
            if [ -n \"\$p0_saved\" ] && [ -w /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq ]; then
                echo \"\$p0_saved\" > /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq 2>/dev/null
            fi
            rm -f $STAGE/policy0_scaling_min_freq.before
            if [ $CHARGE_BRIDGE = 1 ]; then
                [ -w \$BLCD ] && echo 1 > \$BLCD 2>/dev/null
                [ -w \$BSIOP ] && echo 100 > \$BSIOP 2>/dev/null
            fi
            echo \"# \$(date +%T) stopped (the return started, or no guest namespace record)\" >> \$F
            exit 0
        fi
        on=0
        for b in /sys/class/backlight/*/brightness; do v=\$(cat \$b 2>/dev/null); case \"\$v\" in ''|0|*[!0-9]*) ;; *) on=1 ;; esac; done
        bt=\$(cat /sys/class/power_supply/battery/temp 2>/dev/null)
        case \"\$bt\" in ''|*[!0-9-]*) bt=300 ;; esac
        if [ $CHARGE_BRIDGE = 1 ]; then
            if [ -w \$BLCD ]; then
                cur_lcd=\$(cat \$BLCD 2>/dev/null)
                if [ \"\$cur_lcd\" != \"\$on\" ] || [ \"\$llcd\" != \"\$on\" ]; then
                    echo \$on > \$BLCD 2>/dev/null
                    llcd=\$on
                fi
            fi
            if [ -w \$BSIOP ] && [ \"$HOST_LOW_POWER\" = 0 ]; then
                slvl=\$(awk -v b=\"\$bt\" -v s=\$slvl 'BEGIN { t[1] = 420; t[2] = 440; t[3] = 460; while (s < 3 && b >= t[s + 1]) s++; while (s > 0 && b < t[s] - 10) s--; print s }')
                case \$slvl in 0) wsiop=100 ;; 1) wsiop=70 ;; 2) wsiop=50 ;; *) wsiop=30 ;; esac
                cur_siop=\$(cat \$BSIOP 2>/dev/null)
                if [ \"\$cur_siop\" != \"\$wsiop\" ] || [ \$sfirst = 1 ]; then
                    if [ \"\$cur_siop\" != \"\$wsiop\" ]; then
                        echo \$wsiop > \$BSIOP 2>/dev/null
                        if [ \"\$bt\" -lt 0 ] 2>/dev/null; then _bt_abs=\$((-bt)); _bt_s=\"-\$((_bt_abs / 10)).\$((_bt_abs % 10))\"; else _bt_s=\"\$((bt / 10)).\$((bt % 10))\"; fi
                        echo \"\$(date +%T) battery \$_bt_s C: siop_level \${cur_siop:-?} -> \$(cat \$BSIOP 2>/dev/null) (lcd=\$on)\" >> \$F
                    fi
                    sfirst=0
                fi
            fi
        fi
        if [ \"${ONEOS_GUEST_EXYNOS_PERF:-1}\" = 1 ] && [ \"${ONEOS_GUEST_POLICY0_MIN_CLAMP:-1}\" = 1 ] && [ -r /sys/devices/system/cpu/cpufreq/policy0/cpuinfo_min_freq ] && [ -w /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq ]; then
            if [ \$first = 1 ] || [ \"\$on\" != \"\$prev_on\" ]; then
                p0_hw_min=\$(cat /sys/devices/system/cpu/cpufreq/policy0/cpuinfo_min_freq 2>/dev/null)
                p0_cur_min=\$(cat /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq 2>/dev/null)
                case \"\$p0_hw_min:\$p0_cur_min\" in
                    *[!0-9:]*|:*) ;;
                    *) if [ \"\$p0_cur_min\" -gt \"\$p0_hw_min\" ] 2>/dev/null; then
                           if [ -z \"\$p0_saved\" ]; then
                               p0_saved=\"\$p0_cur_min\"
                               [ ! -e $STAGE/policy0_scaling_min_freq.before ] && [ ! -L $STAGE/policy0_scaling_min_freq.before ] &&
                                   echo \"\$p0_cur_min\" > $STAGE/policy0_scaling_min_freq.before 2>/dev/null
                           fi
                           echo \"\$p0_hw_min\" > /sys/devices/system/cpu/cpufreq/policy0/scaling_min_freq 2>/dev/null
                       fi ;;
                esac
            fi
        fi
        htick=\$((htick + 1))
        sample_therm=0
        if [ \$first = 1 ] || [ \"\$on\" != \"\$prev_on\" ] || [ \$lvl -gt 0 ] || [ \$tl -gt 0 ] || [ \$chl -gt 0 ] || [ \$chbl -gt 0 ]; then
            sample_therm=1
        elif [ \$on = 0 ]; then
            if [ \$bt -ge 390 ] 2>/dev/null || [ \$((htick % 6)) = 0 ]; then sample_therm=1; fi
        else
            if [ \$bt -ge 370 ] 2>/dev/null || [ \$((htick % 2)) = 0 ]; then sample_therm=1; fi
        fi
        prev_on=\$on
        sk=''
        if [ \$sample_therm = 1 ]; then
            P=\$(pidof system_server | awk '{print \$1}')
            [ -n \"\$P\" ] && sk=\$(timeout 10 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys thermalservice 2>/dev/null | sed -n '/^Current temperatures from HAL/,/^[^[:space:]]/p' | sed -n 's/.*mValue=\([-0-9.]*\), mType=[0-9]*, mName=[Ss][Kk][Ii][Nn][A-Za-z0-9_-]*,.*/\1/p' | head -n 1)
        fi
        # 0.5.73: the cap follows the hotter of the guest's skin sensor and the battery. A thermal HAL without a sensor
        # named SKIN left sk empty and nothing capped at all, and on the Z Flip5 (tester 12-12) the battery went from
        # 40.8 to 59.5 C in two minutes at 3 A while the skin sensor showed 47.6 C, so the cap stayed at 65 % and the
        # guest's own battery guard powered the phone off.
        if [ \$sample_therm = 1 ]; then
            _b=\$(cat /sys/class/power_supply/battery/temp 2>/dev/null)
            case \"\$_b\" in ''|*[!0-9]*) ;; *) _bt=\$((_b / 10)).\$((_b % 10))
                if [ -z \"\$sk\" ] || awk -v b=\"\$_bt\" -v s=\"\$sk\" 'BEGIN { exit !(b > s) }'; then
                    [ \"\${skin_src:-}\" = battery ] || echo \"\$(date +%T) battery \$_bt C is above the skin sensor (\${sk:-none}): the cap follows the battery\" >> \$F
                    skin_src=battery; sk=\$_bt
                else
                    skin_src=skin
                fi ;;
            esac
        fi
        if [ -n \"\$sk\" ] && [ $GUEST_THERMAL_MAP = 1 ] && [ -n \"\$P\" ]; then
            [ \"\$P\" = \"\$lp\" ] || { tl=-1; tf=''; }
            lp=\$P
            nt=\$(awk -v s=\"\$sk\" -v l=\$tl 'BEGIN { t[1] = 47; t[2] = 50; t[3] = 53; t[4] = 56; if (l < 0) l = 0; while (l < 4 && s >= t[l + 1]) l++; while (l > 0 && s < t[l] - 1) l--; print l }')
            if [ \"\$nt\" != \"\$tl\" ]; then
                if [ \"\$nt\" = 4 ]; then a=reset; w=\"the HAL status again\"; else a=\"override-status \$nt\"; w=\$nt; fi
                o=\$(timeout 10 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd thermalservice \$a 2>&1); rc=\$?
                r=\$(printf '%s' \"\$o\" | head -n 2 | tr '\\n' ' ')
                g=\${r:-ok}; [ \$rc = 0 ] || g=\"\$g rc=\$rc\"
                # Issue #526 (S24 FE ColorOS 17): the first samples came before the guest's system_server and its
                # thermalservice, and tl was set anyway, so the override never came. Only a status the guest took
                # counts; a failed one is tried again at the next sample, logged once while it fails the same way.
                tok=1; [ \$rc = 0 ] || tok=0
                case \"\$r\" in *\"Can't find service\"*) tok=0 ;; esac
                if [ \$tok = 1 ]; then
                    echo \"\$(date +%T) skin \$sk C: guest thermal status \$w (cmd thermalservice \$a: \$g)\" >> \$F
                    tl=\$nt; tf=''
                elif [ \"\$a \$g\" != \"\$tf\" ]; then
                    echo \"\$(date +%T) skin \$sk C: guest thermal status \$w not taken (cmd thermalservice \$a: \$g), tried again at the next sample\" >> \$F
                    tf=\"\$a \$g\"
                fi
            fi
        fi
        chg_now=0
        if [ -n \"\$sk\" ] && [ $HEAT_CAP = 1 ]; then
            new=\$(awk -v s=\"\$sk\" -v l=\$lvl 'BEGIN { t[1] = 45; t[2] = 47; t[3] = 50; while (l < 3 && s >= t[l + 1]) l++; while (l > 0 && s < t[l] - 2) l--; print l }')
            # 0.5.31 + all-charger extension + 0.5.57/0.5.59 warm/dex2oat gate: charging with the screen on.
            # One UI's SSRM holds peak boost clocks back while charging so CPU draw never exceeds PDIC/AFC/PPS
            # input current; apply both direct-charger temperature (44/48 C, 2 C hysteresis) and battery
            # temperature (39.5/42 C, 1.5 C hysteresis) across all non-USB fast chargers (including PDIC
            # direct=0), only once warm (skin >= 40 C or already charging-capped) and paused during dex2oat64.
            ch=0; chb=0; dt=0
            if [ \"\$(cat /sys/class/power_supply/battery/status 2>/dev/null)\" = Charging ]; then
                chg_now=1
            fi
            if [ \"\$chg_now\" = 1 ] &&
                [ \"\$(cat /sys/class/power_supply/usb/type 2>/dev/null)\" != USB ]; then
                if [ \"\$(cat /sys/class/power_supply/battery/dchg_temp_adc 2>/dev/null)\" != 0 ]; then
                    dt=\$(cat /sys/class/power_supply/battery/dchg_temp 2>/dev/null)
                    case \"\$dt\" in ''|*[!0-9]*) dt=0 ;; esac
                fi
                warm=\$(awk -v s=\"\$sk\" -v l=\$chl -v lb=\$chbl 'BEGIN { print (s + 0 >= 40 || l > 0 || lb > 0) ? 1 : 0 }')
                pidof dex2oat64 >/dev/null 2>&1 && warm=0
                if [ \$on = 1 ] && [ \$warm = 1 ]; then
                    [ \$dt -gt 0 ] && ch=\$(awk -v d=\$dt -v l=\$chl 'BEGIN { t[1] = 440; t[2] = 480; while (l < 2 && d >= t[l + 1]) l++; while (l > 0 && d < t[l] - 20) l--; print l }')
                    [ \"\$bt\" -gt 0 ] 2>/dev/null && chb=\$(awk -v b=\"\$bt\" -v l=\$chbl 'BEGIN { t[1] = 395; t[2] = 420; while (l < 2 && b >= t[l + 1]) l++; while (l > 0 && b < t[l] - 15) l--; print l }')
                fi
            fi
            chl=\$ch; chbl=\$chb
            [ \$ch -gt \$new ] && new=\$ch && sk=\"\$sk (charging, direct charger \$((dt / 10)) C)\"
            [ \$chb -gt \$new ] && new=\$chb && sk=\"\$sk (charging, battery \$((bt / 10)).\$((bt % 10)) C)\"
            if [ \"\$new\" = 0 ] && [ \$first = 1 ]; then
                capped=''
                for p in /sys/devices/system/cpu/cpufreq/policy*; do
                    [ \"\$(cat \$p/scaling_max_freq 2>/dev/null)\" = \"\$(cat \$p/cpuinfo_max_freq 2>/dev/null)\" ] || capped=1
                done
                if [ \"$HOST_LOW_POWER\" = 0 ]; then
                    if [ -w \$CFL ]; then
                        cfl_v=\$(cat \$CFL 2>/dev/null)
                        case \"\$cfl_v\" in ''|-1) ;; *) [ \"\$cfl_v\" -gt 0 ] 2>/dev/null && capped=1 ;; esac
                    fi
                    if [ -w \$OVER ]; then
                        over_v=\$(cat \$OVER 2>/dev/null)
                        case \"\$over_v\" in ''|-1) ;; *) [ \"\$over_v\" -gt 0 ] 2>/dev/null && capped=1 ;; esac
                    fi
                fi
                if [ -n \"\$capped\" ]; then full \"skin \$sk C, a cap from before the switch lifted\"
                else echo \"\$(date +%T) skin \$sk C: no cap\" >> \$F; fi
            elif [ \"\$new\" = 0 ] && [ \$lvl != 0 ]; then
                full \"skin \$sk C, level \$lvl to 0\"
            elif [ \"\$new\" = 0 ] && [ \"$HOST_LOW_POWER\" = 0 ]; then
                drift=''
                if [ -w \$CFL ]; then
                    cfl_v=\$(cat \$CFL 2>/dev/null)
                    case \"\$cfl_v\" in ''|-1) ;; *) [ \"\$cfl_v\" -gt 0 ] 2>/dev/null && drift=1 ;; esac
                fi
                if [ -w \$OVER ]; then
                    over_v=\$(cat \$OVER 2>/dev/null)
                    case \"\$over_v\" in ''|-1) ;; *) [ \"\$over_v\" -gt 0 ] 2>/dev/null && drift=1 ;; esac
                fi
                [ -n \"\$drift\" ] && full \"skin \$sk C, re-applied cpufreq_limit cap lifted\"
            elif [ \"\$new\" != 0 ] && [ \"\$new\" != \$lvl ]; then
                case \$new in 1) pct=80 ;; 2) pct=65 ;; *) pct=50 ;; esac
                c=''
                for p in /sys/devices/system/cpu/cpufreq/policy*; do
                    hw=\$(cat \$p/cpuinfo_max_freq 2>/dev/null)
                    case \"\$hw\" in ''|*[!0-9]*) continue ;; esac
                    echo \$((hw / 100 * pct)) > \$p/scaling_max_freq 2>/dev/null
                    c=\"\$c \${p##*/}=\$(cat \$p/scaling_max_freq 2>/dev/null)/\$hw\"
                done
                echo \"\$(date +%T) skin \$sk C, level \$lvl to \$new: \$pct%:\$c\" >> \$F
            fi
            lvl=\$new
        fi
        first=0
        _hc_slp=10
        if [ \"\$on\" = 0 ] && [ \"\$lvl\" = 0 ] && [ \"\${chg_now:-0}\" = 0 ] && [ \"\${bt:-0}\" -lt 390 ] 2>/dev/null; then
            _sk_i=\"\${sk%%.*}\"
            case \"\$_sk_i\" in
                ''|*[!0-9-]*) _hc_slp=45 ;;
                *) [ \"\$_sk_i\" -lt 43 ] 2>/dev/null && _hc_slp=45 ;;
            esac
        fi
        sleep \"\$_hc_slp\"
    done
" </dev/null >/dev/null 2>&1 &
    [ $HEAT_CAP = 1 ] && echo "Heat cap: on (from 45 C skin; every 10 s to $STAGE/heat_cap.log)"
    [ $HEAT_CAP = 1 ] || echo "Heat cap: off (ONEOS_HEAT_CAP=0, Cool down when hot off in Advanced)"
    [ $GUEST_THERMAL_MAP = 1 ] && echo "Guest thermal status: from the skin temperature, the HAL status from 56 C ($STAGE/heat_cap.log)"
else
    echo "Heat cap: off (ONEOS_HEAT_CAP=0, Cool down when hot off in Advanced); guest thermal status: the HAL's"
fi

# Panel keeper (0.4.55). The guests OneOS pins at their top refresh rate (no
# oplus-services.jar: Pixel, HyperOS, Nothing OS) could run a whole session with
# the panel at 24 Hz under a SurfaceFlinger at 120 Hz: 10-15 fps (reports since
# 0.4.38; guest_start.sh, oneos_sf_kick.sh). ColorOS and Infinity-X switch modes
# themselves and came back to 120 Hz on their own. Every 15 s the panel's rate
# (/sys/class/lcd/panel/vrr, its first field) is read; under 48 Hz twice running
# with a backlight on, the guest's /data/oneos_sf_kick.sh takes every display
# through another mode back to its top one, which makes the composer program the
# panel (at most 40 times a session). A 60 Hz setting is left alone. Sysfs reads
# only between kicks; it ends itself with the return (data/oneos_rec_stop) or
# when the guest's namespace record is gone, like the heat cap. Logged in
# $STAGE/panel_keeper.log. ONEOS_GUEST_SF_PIN=0: not started.
# Local HBM keeper (0.5.18): the guest lights the fingerprint spot only while a finger is on the sensor
# (OneOSSehTouch, ~1 s); a spot still on 10 s later was left by a touch whose up never came (or by anything
# else) and would glow on the panel until the return. Every 5 s; three readings in a row other than 0: off.
# Logged in $STAGE/lhbm_keeper.log; ends with the return, like the panel keeper.
rm -f "$STAGE/lhbm_keeper.log"
if [ -w /sys/class/lcd/panel/local_hbm ]; then
    $BB sh -c "
    : oneos_lhbm_keeper
    echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    F=$STAGE/lhbm_keeper.log; H=/sys/class/lcd/panel/local_hbm
    echo \"# \$(date) OneOS local HBM keeper: every 2 s; a lit spot (2) off after 12 s, an armed one (1) off after 4 s with no fingerprint overlay up\" > \$F
    BL=\"\"
    for b in /sys/class/backlight/panel0-backlight/brightness /sys/class/backlight/panel/brightness /sys/class/backlight/panel0/brightness; do
        [ -r \"\$b\" ] && { BL=\"\$b\"; break; }
    done
    n=0; a=0; offs=0; was_dark=0
    while true; do
        if [ -f $STAGE/data/oneos_rec_stop ] || [ ! -s $STAGE/guest_mntns ]; then
            echo \"# \$(date +%T) stopped after \$offs resets\" >> \$F
            exit 0
        fi
        bl=1
        [ -n \"\$BL\" ] && read -r bl < \"\$BL\" 2>/dev/null
        if [ -n \"\$BL\" ] && [ \"\${bl:-1}\" = 0 ] && [ \$n = 0 ] && [ \$a = 0 ] && [ \$was_dark = 1 ]; then
            sleep 15
            continue
        fi
        v=\"\"
        read -r v < \$H 2>/dev/null || v=\$(cat \$H 2>/dev/null)
        # 0.5.56: 1 is the armed state (OneOSSehTouch.arm, as One UI while its fingerprint icon is up), no glow;
        # only a lit spot (2) left on is reset.
        case \"\$v\" in 2) n=\$((n + 1)) ;; *) n=0 ;; esac
        if [ \$n -ge 6 ]; then
            echo 0 > \$H 2>/dev/null; offs=\$((offs + 1)); n=0
            echo \"\$(date +%T) local HBM \$v for 10+ s: off (now \$(cat \$H 2>/dev/null))\" >> \$F
        fi
        # 0.5.57: armed (1) with no fingerprint overlay up. Samsung's panel driver refuses writes while the panel is
        # off or powering on and puts its last accepted value back at power-on, so the guest's off at a wake from
        # doze was lost, and after a guest restart the old 1 stayed with nothing to clear it: a lit spot over the
        # lock screen's pattern pad and over apps (owner, A36 LineageOS). Armed counts only while the guest's
        # OneOSSehTouch says so (data/system/oneos_lhbm_state: 1 and this system_server's pid); else, two readings
        # in a row: off (a refused write is tried again at the next pass).
        case \"\$v\" in
            0|2) a=0 ;;
            *)
                st=\"\"
                read -r st < $STAGE/data/system/oneos_lhbm_state 2>/dev/null || true
                sp=\$(pidof system_server | awk '{print \$1}')
                case \"\$st\" in
                    \"1 \$sp\") a=0 ;;
                    *) a=\$((a + 1)) ;;
                esac
                ;;
        esac
        if [ \${a:-0} -ge 2 ]; then
            echo 0 > \$H 2>/dev/null; a=0
            nv=\"\"
            read -r nv < \$H 2>/dev/null || nv=\$(cat \$H 2>/dev/null)
            [ \"\$nv\" = 0 ] && { offs=\$((offs + 1)); echo \"\$(date +%T) local HBM \$v with no fingerprint overlay up (state '\$st'): off\" >> \$F; }
        fi
        if [ \"\${v:-0}\" != 0 ] || [ \$n -gt 0 ] || [ \$a -gt 0 ]; then
            was_dark=0
            sleep 2
        elif [ -n \"\$BL\" ] && [ \"\${bl:-1}\" = 0 ]; then
            was_dark=1
            sleep 15
        else
            was_dark=0
            sleep 6
        fi
    done
    " </dev/null >/dev/null 2>&1 &
    echo "Local HBM keeper started (fingerprint spot off when left on)"
fi
rm -f "$STAGE/panel_keeper.log"
if [ "$GUEST_OPLUS" != 1 ] && [ "${ONEOS_GUEST_SF_PIN:-1}" != 0 ] && [ -r /sys/class/lcd/panel/vrr ]; then
    $BB sh -c "
    : oneos_panel_keeper
    echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
    F=$STAGE/panel_keeper.log
    echo \"# \$(date) OneOS panel keeper: every 15 s; under 48 Hz, or 20+ Hz under the guest's active mode, twice with the screen on: oneos_sf_kick.sh\" > \$F
    low=0; mis=0; kicks=0
    while true; do
        if [ -f $STAGE/data/oneos_rec_stop ] || [ ! -s $STAGE/guest_mntns ]; then
            echo \"# \$(date +%T) stopped (the return started, or no guest namespace record) after \$kicks kicks\" >> \$F
            exit 0
        fi
        # 0.5.51 (Z Fold7 HyperOS 23d6ebee: laggy folded, fine open): the panel that is lit is the one watched.
        # The cover's panel1 sat at 24 Hz the whole folded session while the inner panel (read before) said 120.
        # panel goes with panel0-backlight, panel1 with panel1-backlight; without those, the old reading.
        hz=0; on=0; vp=panel
        for p in panel panel1; do
            [ -r /sys/class/lcd/\$p/vrr ] || continue
            bl=/sys/class/backlight/\${p}-backlight; [ \$p = panel ] && bl=/sys/class/backlight/panel0-backlight
            v=\$(cat \$bl/brightness 2>/dev/null); case \"\$v\" in ''|*[!0-9]*|0) continue ;; esac
            on=1; vp=\$p; hz=\$(cut -d' ' -f1 /sys/class/lcd/\$p/vrr 2>/dev/null); break
        done
        if [ \$on = 0 ]; then
            hz=\$(cut -d' ' -f1 /sys/class/lcd/panel/vrr 2>/dev/null)
            for b in /sys/class/backlight/*/brightness; do
                v=\$(cat \$b 2>/dev/null); case \"\$v\" in ''|*[!0-9]*) ;; 0) ;; *) on=1 ;; esac
            done
        fi
        case \"\$hz\" in ''|*[!0-9]*) hz=0 ;; esac
        # 0.5.15: also a panel left at 60 Hz under a guest whose active mode is 120 (A36 Nothing OS: the guest
        # started at its 120 Hz mode, so it never asked for a change, and the panel stayed in One UI's idle 60;
        # 45670 missed frames, every second one, owner: \"sluggish as hell\", \"running at 60hz\"). Only when the
        # guest's own active mode is at least 20 Hz above the panel: a user's 60 Hz setting makes it 60.
        sf=0
        if [ \$on = 1 ] && [ \$hz -gt 0 ] && [ \$hz -lt 110 ]; then
            P=\$(pidof system_server | awk '{print \$1}')
            [ -n \"\$P\" ] && sf=\$(timeout 10 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys SurfaceFlinger 2>/dev/null | sed -n 's/.*activeMode={id=[0-9]*,.*vsyncRate=\\([0-9]*\\).*/\\1/p' | head -n 1)
            case \"\$sf\" in ''|*[!0-9]*) sf=0 ;; esac
        fi
        # 0.5.57: a panel under 48 Hz is the stall only when the guest's SurfaceFlinger asked for 20+ Hz more (or
        # could not be read). PixelOS on the S24 Ultra (fad048dc) idles in its own real 10 Hz mode on a still
        # screen and comes back on touch; the keeper took that for the stall, pinned 120 Hz, and the pin stayed
        # for the rest of the session (tester: adaptive 60 Hz, then locked at 120 Hz after a few minutes).
        if [ \$on = 1 ] && [ \$hz -gt 0 ] && [ \$hz -lt 48 ] && { [ \$sf = 0 ] || [ \$sf -ge \$((hz + 20)) ]; }; then low=\$((low + 1)); else low=0; fi
        if [ \$hz -ge 48 ] && [ \$sf -ge \$((hz + 20)) ]; then mis=\$((mis + 1)); else mis=0; fi
        if { [ \$low -ge 2 ] || [ \$mis -ge 2 ]; } && [ \$kicks -lt 40 ] && [ -f $STAGE/data/oneos_sf_kick.sh ]; then
            P=\$(pidof system_server | awk '{print \$1}')
            out=''
            [ -n \"\$P\" ] && out=\$(timeout 30 $BB nsenter -t \$P -m /system/bin/sh /data/oneos_genv.sh /system/bin/sh /data/oneos_sf_kick.sh 2>&1 | tr '\\n' ';' | cut -c1-400)
            kicks=\$((kicks + 1)); low=0; mis=0
            sleep 1
            echo \"\$(date +%T) \$vp at \$hz Hz (guest mode \$sf Hz) with the screen on: \${out:-no guest system_server}; now \$(cut -d' ' -f1 /sys/class/lcd/\$vp/vrr 2>/dev/null) Hz\" >> \$F
        fi
        sleep 15
    done
" </dev/null >/dev/null 2>&1 &
    echo "Panel keeper: on (every 15 s to $STAGE/panel_keeper.log)"
else
    echo "Panel keeper: off ($([ "$GUEST_OPLUS" = 1 ] && echo "this system sets its own refresh rate" || echo "no /sys/class/lcd/panel/vrr, or ONEOS_GUEST_SF_PIN=0"))"
fi

# OneOS dead-man switch. If the guest is not booting, put One UI back by itself:
# a stuck guest otherwise leaves a black screen and no network (so no remote
# adb either) until a forced reboot, which also drops temp root.
#   - black screen (guest surfaceflinger or bootanimation gone): after
#     ONEOS_RETURN_BLACK seconds (150)
#   - boot animation still running: it is loading, wait up to
#     ONEOS_RETURN_MAX seconds (600)
#   - guest home screen reached (UI activator): never
# The host's surfaceflinger/bootanimation were killed above, so these names
# are the guest's. Props are shared with the host, whose sys.boot_completed is
# already 1, which is why the UI activator is the boot signal.
# ONEOS_RETURN_MAX=0 disables it.
RETURN_BLACK="${ONEOS_RETURN_BLACK:-150}"
RETURN_MAX="${ONEOS_RETURN_MAX:-600}"
# ONEOS_SESSION_MAX (seconds, multiple of 10): end every session after this
# long, even one that reached the home screen, after a last round of
# diagnostics (diag_final). For unattended test runs: the guest has no
# network of its own yet, so the remote side cannot see a running session.
SESSION_MAX="${ONEOS_SESSION_MAX:-0}"
if [ "$RETURN_MAX" -gt 0 ]; then
    # OneOS: the watcher is the way back to One UI, so it must outlive the
    # app that started the switch: out of the app cgroup (killed with the
    # app) and never chosen by the OOM killer. Inherited by return_to_oneui.sh.
    $BB sh -c "
        echo \$\$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
        echo -1000 > /proc/\$\$/oom_score_adj 2>/dev/null
        t=0; total=0; dead=0; sfgone=0; prev_failed=0; sf_since=\$(date +%s); homebase=0; wmbase=0; wmseen=0; sui=0
        while [ \$t -lt $RETURN_MAX ]; do
            # 0.5.28: an app's kernel tool (libtimer.so, see the preflight) started during the session is
            # stopped too (S24 Ultra e4e21a83: the kernel panicked in such a thread 8 minutes in).
            if [ \$((total % 60)) -eq 0 ]; then
                for tp in \$($BB ls -ln /proc/[0-9]*/exe 2>/dev/null | $BB awk '/ -> .*\/libtimer[.]so( \(deleted\))?$/ { p = \$0; sub(/^.*\/proc\//, \"\", p); sub(/\/exe -> .*/, \"\", p); if (p ~ /^[0-9]+\$/) print p }'); do
                    tt=\$(readlink /proc/\$tp/exe 2>/dev/null)
                    kill -s KILL \$tp 2>/dev/null
                    echo \"\$(date) stopped an app's kernel tool started during the session: pid \$tp (\$tt)\"
                done
            fi
            # The 10 s wait ends early on a request. Run 34: Volume Up + Volume
            # Down were held 3 s from 16:43:56, but the request was handled only
            # at 16:44:06 (the rest of this wait, then the diagnostics and the
            # logcat count below). Seeing nothing happen, the user held the
            # keys again, and that second hold turned TalkBack on in ColorOS.
            # Back to One UI in the guest's OneOS app (its screen or its Quick
            # Settings tile) is the request file in that app's data folder,
            # checked every second here: taken once (deleted) and turned into
            # the same request as the keys, app:app or app:tile. Only a plain
            # file is read, 16 bytes at most; nothing in it but the reason is used.
            i=0
            while [ \$i -lt 10 ] && [ -z \"\$(getprop oneos.guest.powerctl)\" ]; do
                if [ -f $GUEST_RETURN_REQ ] && [ ! -L $GUEST_RETURN_REQ ]; then
                    case \"\$(timeout 2 head -c 16 $GUEST_RETURN_REQ 2>/dev/null)\" in tile*) r=tile ;; *) r=app ;; esac
                    rm -f $GUEST_RETURN_REQ
                    echo \"\$(date) Back to One UI asked in the guest's OneOS app (\$r)\"
                    setprop oneos.guest.powerctl \"app:\$r\"
                    continue
                fi
                # Record full logs from now (0.5.17): the same capture a session with Full
                # session logs on starts, from this moment (no head/: the boot is gone from
                # the buffers by now); full_logs_mid.log in the stage says when, for the report.
                # Only with ONEOS_LOGCAT=1, and only once: a capture that runs is left alone.
                if [ -f $GUEST_FULLLOGS_REQ ] && [ ! -L $GUEST_FULLLOGS_REQ ]; then
                    rm -f $GUEST_FULLLOGS_REQ
                    # 0.5.51: asked in the guest's app, the capture runs to the end (no 10-minute stop below).
                    : > $STAGE/full_logs_keep
                    if [ \"${ONEOS_LOGCAT:-1}\" = 1 ] && ! pgrep -f '^logcat .*$LOGS/boot.log' >/dev/null 2>&1; then
                        mkdir -p $LOGS
                        if [ -f $STAGE/logcat_capture.sh ]; then
                            $BB setsid sh $STAGE/logcat_capture.sh </dev/null >/dev/null 2>&1 &
                        else
                            $BB setsid logcat -b all -v threadtime -f $LOGS/boot.log -r 32768 -n 24 </dev/null >/dev/null 2>&1 &
                        fi
                        echo \"\$(date) Full session logs turned on in the guest's OneOS app\" >> $STAGE/full_logs_mid.log
                        echo \"\$(date) Full session logs turned on in the guest's OneOS app\"
                    fi
                    if [ \"${ONEOS_LOGCAT:-1}\" = 1 ] && [ -d $STAGE/data/oneos_bootui ]; then echo 1 > $FULLLOGS_STATE && chmod 644 $FULLLOGS_STATE; fi
                fi
                if [ -f $GUEST_ANIM_REQ ] && [ ! -L $GUEST_ANIM_REQ ]; then
                    al=\$(timeout 2 head -c 4 $GUEST_ANIM_REQ 2>/dev/null | tr -dc 0-9)
                    rm -f $GUEST_ANIM_REQ
                    case \"\$al\" in
                        1|3)
                            if [ -f $ANIM_STATE ] && [ ! -L $ANIM_STATE ] && [ ! -L $STAGE/data/oneos_anim_level ]; then
                                echo \"\$al\" > $STAGE/data/oneos_anim_level
                                setprop persist.sys.oplus.anim_level \"\$al\"
                                echo \"\$al\" > $ANIM_STATE && chmod 644 $ANIM_STATE
                                # 0.5.37 (owner, A36: \"zero way to revert\"): a launcher + SystemUI restart left
                                # the lighter app open/close animations in place after going back to level 1;
                                # ColorOS reads the level in more processes than those two. A soft restart of
                                # the guest (as Restart ColorOS in the app) applies it everywhere.
                                if [ -f $STAGE/tmp/guest_softreboot.sh ]; then
                                    echo \"\$(date) ColorOS animation level \$al from the guest's OneOS app (ColorOS soft restart)\"
                                    setprop oneos.guest.powerctl ksud:soft-reboot
                                    break
                                fi
                                kill \$(pidof com.android.launcher) \$(pidof com.android.systemui) 2>/dev/null
                                echo \"\$(date) ColorOS animation level \$al from the guest's OneOS app (launcher and SystemUI restarted)\"
                            fi ;;
                    esac
                fi
                if [ -f $GUEST_RESTART_REQ ] && [ ! -L $GUEST_RESTART_REQ ]; then
                    rm -f $GUEST_RESTART_REQ
                    setprop oneos.guest.powerctl ksud:soft-reboot
                    break
                fi
                sleep 1; i=\$((i + 1))
            done
            t=\$((t + 10)); total=\$((total + 10))
            # A guest reboot/shutdown request (recorded by the guarded ShutdownThread
            # / PowerManagerService), the return keys or the guest's OneOS app end
            # the session from the host side, before the slow checks below.
            req=\$(getprop oneos.guest.powerctl)
            # KernelSU's soft reboot inside the guest (its ksud wrapper, 0.4.39):
            # this system alone starts again (guest_softreboot.sh); the timers
            # start over, with grace for the new boot's zygote and surfaceflinger,
            # and the home screen counts once this boot's activator pass says so.
            if [ \"\$req\" = ksud:soft-reboot ] && [ -f $STAGE/tmp/guest_softreboot.sh ]; then
                setprop oneos.guest.powerctl ''
                echo \"\$(date) guest requested a soft reboot (\$req) after \${total}s\"
                if BB=$BB timeout 120 /system/bin/sh $STAGE/tmp/guest_softreboot.sh \"\$req\"; then
                    t=0; dead=-60; sfgone=-30; prev_failed=0; sf_since=\$(date +%s); wmseen=0; hwcarm=0; rm -f $STAGE/data/oneos_hwc_forced
                    homebase=\$(grep -c 'Home activated' /data/local/tmp/ui_activator.log 2>/dev/null)
                    wmbase=\$(grep -c 'Dismissing bootanim' /data/local/tmp/ui_activator.log 2>/dev/null)
                    continue
                fi
                echo \"\$(date) soft reboot failed, returning to One UI\"
                exec /system/bin/sh $STAGE/return_to_oneui.sh
            fi
            if [ -n \"\$req\" ]; then
                # 0.5.51 (owner, A36 Nothing OS: left on its setup screen, found powered off; 'shutdown' with the
                # screen off, no line from the guarded ShutdownThread): a guest shutdown while its screen is off is
                # nobody's Power off. It returns to One UI and the phone stays on ('asleep:shutdown' is not
                # shutdown* for return_to_oneui.sh). Off: no panel lit (drm dpms On, a backlight above 0), or the
                # guest asleep on its AOD (oneos_dt2w_aod = 1). The guest's logs from that moment are kept in
                # powerctl_request.log (the shutdown line was missing from the capture). ONEOS_GUEST_SHUTDOWN_ASLEEP=off
                # powers off as before.
                case \"\$req\" in
                    shutdown*)
                        lit=0
                        for d in /sys/class/drm/card0-*/dpms; do [ \"\$(cat \$d 2>/dev/null)\" = On ] && lit=1; done
                        for b in /sys/class/backlight/*/brightness; do v=\$(cat \$b 2>/dev/null); case \"\$v\" in ''|*[!0-9]*|0) ;; *) lit=1 ;; esac; done
                        case \"\$(cat $STAGE/data/oneos_dt2w_aod 2>/dev/null)\" in 1|2) lit=0 ;; esac
                        SFP=\$(pidof surfaceflinger | awk '{print \$1}')
                        { echo \"\$(date) guest request '\$req', screen lit=\$lit\"
                          [ -n \"\$SFP\" ] && timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/logcat -d -b all -t 3000 2>/dev/null
                        } > $STAGE/powerctl_request.log 2>&1
                        if [ \$lit = 0 ] && [ \"\${ONEOS_GUEST_SHUTDOWN_ASLEEP:-stay}\" != off ]; then
                            req=\"asleep:\$req\"; setprop oneos.guest.powerctl \"\$req\"
                            echo \"\$(date) the guest asked to shut down with its screen off: returning to One UI, the phone stays on\"
                        fi ;;
                esac
                echo \"\$(date) guest requested '\$req' after \${total}s, returning to One UI\"
                # Who asked: the guarded ShutdownThread logs under the tag OneOS (run
                # 31 was Restart in ColorOS's power menu, seen only in the recording).
                # 0.4.87: the system buffer on its own. Read together with main, a busy
                # camera filled the 4000 lines within the second and nothing was printed
                # (S24 Ultra e99b8eae: 'shutdown' with the camera at full zoom, asker unknown).
                # 0.5.45: printed nothing on the Tab S9 FE+ (0dbe56e0, ColorOS 'shutdown' 30 min in, twice): the
                # guest's own logcat (its logd, in its mount namespace) first, the system and main buffers.
                WHO='ShutdownThread|ShutdownActivity|GlobalActions|RescueParty|PowerManagerService.*([Rr]eboot|[Ss]hutdown|goToSleep)|[Ss]hut ?down|[Pp]ower ?[Oo]ff|[Oo]verheat|[Hh]igh ?[Tt]emp|[Ll]ow ?[Bb]att'
                SFP=\$(pidof surfaceflinger | awk '{print \$1}')
                a=''
                [ -n \"\$SFP\" ] && a=\$(timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/logcat -d -b system,main -t 6000 2>/dev/null | grep -E \" OneOS|\$WHO\" | tail -n 20)
                [ -n \"\$a\" ] || a=\$(timeout 5 logcat -d -b system -t 3000 2>/dev/null | grep -E \" OneOS|\$WHO\" | tail -n 15)
                echo \"\${a:-who asked: no line in the guest's or One UI's log}\"
                # The guest's thermal and battery services can ask for a shutdown
                # without a line in the log: what they hold now, 5 s each at most.
                # Not after the user's own return (app, keys) or a soft reboot.
                case \"\$req\" in
                    app:*|keys:*|ksud:*) ;;
                    *)
                        if [ -n \"\$SFP\" ]; then
                            a=\$(timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys thermalservice 2>/dev/null | grep -o -E 'Thermal Status: [0-9]+|Temperature[{][^}]*mStatus=[1-6][}]' | head -n 12 | tr '\n' ' ')
                            echo \"guest thermal service: \${a:-no answer}\"
                            a=\$(timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys battery 2>/dev/null | sed -n -E 's/^ *([A-Za-z]+ powered: true|(status|health|level|voltage|temperature): [-0-9]+)\$/\1/p' | head -n 12 | tr '\n' ' ')
                            echo \"guest battery service: \${a:-no answer}\"
                        fi ;;
                esac
                exec /system/bin/sh $STAGE/return_to_oneui.sh
            fi
            # Reaching the home screen only lifts the black-screen and time
            # limits; a dead guest still has to come back to One UI (the watcher
            # used to exit here and nothing returned after a later crash).
            home=0; [ \"\$(grep -c 'Home activated' /data/local/tmp/ui_activator.log 2>/dev/null)\" -gt \"\${homebase:-0}\" ] && home=1
            # 0.4.60: the activator removes the boot animation itself once
            # WindowManager is up, and says Home activated only after its slow
            # steps (on MediaTek A phones 30 s and more on a first boot: A07
            # 7262fad2 and A17 fb723e47 were sent back with their keyguard and
            # setup wizard on screen). From its dismissal, 120 s for the home.
            wm=0; [ \"\$(grep -c 'Dismissing bootanim' /data/local/tmp/ui_activator.log 2>/dev/null)\" -gt \"\${wmbase:-0}\" ] && wm=1
            [ \$wm = 1 ] && [ \$home = 0 ] && wmseen=\$((wmseen + 10))
            # Display diagnostics from inside the guest (its own screencap and
            # dumpsys talk to its own surfaceflinger), kept in the stage dir.
            dname=''
            case \$total in 20|40|90) dname=\$total ;; esac
            [ $SESSION_MAX -gt 0 ] && [ \$total -eq $((SESSION_MAX - 20)) ] && dname=final
            # Keep the boot (run 44): once the capture is full its rotation
            # drops the oldest files first, One UI's history, the switch and the
            # guest's boot. In the 90 s round the newest six files (all of the
            # boot at run 44's rates, 192 MiB at most) get a second name in
            # $LOGS/head: hard links, no copy, and no space used until the
            # rotation deletes their first name. This session's capture only.
            # 0.5.51 (owner: people complain about heat and lag): the full capture keeps the session's first 10
            # minutes (boot and most crashes) and then stops; logd and logcat drew about a fifth of a core all
            # session (A36 Nothing OS: smoother at once without it). Full session logs in the guest's OneOS app
            # (shown off again from here) records again until the end. ONEOS_FULL_LOGS_SECONDS (0: no stop).
            if [ $LOGCAT_HEAD = 1 ] && [ ${ONEOS_FULL_LOGS_SECONDS:-600} -gt 0 ] && [ \$total -ge ${ONEOS_FULL_LOGS_SECONDS:-600} ] &&
               [ ! -f $STAGE/full_logs_keep ] && [ ! -f $STAGE/logcat_cut ]; then
                : > $STAGE/logcat_cut
                for lp in \$(pgrep -f \"^logcat .*$LOGS/boot.log\" 2>/dev/null); do kill \$lp 2>/dev/null; done
                [ -d $STAGE/data/oneos_bootui ] && echo 0 > $FULLLOGS_STATE && chmod 644 $FULLLOGS_STATE
                echo \"\$(date) logcat capture stopped after \${total}s: the first ${ONEOS_FULL_LOGS_SECONDS:-600} s are kept (Full session logs in the guest's OneOS app records again)\"
            fi
            # The capture ended early (0.5.20, see where it starts): started again, appending to its file.
            if [ $LOGCAT_HEAD = 1 ] && [ -n \"\$dname\" ] && [ -f $STAGE/logcat_capture.sh ] && ! pgrep -f \"^logcat .*$LOGS/boot.log\" >/dev/null 2>&1 &&
               { [ ! -f $STAGE/logcat_cut ] || [ -f $STAGE/full_logs_keep ]; }; then
                mkdir -p $LOGS
                $BB setsid sh $STAGE/logcat_capture.sh </dev/null >/dev/null 2>&1 &
                echo \"\$(date) logcat capture had ended: started again\"
            fi
            if [ \"\$dname\" = 90 ] && [ $LOGCAT_HEAD = 1 ]; then
                rm -rf $LOGS/head && mkdir -p $LOGS/head
                for f in $LOGS/boot.log $LOGS/boot.log.0[1-5]; do
                    [ -f \$f ] && $BB ln -f \$f $LOGS/head/ 2>/dev/null
                done
                echo \"\$(date) logcat capture: \$(ls $LOGS/head 2>/dev/null | wc -l) files of the boot kept in $LOGS/head (hard links)\"
            fi
            # 0.5.18: the snapshot runs beside the watcher, not in its way (A36 fresh Nothing OS: Volume Up +
            # Volume Down held at 17:19:34, the 90 s snapshot's stack dumps took the watcher until 17:20:12 and
            # the owner, seeing nothing happen, held them again). A request is then taken within a second.
            if [ -n \"\$dname\" ]; then (
                SFP=\$(pidof surfaceflinger | awk '{print \$1}')
                if [ -n \"\$SFP\" ]; then
                    D=$STAGE/diag_\$dname; mkdir -p \$D
                    # Who has the vold names now: One UI's vold keeps vold and
                    # android.system.vold.IVold/default, the guest's is gvld (run 44).
                    { for n in vold android.system.vold.IVold/default gvld; do echo \"\$n: \$(timeout 5 dumpsys --pid \$n 2>&1 | head -n 1)\"; done
                      echo \"init.svc_debug_pid.vold: \$(getprop init.svc_debug_pid.vold)\"; } > \$D/vold_names.txt
                    # 0.5.52: where the space goes (A35 Moumin367: ~3 GB per switch, ~25 GB gone, Free up space showed
                    # no old copies): /data's use and the largest OneOS folders, once a session, on /data only (-x:
                    # the image mounts are not counted), at low priority.
                    if [ \"\$dname\" = 90 ]; then
                        { $BB df -k /data; nice -n 19 timeout 120 $BB du -xk -d 2 /data/local/tmp 2>/dev/null | sort -rn | head -n 40; } > \$D/storage.txt 2>&1
                    fi
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys SurfaceFlinger > \$D/surfaceflinger.txt 2>&1
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys display > \$D/display.txt 2>&1
                    for id in \$(grep -o 'Display [0-9]\\{6,\\}' \$D/surfaceflinger.txt | awk '{print \$2}' | sort -u); do
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/screencap -d \$id -p /data/local/tmp/shot_\$id.png 2>>\$D/screencap.err
                        cp $STAGE/data/local/tmp/shot_\$id.png \$D/ 2>/dev/null
                    done
                    for b in /sys/class/backlight/panel0-backlight /sys/class/backlight/panel1-backlight /sys/class/backlight/panel /sys/class/backlight/panel1; do [ -d \$b ] || continue; echo \"\$b: \$(cat \$b/brightness) actual=\$(cat \$b/actual_brightness) max=\$(cat \$b/max_brightness)\"; done > \$D/backlight.txt 2>&1
                    tail -5 $STAGE/data/backlight.log >> \$D/backlight.txt 2>/dev/null
                    # Samsung's panel refresh (S23 Pixel session f848ebc6: 30 fps
                    # while the guest ran 120 Hz, every frame late at the composer):
                    # the rate the panel runs and who holds a low-frequency floor.
                    for p in /sys/class/lcd/panel /sys/class/lcd/panel1; do [ -d \$p ] || continue; for n in vrr vrr_lfd; do echo \"\$p/\$n: \$(cat \$p/\$n 2>&1 | tr '\n' ' ' | cut -c1-600)\"; done; done > \$D/panel_refresh.txt 2>&1
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys power > \$D/power.txt 2>&1
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys device_state > \$D/device_state.txt 2>&1
                    # Which of our /oem overlays the guest actually enabled, and
                    # for which target. Run 9 staged two of them: the framework
                    # one visibly worked and the SystemUI one changed nothing,
                    # and nothing in the session told us whether it was enabled
                    # at all -- the only record is here. Also the window state,
                    # which carries each panel's DisplayCutout and the status
                    # bar inset (dumpsys display does not).
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys overlay > \$D/overlay.txt 2>&1
                    timeout 20 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window displays > \$D/window_displays.txt 2>&1
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys oplus_vrr_service > \$D/vrr.txt 2>&1
                    for s in media.audio_flinger media.audio_policy; do timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys \$s > \$D/dumpsys_\$s.txt 2>&1; done
                    # Bluetooth (run 43: A2DP and HFP went to a made-up identity
                    # address): active devices, bond states and identity addresses.
                    timeout 20 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys bluetooth_manager > \$D/bluetooth_manager.txt 2>&1
                    cp $STAGE/data/audio_keeper.log $STAGE/data/call_audio.log $STAGE/data/oneos_a2dp.log $STAGE/data/hyos_spawner.log \$D/ 2>/dev/null
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys SurfaceFlinger --list > \$D/layers.txt 2>&1
                    # Does each SurfaceFlinger -> composer transaction arrive at all?
                    for f in failed_transaction_log transaction_log stats; do timeout 5 cat /dev/binderfs/binder_logs/\$f > \$D/binder_\$f.txt 2>&1; done
                    # Heat (run 43: thermal status CRITICAL with 46-51 C skin during
                    # the first boot's dexopt): the guest's thermal service on the
                    # shared HAL, and the clocks the host kernel allows, read only.
                    timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys thermalservice > \$D/thermal.txt 2>&1
                    # AOD and the double tap (Pixel on the Z Fold8 Ultra, 0.4.59: the dream
                    # manager tried to doze at every power key and the group slept 0.5 s
                    # later, no doze dream ever ran): the guest's dream manager, its doze
                    # and gesture settings, and the sensors SystemUI's doze can find.
                    { timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys dreams
                      for k in doze_enabled doze_always_on doze_pulse_on_pick_up doze_tap_gesture doze_double_tap_gesture doze_wake_screen_gesture doze_wake_display_gesture screensaver_enabled screensaver_activate_on_sleep; do
                          echo \"secure \$k=\$(timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure \$k 2>/dev/null)\"
                      done
                      timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys sensorservice 2>/dev/null | grep -iE 'tap|doze|pickup|pick_up|wake|gesture|hinge|lid|hall' | head -60
                    } > \$D/doze.txt 2>&1
                    { for p in /sys/devices/system/cpu/cpufreq/policy*; do echo \"\$p cur/max/hw \$(cat \$p/scaling_cur_freq \$p/scaling_max_freq \$p/cpuinfo_max_freq 2>/dev/null | tr '\n' ' ')\"; done
                      echo \"gpu cur \$(cat /sys/class/kgsl/kgsl-3d0/devfreq/cur_freq 2>&1) max \$(cat /sys/class/kgsl/kgsl-3d0/max_gpuclk 2>&1); ged_cur \$(cat /sys/kernel/ged/hal/current_freqency 2>/dev/null) ged_boost \$(cat /sys/kernel/ged/hal/custom_boost_gpu_freq 2>/dev/null)\"
                      timeout 10 logcat -d -s thermal_core 2>/dev/null | tail -n 3; } > \$D/throttle.txt 2>&1
                    # Galaxy S24 family kernel panics in free_pipe_info (10 reports, 0.4.84-0.5.01, ColorOS IN,
                    # OriginOS and Pixel 9 Pro XL): the exiting thread is almost always named libtimer.so (else
                    # \"POSIX timer N\"), and no log tells whose it is. Record each such thread's process.
                    for tk in /proc/[0-9]*/task/[0-9]*; do
                        c=\$(cat \$tk/comm 2>/dev/null)
                        case \"\$c\" in
                            libtimer*|'POSIX timer'*)
                                p=\${tk#/proc/}; p=\${p%%/*}
                                echo \"\$c tid=\${tk##*/} pid=\$p uid=\$(stat -c %u /proc/\$p 2>/dev/null) cmd=\$(tr '\0' ' ' < /proc/\$p/cmdline 2>/dev/null | cut -c1-200) exe=\$(readlink /proc/\$p/exe 2>/dev/null)\" ;;
                        esac
                    done > \$D/timer_threads.txt 2>&1
                    # Did user 0 unlock, did the launcher get a window, and if not,
                    # where are the launcher and SystemUI main threads stuck?
                    if [ \$dname != 20 ]; then
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/am get-started-user-state 0 > \$D/user0.txt 2>&1
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window windows > \$D/windows.txt 2>&1
                        # 0.5.33: the stacks only when user 0 is not unlocked (the stuck boot they are for), or with
                        # ONEOS_DIAG_STACKS=1. In every session they froze Snapdragon 8 Elite / 8 Gen 3 Galaxy phones on
                        # One UI 9.5 (S25 Ultra 64cf2555: whole phone stopped during diag_90's native debuggerd of
                        # SystemUI, its file 0 bytes; S25 27022cd2, S24 Ultra 176dcdab, c156bfae the same block; the
                        # users held the keys and got the upload-mode screen). ANR traces are still copied below.
                        DSTACKS=0
                        grep -q RUNNING_UNLOCKED \$D/user0.txt 2>/dev/null || DSTACKS=1
                        [ \"${ONEOS_DIAG_STACKS:-0}\" = 1 ] && DSTACKS=1
                        [ \$DSTACKS = 1 ] || echo \"user 0 unlocked: launcher and SystemUI stacks not taken (ONEOS_DIAG_STACKS=1 takes them)\" > \$D/stacks_skipped.txt
                        for app in com.android.launcher com.android.systemui; do
                            [ \$DSTACKS = 1 ] || break
                            ap=\$(pidof \$app | awk '{print \$1}')
                            [ -n \"\$ap\" ] || continue
                            timeout 20 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/debuggerd -j \$ap > \$D/stack_\$app.txt 2>&1
                            timeout 5 cat /dev/binderfs/binder_logs/proc/\$ap > \$D/binder_\$app.txt 2>&1
                            # From the kernel, in case ART's stack dump hangs too:
                            # every thread's name, state and wait channel.
                            for tk in /proc/\$ap/task/*; do
                                echo \"\$(cat \$tk/comm) \$(sed 's/.*) //' \$tk/stat | cut -d' ' -f1) \$(cat \$tk/wchan)\"
                            done > \$D/threads_\$app.txt 2>&1
                            cat /proc/\$ap/task/\$ap/stack >> \$D/threads_\$app.txt 2>&1
                            timeout 20 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/debuggerd \$ap > \$D/native_\$app.txt 2>&1
                        done
                        cp -r $STAGE/data/anr \$D/anr 2>/dev/null
                        # A guest SurfaceFlinger that never registered (A34 OxygenOS 16, 0.4.67
                        # deb8690c: stuck once its RenderEngine started, the framework then waited in
                        # SurfaceSession until its watchdog): its threads and native stacks.
                        if grep -q 'find service: SurfaceFlinger' \$D/surfaceflinger.txt 2>/dev/null; then
                            for tk in /proc/\$SFP/task/*; do
                                echo \"\$(cat \$tk/comm) \$(sed 's/.*) //' \$tk/stat | cut -d' ' -f1) \$(cat \$tk/wchan)\"
                            done > \$D/threads_surfaceflinger.txt 2>&1
                            timeout 20 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/debuggerd \$SFP > \$D/native_surfaceflinger.txt 2>&1
                        fi
                        # Touch: where events go (guest input dispatcher state, focus),
                        # who has the touchscreen open, and raw events for 15 s.
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys input > \$D/input.txt 2>&1
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys window > \$D/window_all.txt 2>&1
                        # Mobile network as the guest sees it (run 30: no 5G): per SIM the
                        # service state, physical channel configs (an NR SecondaryServing
                        # entry means EN-DC is up), display info and allowed network types.
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys telephony.registry > \$D/telephony_registry.txt 2>&1
                        # Signal poll in an AOSP guest (guest_prepare.sh, run 43: no bars): is
                        # OneOSPhoneInjection.apk enabled, is oneos-telephony.jar on a read-only
                        # system_ext, did TeleService load it, the polls so far (signal_polls.txt),
                        # and com.android.phone's pid (the same in diag_40 and diag_90: no crash
                        # loop). The host's RIL props too, without identifiers.
                        { timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list com.android.phone
                          timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh -c 'ls -lZ /system_ext/framework/oneos-telephony.jar; grep system_ext /proc/self/mounts'
                          echo \"com.android.phone pid: \$(pidof com.android.phone)\"
                          timeout 10 logcat -d -b main,radio -s TelephonyComponentFactory OneOSSignalPoll
                          timeout 10 logcat -d -b radio -s RILJ | grep -E '[<>] SIGNAL_STRENGTH' > \$D/signal_polls.txt
                          echo \"SIGNAL_STRENGTH requests in the radio log: \$(grep -c '> SIGNAL_STRENGTH' \$D/signal_polls.txt)\"
                        } > \$D/overlays_phone.txt 2>&1
                        getprop | grep -iE 'ril|radio' | grep -viE 'serial|imei|imsi|iccid|meid|msisdn|number' > \$D/host_ril_props.txt 2>&1

                        # Location as the guest sees it (run 34: Weather found none): providers
                        # and the package each is bound to, GNSS satellites, fixes and TTFF.
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys location > \$D/location.txt 2>&1
                        # Sensors and cameras as the guest sees them (Galaxy S25, X9U, session
                        # 55af6cc8: compass and camera did not work, and nothing in the logs told why).
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys sensorservice > \$D/sensors.txt 2>&1
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys media.camera > \$D/camera.txt 2>&1
                        # Video encoders as the guest sees them (11-20 report 193e52c2, A56 on Nothing OS: video
                        # recording still used the guest's software AVC encoder, which crashed, with the software
                        # ones ranked last; the phone's Codec2 store answered 'createComponent -- transaction failed').
                        { timeout 10 $BB nsenter -t \$SFP -m /system/bin/sh -c 'service list 2>&1 | grep -iE c2\|codec; ls -lZ /vendor/etc/media_codecs*.xml; grep -hoE name=.c2[.][a-z0-9_.]*encoder. /vendor/etc/media_codecs*.xml | sort -u; grep -h encoder /vendor/etc/media_codecs_performance.xml | head -n 30; grep media_codecs /proc/self/mountinfo; ls /dev | grep -iE ^video\|mfc\|mscl'
                          echo; ps -A -o PID,LABEL,NAME 2>/dev/null | grep -iE 'c2|codec|media'
                        } > \$D/codecs.txt 2>&1
                        # WebView and the zygote sockets (S24 Ultra, IN build, session 77e7789e: the
                        # WebView zygote start found no zygote socket file).
                        { timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/dumpsys webviewupdate
                          echo; ls -la /dev/socket 2>&1 | grep -i zygote
                          echo; $BB nsenter -t \$SFP -m ls -la /dev/socket 2>&1 | grep -i zygote
                          echo; grep ' /dev/socket/' /proc/1/mountinfo
                          echo; getprop | grep -E 'abilist|ro.zygote'
                          # 0.4.85: the fonts a WebView renderer finds (OxygenOS 16, S22 Ultra ab076b9a:
                          # no text in web pages; ColorOS's system font is a link into
                          # /data/format_unclear/font, a folder guest_prepare.sh now makes).
                          echo; echo 'fonts:'
                          timeout 5 $BB nsenter -t \$SFP -m /system/bin/sh -c 'ls -l /system/fonts 2>&1 | grep -F -e \"->\"; ls -ld /system/etc/fonts.xml /data/format_unclear /data/format_unclear/font 2>&1; ls -l /data/format_unclear/font 2>&1 | head -n 12'
                        } > \$D/webview.txt 2>&1
                        # Is the Wallpapers fold-grid overlay (guest_prepare.sh) enabled?
                        timeout 15 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh /system/bin/cmd overlay list com.oplus.wallpapers > \$D/overlays_wallpapers.txt 2>&1
                        for e in /sys/class/input/event*; do
                            [ \"\$(cat \$e/device/name 2>/dev/null)\" = sec_touchscreen ] || continue
                            dev=/dev/input/\${e##*/}
                            echo \"\$dev enabled=\$(cat \$e/device/enabled 2>/dev/null)\" > \$D/touch_holders.txt
                            # 0.5.33: only the processes that can hold it (the guest's input reader in system_server,
                            # OneOS's own keepers and getevent), not every open file of every process: that walk ran at
                            # 100 % CPU for a minute before the One UI 9.5 freezes above.
                            for hp in \$(pidof system_server getevent busybox sh 2>/dev/null); do
                                ls -l /proc/\$hp/fd 2>/dev/null | grep -q \" \$dev\$\" && echo \"\$hp \$(cat /proc/\$hp/comm 2>/dev/null)\"
                            done >> \$D/touch_holders.txt
                            timeout 15 getevent -lt \$dev > \$D/touch_events.txt 2>&1
                        done
                        # system_server's own black-screen backtraces (OplusWmBlackDetector).
                        cp -r $STAGE/data/debugging/wm/black \$D/wm_black 2>/dev/null
                        # Run 44, in the background so a slow dump does not hold up the
                        # return keys (each call has its own timeout). Read only:
                        # - largescreen.txt: the density and fold line the UI activator
                        #   set, device state, configuration, WM Extensions warnings;
                        # - composition.txt: device or GPU composition, missed frames,
                        #   composer rejections (HW overlays are on by default now);
                        # - dexopt.txt: run 43's first boot failed to compile all 232
                        #   packages (NullPointerException in IArtd.maybeCreateSdc);
                        # - frames.txt: launcher and Settings frame pacing;
                        # - comfort.txt: Comfort View settings, color matrix, bridge log;
                        # - signal_poll.txt, host_ril_props.txt (identifiers left out),
                        #   call_audio_route.txt: phone process, its overlays and
                        #   telephony jar, RIL props, the SCO / communication device
                        #   route. Bluetooth has its own capture (bluetooth_manager.txt).
                        ( gx() { timeout 20 $BB nsenter -t \$SFP -m /system/bin/sh /data/oneos_genv.sh \"\$@\"; }
                          { gx /system/bin/wm size -d 0; gx /system/bin/wm density -d 0
                            echo \"display_density_forced=\$(gx /system/bin/settings get secure display_density_forced 2>&1)\"
                            echo \"display_features=\$(gx /system/bin/settings get global display_features 2>&1)\"
                            echo \"device state \$(gx /system/bin/cmd device_state print-state 2>&1 | head -1)\"
                            gx /system/bin/dumpsys window displays | grep -m3 -E 'init=|mGlobalConfiguration'
                            timeout 10 logcat -d -s WindowLayoutComponentImpl 2>/dev/null | tail -n 3; } > \$D/largescreen.txt 2>&1
                          { grep -E 'missed frame count|usesDeviceComposition|composition=' \$D/surfaceflinger.txt | sed -e 's/^ *//' -e 's/layer=0x[0-9a-f]* //' | sort | uniq -c
                            echo \"composer rejections in the log: \$(timeout 10 logcat -d -b main -s SurfaceFlinger:E 2>/dev/null | grep -c -E 'executeCommands failed|presentOrValidate failed')\"
                            grep -h -E 'HW overlays|GPU composition' $STAGE/data/takeover.log 2>/dev/null; } > \$D/composition.txt 2>&1
                          { for p in com.android.systemui com.google.android.apps.nexuslauncher com.android.settings; do echo \"== pm art dump \$p\"; gx /system/bin/pm art dump \$p 2>&1 | head -n 30; done
                            echo '== ArtService'; timeout 10 logcat -d -s ArtService 2>/dev/null | grep -m2 -A4 'Unexpected package-level'; } > \$D/dexopt.txt 2>&1
                          for p in com.google.android.apps.nexuslauncher com.android.settings; do echo \"== \$p\"; gx /system/bin/dumpsys gfxinfo \$p 2>&1 | grep -E 'Total frames|Janky|percentile'; done > \$D/frames.txt 2>&1
                          { for k in cv_enabled cv_preferred_intensity cv_dynamic_enabled; do echo \"\$k=\$(gx /system/bin/settings get system \$k 2>&1)\"; done
                            grep -i -E -A6 'color ?matrix|colortransform' \$D/surfaceflinger.txt | head -n 40
                            timeout 10 logcat -d -s OneOSComfortView DisplayTransformManager 2>/dev/null | tail -n 10; } > \$D/comfort.txt 2>&1
                          { echo \"com.android.phone pid: \$(pidof com.android.phone)\"
                            gx /system/bin/cmd overlay list com.android.phone
                            gx /system/bin/ls -lZ /system_ext/framework/oneos-telephony.jar
                            gx /system/bin/grep ' /system_ext' /proc/self/mountinfo; } > \$D/signal_poll.txt 2>&1
                          getprop | grep -i -E 'ril|radio' | grep -v -i -E 'imei|imsi|iccid|msisdn|meid|esn|mdn|euimid|serial|number|subinfo' > \$D/host_ril_props.txt 2>&1
                          gx /system/bin/dumpsys audio 2>&1 | grep -i -E 'sco|communication device' | head -n 20 > \$D/call_audio_route.txt
                        ) </dev/null >/dev/null 2>&1 &
                    fi
                    echo \"\$(date) display diagnostics saved in \$D\"
                fi
            ) </dev/null & fi
            # A running surfaceflinger can still show nothing: when the composer
            # rejects its frames the panel keeps the last host frame.
            # The guest framework is gone for good once its zygote died: the
            # launcher exec'd app_process64, so nothing restarts it.
            # Before that the takeover process is still guest_start.sh (or
            # zygote_exec), in the guest's mount namespace: the guest is still
            # starting, not dead. Z Fold7 OriginOS 7 report de5f30bd (0.4.73):
            # guest_start.sh's odrefresh (the guest's boot image, vivo) began
            # 36 s after the takeover and compiled for 14 s; this check counted
            # 30 s without a zygote and returned at 09:24:50, four seconds
            # before odrefresh ended and the zygote would have started (the
            # next try, 32809875, compiled in 7 s and booted). A start that
            # hangs is still bounded by ONEOS_RETURN_MAX.
            if pidof system_server >/dev/null || pidof zygote64 >/dev/null; then
                dead=0
            elif [ -n \"\$(cat $STAGE/guest_mntns 2>/dev/null)\" ] &&
                 [ \"\$(readlink /proc/$TAKEOVER_PID/ns/mnt 2>/dev/null)\" = \"\$(cat $STAGE/guest_mntns 2>/dev/null)\" ] &&
                 case \"\$(readlink /proc/$TAKEOVER_PID/exe 2>/dev/null)\" in */app_process64|*/app_process32|'') false ;; *) true ;; esac; then
                dead=0
            else
                dead=\$((dead + 10))
                if [ \$dead -ge 30 ]; then
                    echo \"\$(date) guest zygote/system_server gone for \${dead}s after \${t}s, returning to One UI\"
                    # 0.5.59: the guest's last log lines for the report even with Full session logs off (S23 FE
                    # 1880ac66: the system died 110 s in and the report had nothing to show why).
                    timeout 15 logcat -b main,system,crash -d -t 6000 > $STAGE/guest_death_logcat.log 2>/dev/null
                    # 0.5.65 (S24 ColorOS R2507, \"SELinux denied for service\"): the kernel's servicemanager and SELinux
                    # lines at the death; the return's copy came minutes later and no longer named the service.
                    { echo '== kernel at the death (servicemanager, SELinux)'; dmesg 2>/dev/null | grep -i -E 'servicemanager|service_manager|selinux' | tail -n 80; } >> $STAGE/guest_death_logcat.log 2>/dev/null
                    exec /system/bin/sh $STAGE/return_to_oneui.sh
                fi
            fi
            # Nothing restarts the guest's surfaceflinger either: once
            # guest_start.sh has started it (its takeover.log line), 30 s
            # without one is a black screen for good, so it need not wait for
            # ONEOS_RETURN_BLACK. S23 Ultra session 99ef8224: it aborted 27 s
            # into the switch and the phone was force-restarted 47 s later
            # (temp root lost), long before the 150 s.
            if pidof surfaceflinger >/dev/null || ! grep -q 'SurfaceFlinger PID:' $STAGE/data/takeover.log 2>/dev/null; then
                sfgone=0
            else
                sfgone=\$((sfgone + 10))
                if [ \$sfgone -ge 30 ]; then
                    echo \"\$(date) black screen after \${t}s (the guest's surfaceflinger gone for \${sfgone}s, nothing restarts it), returning to One UI\"
                    exec /system/bin/sh $STAGE/return_to_oneui.sh
                fi
            fi
            # Filter at logd (-s SurfaceFlinger:E -T) and check once a minute after home is up:
            # an unfiltered logcat -d -b main every 10 s dumped the whole ring buffer over IPC,
            # pegging logd at 100% CPU on busy ColorOS sessions.
            if [ \$home = 0 ] || [ \$((total % 60)) -eq 0 ]; then
                sf_now=\$(date +%s)
                failed=\$(timeout 10 logcat -d -b main -s SurfaceFlinger:E -T \"\${sf_since}.000\" 2>/dev/null | grep -c 'presentOrValidate failed\|executeCommands failed')
                sf_since=\$sf_now
                new_failed=\${failed:-0}; prev_failed=0
            else
                new_failed=0
            fi
            # HW overlays are on for every guest since 0.4.76 (guest_prepare.sh).
            # guest_start.sh forces GPU composition when the composer rejects
            # frames in the first 30 s; the same here for the rest of the session
            # (the other panel of a Fold, a layer the composer first meets
            # later), once, before the black-screen return below gets to count
            # those frames: the session goes on as it ran up to 0.4.75.
            # Not on the first count (the log can still hold an earlier session's).
            if [ \"\${hwcarm:-0}\" = 1 ] && [ \$new_failed -gt 30 ] && [ -f $STAGE/data/oneos_hwc ] && [ ! -e $STAGE/data/oneos_hwc_forced ]; then
                GP=\$(pidof system_server | awk '{print \$1}'); [ -n \"\$GP\" ] || GP=\$(pidof surfaceflinger | awk '{print \$1}')
                if [ -n \"\$GP\" ]; then
                    : > $STAGE/data/oneos_hwc_forced
                    echo \"\$(date) composer rejected \$new_failed frames with HW overlays on: GPU composition forced: \$(timeout 10 $BB nsenter -t \$GP -m /system/bin/sh /data/oneos_genv.sh /system/bin/service call SurfaceFlinger 1008 i32 1 2>&1 | tr '\n' ' ')\"
                    new_failed=0
                fi
            fi
            hwcarm=1
            # OplusPlatformLevelUtils overwrites persist.sys.oplus.platformlevel to c:-1,g:-1
            # whenever any privileged guest app first initializes on a SoC it does not know (0.5.62: the
            # A36's SM6475 too, after every guest boot).
            if [ $GUEST_OPLUS = 1 ] && [ \"${ONEOS_GUEST_OPLUS_PERF_PROPS:-1}\" = 1 ] && [ \$((total % 60)) -eq 0 ] && [ -x \"$RP\" ]; then
                case \"\$(getprop persist.sys.oplus.platformlevel)\" in ''|*-1*)
                    \"$RP\" -n persist.sys.oplus.platformlevel c:3,g:3 2>/dev/null ;;
                esac
            fi
            # 0.4.63: the boot animation first, then the activator's log again. The
            # dismissal could land between the read of wm above and this check (the
            # failed-frames count takes up to 10 s): A17 4G ColorOS 95faf6cb was sent
            # back 1 s after its first boot's bootanim was dismissed, home on its way.
            # The activator logs the dismissal before it kills bootanim.
            ba=\$(pidof bootanimation)
            [ \$wm = 0 ] && [ \"\$(grep -c 'Dismissing bootanim' /data/local/tmp/ui_activator.log 2>/dev/null)\" -gt \"\${wmbase:-0}\" ] && wm=1
            # The guest's SystemUI up for under a minute: the first boot is drawing its first screens, not black
            # (11-19 report 24e2628b, A17 on One UI 9.5: returned at 150 s, 1 s after SystemUI and the setup
            # wizard started, the boot animation already gone and the activator's dismissal not yet logged).
            if pidof com.android.systemui >/dev/null; then sui=\$((sui + 10)); else sui=0; fi
            if [ \$t -ge $RETURN_BLACK ] && { ! pidof surfaceflinger >/dev/null || [ \$new_failed -gt 100 ] || { [ \$home = 0 ] && [ -z \"\$ba\" ] && { [ \$sui = 0 ] || [ \$sui -ge 60 ]; } && { [ \$wm = 0 ] || [ \$wmseen -ge 120 ]; }; }; }; then
                echo \"\$(date) black screen after \${t}s (surfaceflinger: \$(pidof surfaceflinger), bootanimation: \$(pidof bootanimation), new failed frames: \$new_failed), returning to One UI\"
                exec /system/bin/sh $STAGE/return_to_oneui.sh
            fi
            if [ $SESSION_MAX -gt 0 ] && [ \$total -ge $SESSION_MAX ]; then
                echo \"\$(date) session limit ${SESSION_MAX}s reached (home: \$home), returning to One UI\"
                exec /system/bin/sh $STAGE/return_to_oneui.sh
            fi
            [ \$home = 1 ] && [ \$t -ge $((RETURN_MAX - 10)) ] && t=$((RETURN_MAX - 20))
        done
        echo \"\$(date) guest still not booted after ${RETURN_MAX}s, returning to One UI\"
        exec /system/bin/sh $STAGE/return_to_oneui.sh
    " </dev/null >>"$STAGE/auto_return.log" 2>&1 &
    echo "Auto-return to One UI armed: ${RETURN_BLACK}s on a black screen, ${RETURN_MAX}s at most"
    echo "Back to One UI in the guest's OneOS app: watching $GUEST_RETURN_REQ"
    # A way back to One UI from the hardware keys (run 32: only Restart in
    # ColorOS's power menu ended a session): hold Volume Up and Volume Down
    # together for 3 s. Host side, so it works whatever ColorOS is doing; it
    # only sets the request the watcher above acts on (within a second).
    # Only the key devices are read (getevent never grabs them, ColorOS still
    # gets the keys), so touches cost nothing. ONEOS_RETURN_KEYS=0 turns it off.
    # ColorOS also takes this chord as its accessibility shortcut, aimed at
    # TalkBack, which it turned on in run 34; guest_prepare.sh empties the
    # shortcut in the staged settings (ONEOS_GUEST_A11Y_SHORTCUT=1 keeps it).
    if [ "${ONEOS_RETURN_KEYS:-1}" = 1 ]; then
        KS="$STAGE/return_keys"; rm -rf "$KS"; mkdir -p "$KS"
        KTOK="$$.$(date +%s)"; echo "$KTOK" > "$KS/session"
        # Stamp this boot: return_to_oneui.sh only kills a listed PID when the
        # boot matches (and the PID is still a oneos_switch.sh shell).
        cat /proc/sys/kernel/random/boot_id 2>/dev/null > "$KS/boot"
        KDEVS=$(getevent -pl 2>/dev/null | awk '/^add device/ { dev = $NF } /KEY_VOLUME(UP|DOWN)/ { print dev }' | sort -u)
        # 0.5.32 (owner, A36: a frozen ColorOS, black screen, no sign the chord was taken): one buzz when the 3 s
        # hold is recognized. Straight from the phone's vibrator HAL (IVibrator.on(ms, null callback), transaction
        # 3), which serves One UI and the guest alike and keeps running whatever either framework does; a
        # timed_output node where the kernel has one.
        KVIB=$(timeout 5 service list 2>/dev/null | sed -n 's/.*\(android\.hardware\.vibrator\.IVibrator\/[A-Za-z0-9_]*\).*/\1/p' | head -n 1)
        [ -n "$KVIB" ] || { [ -w /sys/class/timed_output/vibrator/enable ] && KVIB=timed_output; }
        echo "$KVIB" > "$KS/vibrator"
        for kd in $KDEVS; do
            # Like the watcher: not in the app cgroup, never OOM-killed (the
            # getevent and the loop below inherit it from this subshell; the
            # builtin echo writes as the subshell, and 0 means the writer).
            ( echo 0 > /sys/fs/cgroup/cgroup.procs 2>/dev/null
              echo -1000 > /proc/self/oom_score_adj 2>/dev/null
              # When the device goes away (a keyboard cover detached: Galaxy Tab
              # S10 Lite's Book Cover Keyboard lists KEY_VOLUMEUP/DOWN), Android's
              # getevent keeps its fd on the deleted node and spins on it at a
              # full core, forever: the loop below never gets a line, so the
              # session check never runs (two of them held two cores for 3 hours
              # across sessions and One UI). A sidecar ends getevent once its
              # node is gone or a later switch took over, every 5 s. It signals
              # the one getevent that holds this device and is its sibling, a
              # child of this subshell ($$ is the script's in a subshell: the
              # shell's own /proc/self/stat gives the PPID), never a walk by name
              # (see the comment above).
              ( sleep 1
                read -r st < /proc/self/stat; set -- $st; me=$4
                g=''
                for p in $(pidof getevent 2>/dev/null); do
                    read -r st < "/proc/$p/stat" 2>/dev/null || continue; set -- $st
                    [ "$4" = "$me" ] && [ "$(readlink "/proc/$p/fd/4" 2>/dev/null)" = "$kd" ] && { g=$p; break; }
                done
                [ -n "$g" ] || exit 0
                while kill -0 "$g" 2>/dev/null; do
                    sleep 5
                    [ "$(cat "$KS/session" 2>/dev/null)" = "$KTOK" ] && [ -c "$kd" ] &&
                        ! readlink "/proc/$g/fd/4" 2>/dev/null | grep -q ' (deleted)$' && continue
                    kill "$g" 2>/dev/null
                    exit 0
                done ) &
              getevent -lq "$kd" 2>/dev/null | while read -r typ code val rest; do
                # A later switch (or none: the stage's file gone) ends this
                # reader; getevent then ends on its next write.
                [ "$(cat "$KS/session" 2>/dev/null)" = "$KTOK" ] || exit 0
                case "$code" in KEY_VOLUMEUP) k=up ;; KEY_VOLUMEDOWN) k=down ;; *) continue ;; esac
                # The press time goes with the state: a chord is both keys pressed within a second of each other. A key
                # whose release was missed stayed DOWN for good, and a plain 3 s hold of the other key (raising the
                # volume) then returned to One UI (A07 HyperOS 6535c327: four key devices, the chord fired again and
                # again on its own, even during the return).
                echo "$val $(date +%s)" > "$KS/$k"
                read -r us ut 2>/dev/null < "$KS/up"; read -r ds dt 2>/dev/null < "$KS/down"
                gap=$(( ${ut:-0} - ${dt:-0} )); [ $gap -lt 0 ] && gap=$(( -gap ))
                if [ "$us" = DOWN ] && [ "$ds" = DOWN ] && [ $gap -le 1 ]; then
                    tok="$(date +%s).$RANDOM"; echo "$tok" > "$KS/both"
                    ( sleep 3
                      [ "$(cat "$KS/both" 2>/dev/null)" = "$tok" ] && [ "$(cut -d' ' -f1 "$KS/up")" = DOWN ] && [ "$(cut -d' ' -f1 "$KS/down")" = DOWN ] &&
                          echo "$(date) Volume Up + Volume Down held 3 s" >> "$STAGE/auto_return.log" &&
                          { case "$(cat "$KS/vibrator" 2>/dev/null)" in
                                '') ;;
                                timed_output) echo 200 > /sys/class/timed_output/vibrator/enable 2>/dev/null ;;
                                *) timeout 3 service call "$(cat "$KS/vibrator")" 3 i32 200 null >/dev/null 2>&1 ;;
                            esac; true; } &&
                          setprop oneos.guest.powerctl "keys:volume-up+down" ) &
                else
                    : > "$KS/both"
                fi
            done ) </dev/null >/dev/null 2>&1 &
            echo $! >> "$KS/pids"
        done
        echo "Return to One UI: hold Volume Up + Volume Down for 3 s (key devices: $(echo $KDEVS))"
    fi
fi

echo "=== TAKEOVER LAUNCHED SUCCESSFULLY ==="
