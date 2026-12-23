#!/system/bin/sh
# The root manager's own busybox (as oneos_switch.sh checked), never a
# search of /data; after the pivot the guest's copy in its /data.
BB=""
for c in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    [ -x "$c" ] && { BB=$c; break; }
done
[ -n "$BB" ] || [ "${ONEOS_APP:-0}" = 1 ] || BB=$(command -v busybox 2>/dev/null)
[ -n "$BB" ] || { echo "[Pivoted Root] FATAL: no busybox. Not starting the guest."; exit 1; }

echo "[Pivoted Root] Preparing pivot..."
cd /data/local/tmp/oneos/rootfs
$BB mount --make-rprivate /
if ! $BB pivot_root . postinstall; then
    echo "[Pivoted Root] Fallback: bind mounting rootfs onto itself..."
    $BB mount --bind . .
    if ! $BB pivot_root . postinstall; then
        echo "[Pivoted Root] FATAL: pivot_root failed completely! Aborting."
        exit 1
    fi
fi
# OneOS: guest_prepare.sh copied busybox into the guest /data, so nothing below
# (nor the keepers started from here) runs it from host /data/adb, which the
# guest sees read-only. The file keeps the name busybox: a multi-call busybox
# takes its applet from argv[0] and only reads it from argv[1] when it is called
# busybox (run 36a: /data/oneos_busybox answered every call 'applet not found').
/data/oneos_bin/busybox true 2>/dev/null && BB=/data/oneos_bin/busybox
echo "[Pivoted Root] busybox: $BB"
ONEOS_BOOT_DIR=/data/oneos_bootui
[ ! -f "$ONEOS_BOOT_DIR/boot_status.sh" ] || . "$ONEOS_BOOT_DIR/boot_status.sh"
$BB mount -t proc proc /proc
# OneOS: the kernel is the phone's. No sysrq from the guest (its watchdog
# writes 'c' to crash the kernel; the framework patch stops that too).
if $BB mount --bind /dev/null /proc/sysrq-trigger 2>/dev/null; then
    echo "[Pivoted Root] /proc/sysrq-trigger hidden from the guest"
else
    echo "[Pivoted Root] FATAL: could not hide /proc/sysrq-trigger. Not starting the guest."
    exit 1
fi
# OneOS: pivot_root left the host's whole old root at /postinstall, including
# vold's bind of the phone's real /data/media and every unbridged /data tree.
# Nothing in the guest needs it (this namespace is rprivate, so this does not
# touch the host).
# Shared folders (0.5.20, owner: "they wanna see their storage, gallery"),
# ONEOS_SHARE_FILES=1 only: One UI's own DCIM, Pictures, Download, Documents,
# Movies and Music, held here from the phone's real shared storage
# (this namespace's copy of host /data with the /data/media bridge taken off;
# the bridge also covers its pass_through peer) on a root-only tmpfs in this
# namespace.
# They are put over the guest's folders only after its vold has mounted its
# storage (share_folders below): the chown -R/chmod -R of /data/media further
# down and every recursive pass of guest_prepare.sh over the staged
# /data/media must never reach One UI's files. This namespace is rprivate, so
# none of it is ever seen by One UI; all of it ends with the guest.
SHARE_DIRS="DCIM Pictures Download Documents Movies Music"
SHARE_HOLD=/dev/.oneos_share
SHARE_HELD=""
if [ "${ONEOS_SHARE_FILES:-0}" = 1 ]; then
    # This namespace's copy of host /data still has the /data/media bridge on it; taken off here only
    # (rprivate: One UI and its daemons keep theirs), One UI's real storage is under it. A bind from a
    # mount of another namespace is refused (EINVAL: /proc/<pid>/cwd of a host process, 0.5.20 test).
    SRC=/postinstall/data/media/0
    if awk '$5 == "/postinstall/data/media"' /proc/self/mountinfo | grep -q .; then
        $BB umount -l /postinstall/data/media 2>/dev/null
    fi
    awk '$5 == "/postinstall/data/media"' /proc/self/mountinfo | grep -q . && SRC=/nonexistent
    # Never the guest's own storage (the staged /data/media, this root's /data/media).
    [ "$(stat -c %d:%i "$SRC" 2>/dev/null)" = "$(stat -c %d:%i /data/media/0 2>/dev/null)" ] && SRC=/nonexistent
    if [ -d "$SRC/" ] && mkdir -p "$SHARE_HOLD" && $BB mount -t tmpfs -o mode=0700,nosuid,nodev tmpfs "$SHARE_HOLD" &&
       $BB mount --make-private "$SHARE_HOLD"; then
        for d in $SHARE_DIRS; do
            [ -d "$SRC/$d" ] && [ ! -L "$SRC/$d" ] || continue
            mkdir -p "$SHARE_HOLD/$d" && $BB mount --bind "$SRC/$d" "$SHARE_HOLD/$d" &&
                $BB mount --make-private "$SHARE_HOLD/$d" && SHARE_HELD="$SHARE_HELD $d"
        done
        echo "[Pivoted Root] Shared folders held from One UI's storage:${SHARE_HELD:- none}"
    else
        echo "[Pivoted Root] Shared folders: One UI's storage not reachable ($SRC); this session keeps its own"
    fi
fi
# OneOS: stash resetprop and host sdk_full before unmounting /postinstall so we can
# switch ro.build.version.sdk_full after host netd restarts and before guest zygote starts.
case "${ONEOS_PROFILE:-}" in gta9|gta9wifi)
for _rp in /postinstall/data/adb/ksud /postinstall/data/adb/ap/bin/resetprop /postinstall/debug_ramdisk/resetprop /postinstall/sbin/resetprop; do
    if [ -x "$_rp" ]; then
        cp -L "$_rp" /data/resetprop 2>/dev/null && chmod 0755 /data/resetprop 2>/dev/null
        _h_sdk_full=$(getprop ro.build.version.sdk_full)
        [ -n "$_h_sdk_full" ] && [ -d /postinstall/data/local/tmp/oneos ] && \
            echo "ro.build.version.sdk_full=$_h_sdk_full" >> /postinstall/data/local/tmp/oneos/guest_props.overridden 2>/dev/null || true
        break
    fi
done
;; esac
$BB umount -l /postinstall 2>/dev/null
if awk '$5 ~ "^/postinstall(/|$)"' /proc/self/mountinfo | grep -q .; then
    echo "[Pivoted Root] FATAL: host mounts still under /postinstall. Not starting the guest."
    exit 1
fi
echo "[Pivoted Root] Host root detached from /postinstall"

export PATH=/system/bin:/system/xbin

# OneOS: /mnt and /storage came in from the host, and its pass_through,
# installer, androidwritable, runtime and user views are binds of the phone's
# real /data/media (and 0.5.31's read-only One UI view for Bring apps, /mnt/oneos_oneui).
# Drop them in this (private) namespace before anything in
# the guest runs; the guest builds its own from its staged /data/media below.
for m in $(awk '$5 ~ "^/(mnt/(pass_through|installer|androidwritable|runtime|user|oneos_oneui)|storage)(/|$)" {print $5}' /proc/self/mountinfo | sort -r); do
    $BB umount -l "$m" 2>/dev/null
done
left=$(awk '$5 ~ "^/(mnt/(pass_through|installer|androidwritable|runtime|user|oneos_oneui)|storage)(/|$)"' /proc/self/mountinfo | wc -l)
if [ "$left" != 0 ]; then
    echo "[Pivoted Root] FATAL: $left host storage views still mounted. Not starting the guest."
    exit 1
fi
echo "[Pivoted Root] Host storage views removed from the guest namespace"
# Rebuild the installer and androidwritable views the way init does, over the
# guest's own /mnt/user (zygote binds /mnt/installer/0 for apps that can
# install packages). /mnt is private to this namespace, so the new peer group
# is the guest's alone.
mkdir -p /mnt/user/0 /mnt/installer /mnt/androidwritable
$BB mount --make-shared /mnt
for v in installer androidwritable; do
    $BB mount --rbind /mnt/user /mnt/$v && $BB mount --make-rslave /mnt/$v
done

echo "[Pivoted Root] Setting up /data_mirror and /data/data mounts for Zygote isolation..."
$BB mount --bind /data/user/0 /data/data 2>/dev/null || true
$BB mount -t tmpfs tmpfs /data_mirror 2>/dev/null || true
mkdir -p /data_mirror/data_de/null/0 /data_mirror/data_ce/null/0 /data_mirror/cur_profiles /data_mirror/ref_profiles
chmod -R 777 /data_mirror
$BB mount --bind /data/user_de/0 /data_mirror/data_de/null/0 2>/dev/null || true
$BB mount --bind /data/user/0 /data_mirror/data_ce/null/0 2>/dev/null || true
mkdir -p /data/misc/profiles/cur /data/misc/profiles/ref
$BB mount --bind /data/misc/profiles/cur /data_mirror/cur_profiles 2>/dev/null || true
$BB mount --bind /data/misc/profiles/ref /data_mirror/ref_profiles 2>/dev/null || true

echo "[Pivoted Root] Setting up /data/media and emulated storage..."
mkdir -p /data/media/0/Android /data/media/0/Pictures/Screenshots /data/media/0/Download /data/media/0/DCIM /data/media/0/Documents
chown -R 1023:1023 /data/media 2>/dev/null || true
chmod -R 777 /data/media 2>/dev/null || true
# Match init.rc (bind /mnt/user/0 to /storage as rslave): /mnt is shared, so
# guest vold's FUSE mount at /mnt/user/0/emulated and /mnt/user/0/self/primary
# propagate into /storage for the guest root namespace (su --daemon, module
# scripts, and WebUIs) instead of leaving an empty private tmpfs at /storage.
mkdir -p /mnt/user/0/self /mnt/user/0/emulated/0
if $BB mount --rbind /mnt/user/0 /storage 2>/dev/null; then
    $BB mount --make-rslave /storage 2>/dev/null || true
else
    $BB mount -t tmpfs tmpfs /storage 2>/dev/null || true
    mkdir -p /storage/emulated/0
    $BB mount --bind /data/media/0 /storage/emulated/0 2>/dev/null || true
fi
$BB mount --bind /data/media/0 /mnt/user/0/emulated/0 2>/dev/null || true

echo "[Pivoted Root] Rootfs successfully activated as /"
# oneos_switch.sh's TMPDIR ($STAGE/tmp) is not a path of the pivoted
# root; mksh would fail a long here-document with it (see there). The
# guest's /data/local/tmp is the stage's own, made by guest_prepare.sh.
mkdir -p /data/local/tmp 2>/dev/null
export TMPDIR=/data/local/tmp

# Class paths. This shell inherits the HOST's BOOTCLASSPATH and
# SYSTEMSERVERCLASSPATH (One UI's, with Samsung jars such as knoxanalyticssdk
# and semwifi-service). init normally runs derive_classpath and load_exports
# them; nothing does that in the container, so the guest zygote got the host's
# list. Lineage survived that, but ColorOS's libhwui aborts zygote looking for
# com/oplus/media/OplusBitmapChecker, which lives in oplus-framework.jar on
# ColorOS's own boot class path. Derive the guest's lists the way init does.
DERIVE=/apex/com.android.sdkext/bin/derive_classpath
CLASSPATH_FILE=/data/system/environ/classpath
mkdir -p /data/system/environ
# A preview image (the Android 18 Developer Preview: codename DEV, platform jars with min_sdk_version DEV) gets
# its own version for the decision, through derive_classpath's override flags: with One UI's REL and known
# codenames (up to CinnamonBun) it left framework-location and the others out and the zygote died preloading.
DERIVE_ARGS=""
DV_CODE=$(sed -n 's/^ro.build.version.codename=//p' /system/build.prop 2>/dev/null | tail -n 1)
DV_SDK=$(sed -n 's/^ro.build.version.sdk=//p' /system/build.prop 2>/dev/null | tail -n 1)
DV_KNOWN=$(sed -n 's/^ro.build.version.known_codenames=//p' /system/build.prop 2>/dev/null | tail -n 1)
if [ -n "$DV_CODE" ] && [ "$DV_CODE" != REL ] && [ -n "$DV_SDK" ] && [ -n "$DV_KNOWN" ]; then
    DERIVE_ARGS="--override-device-sdk-version=$DV_SDK --override-device-codename=$DV_CODE --override-device-known-codenames=$DV_KNOWN"
    echo "[Pivoted Root] derive_classpath: the image's version (SDK $DV_SDK, codename $DV_CODE)"
fi
# shellcheck disable=SC2086
if [ -x "$DERIVE" ] && "$DERIVE" $DERIVE_ARGS "$CLASSPATH_FILE" > /data/derive_classpath.log 2>&1; then
    while read -r kw name value; do
        [ "$kw" = "export" ] && [ -n "$name" ] && export "$name=$value"
    done < "$CLASSPATH_FILE"
    echo "[Pivoted Root] Guest class paths loaded from $CLASSPATH_FILE:"
    sed 's/^/[Pivoted Root]   /' "$CLASSPATH_FILE" | cut -c1-400
else
    echo "[Pivoted Root] WARNING: derive_classpath failed, zygote keeps the host's class paths"
    sed 's/^/[Pivoted Root]   /' /data/derive_classpath.log 2>/dev/null | head -5
fi

# OneOS: every guest process, not just zygote, needs the guest class paths:
# app_process tools (oplus_defrag's defrag_wrap, settings/cmd/am run by the
# switch through nsenter) aborted with "Unable to find class
# com/oplus/media/OplusBitmapChecker" on the host's. Derive them first, and
# leave /data/oneos_genv.sh for commands entered from the host side.
cat > /data/oneos_genv.sh <<'GENV'
#!/system/bin/sh
[ -f /data/system/environ/classpath ] && while read -r kw name value; do
    [ "$kw" = "export" ] && [ -n "$name" ] && export "$name=$value"
done < /data/system/environ/classpath
exec "$@"
GENV
chmod 755 /data/oneos_genv.sh
echo "[Pivoted Root] Testing /dev/null resolution:"
exec 8< /dev/null
echo -n "FD 8: "
$BB readlink /proc/$$/fd/8
exec 8<&-

echo "[Pivoted Root] Testing su availability:"
su -c id || echo "su check non-fatal"
# OneOS: what the guest gets of host /data/adb and /data/apex (guest_prepare.sh
# binds both read-only); a failure above or a write error later points here.
for d in /data/adb /data/apex; do
    echo "[Pivoted Root] $d: $(awk -v p="$d" '$5 == p {print $6}' /proc/self/mountinfo | tail -n 1)"
done

# Foldable layouts. The host's display_layout_configuration.xml is Samsung's.
# ColorOS's DeviceStateToLayoutMapExtImpl.updateRealDisplayAddressId
# (oplus-services.jar) reads each <display>'s <address> without a null check
# and, for every state but 0, looks it up in a map that only state 0's displays
# fill (it takes the display disabled in state 0 for the big panel and the
# enabled one for the small panel). Samsung's file breaks one of these rules,
# and the NPE took DisplayManagerService and system_server down during
# bootstrap. Hide it in this namespace only; once the guest SurfaceFlinger
# reports both panels, ONEOS_GUEST_FOLD=layout (the default) writes our own file
# into the copy (below, after the HW overlay switch).
# The file has to be absent, not empty: an empty <layouts/> enables no display
# at all and DisplayManagerService times out waiting for a default display. A
# copy of the directory without it keeps the per-panel display_id_*.xml.
# One UI images (0.5.22, guest_prepare.sh): the merged floating feature list and the phone's camera
# configuration, in this namespace only.
if [ -f /data/oneos_floating_feature.xml ] && [ -f /vendor/etc/floating_feature.xml ]; then
    chcon u:object_r:vendor_configs_file:s0 /data/oneos_floating_feature.xml 2>/dev/null
    $BB mount --bind /data/oneos_floating_feature.xml /vendor/etc/floating_feature.xml && \
        echo "[Pivoted Root] Floating features: merged list bound over /vendor/etc/floating_feature.xml"
fi
if [ -f /data/oneos_system_floating_feature.xml ] && [ -f /system/etc/floating_feature.xml ]; then
    chcon u:object_r:system_file:s0 /data/oneos_system_floating_feature.xml 2>/dev/null
    $BB mount --bind /data/oneos_system_floating_feature.xml /system/etc/floating_feature.xml && \
        echo "[Pivoted Root] Floating features: the image's /system/etc list with the phone's camera lines bound"
fi
if [ -d /data/oneos_cameradata ] && [ -d /system/cameradata ]; then
    chcon -R u:object_r:system_file:s0 /data/oneos_cameradata 2>/dev/null
    $BB mount --bind /data/oneos_cameradata /system/cameradata && \
        echo "[Pivoted Root] Camera: the phone's cameradata bound over /system/cameradata"
fi
# Video recording on Exynos phones (11-19 report 2991b714, A56 on Nothing OS: rear video froze
# after 2 s, "couldn't save"): the guest recorded with its own software encoder
# c2.android.avc.encoder, which faulted reading the camera's 1080p buffer
# (SIGSEGV SEGV_ACCERR in CopyRow_NEON <- NV12ToI420 <- C2SoftAvcEnc::setEncodeArgs), three
# times; the phone's Exynos Codec2 service logged nothing, it was never asked. Rank the software
# video encoders after every other one in this namespace only, so MediaCodecList offers the
# phone's hardware encoders first; the software ones stay for anything only they can do.
# Only where the phone's own lists name a hardware Exynos or Qualcomm (c2.qti) video encoder. ONEOS_GUEST_SW_VENC=keep: as is.
VPERF=/vendor/etc/media_codecs_performance.xml
if [ "${ONEOS_GUEST_SW_VENC:-last}" != keep ] && [ -f "$VPERF" ] && grep -q '</MediaCodecs>' "$VPERF" && \
   cat /vendor/etc/media_codecs*.xml 2>/dev/null | grep -qE 'name="c2\.(exynos|qti)\.(h264|avc|hevc|h265)\.encoder"'; then
    VADD=''
    for c in avc:video/avc hevc:video/hevc; do
        VADD="$VADD    <MediaCodec name=\"c2.android.${c%%:*}.encoder\" type=\"${c#*:}\" update=\"true\" rank=\"4096\" />\n"
    done
    if $BB awk -v add="$VADD" '{ l[NR] = $0 } /<\/MediaCodecs>/ { last = NR }
            END { for (i = 1; i <= NR; i++) { if (i == last) printf "  <Encoders>\n%s  </Encoders>\n", add; print l[i] } }' \
            "$VPERF" > /data/oneos_media_codecs_performance.xml && grep -q 'c2.android.avc.encoder" type="video/avc" update="true" rank="4096"' /data/oneos_media_codecs_performance.xml; then
        chmod 644 /data/oneos_media_codecs_performance.xml
        chcon u:object_r:vendor_configs_file:s0 /data/oneos_media_codecs_performance.xml 2>/dev/null
        $BB mount --bind /data/oneos_media_codecs_performance.xml "$VPERF" && \
            echo "[Pivoted Root] Video encoders: the guest's software AVC/HEVC encoders ranked after the phone's hardware ones"
    else
        echo "[Pivoted Root] Video encoders: $VPERF not rewritten, left as it is"
    fi
fi
DISPLAYCONFIG=/vendor/etc/displayconfig
LAYOUT_HIDDEN=0
rm -f /data/oneos_fold_mode /data/oneos_inner_display
if [ -f "$DISPLAYCONFIG/display_layout_configuration.xml" ] && [ "${ONEOS_KEEP_FOLD_LAYOUT:-0}" != "1" ]; then
    rm -rf /data/oneos_displayconfig && mkdir -p /data/oneos_displayconfig
    for f in "$DISPLAYCONFIG"/*; do
        [ "$(basename "$f")" = display_layout_configuration.xml ] || cp -p "$f" /data/oneos_displayconfig/
    done
    chmod 755 /data/oneos_displayconfig && chmod 644 /data/oneos_displayconfig/*
    $BB mount --bind /data/oneos_displayconfig "$DISPLAYCONFIG" && LAYOUT_HIDDEN=1 && \
        echo "[Pivoted Root] Fold layout config hidden from the guest ($(ls /data/oneos_displayconfig | wc -l) display configs kept)"
fi

# Gap splash (oneos_switch.sh): [4b/6] froze One UI's surfaceflinger
# (SIGSTOP) on the switcher's OneOS screen instead of killing it, so its
# composer client stayed and the panel kept that frame through the host-side
# setup (run 32: 31.6 s of black, 23 s of it guest_prepare.sh). Kill it now,
# before the composer restart: alive, it would come back through the composer's
# "onrestart restart surfaceflinger". From here to ColorOS's first frame was
# 4.3 s in run 32 (composer restart 13:09:51.94, first frame 13:09:56.18).
if [ -s /data/oneos_host_sf_frozen ]; then
    FZ=$(cat /data/oneos_host_sf_frozen)
    rm -f /data/oneos_host_sf_frozen
    setprop ctl.stop surfaceflinger
    [ "$(cat /proc/$FZ/comm 2>/dev/null)" = surfaceflinger ] && kill -9 "$FZ" 2>/dev/null
    n=0
    while [ $n -lt 20 ] && [ -d "/proc/$FZ" ]; do n=$((n + 1)); sleep 0.1; done
    echo "[Pivoted Root] Gap splash: One UI's frozen surfaceflinger $FZ released at $(date +%T) ($([ -d "/proc/$FZ" ] && echo 'still there' || echo gone))"
fi

# A guest restart retained its splash in the composer while installers ran.
# Thaw that exact compositor before restarting it for the new guest client.
command -v oneos_boot_release_display >/dev/null 2>&1 && oneos_boot_release_display

# The vendor composer still treats the killed host SurfaceFlinger as its client:
# every frame from the guest's came back NO_RESOURCES on both displays and the
# panel kept showing One UI's last frame. Restart it so the guest gets a fresh
# client.
# Snapdragon's composer service is vendor.qti.hardware.display.composer,
# Samsung's Exynos one vendor.hwcomposer-3 (Galaxy S26+ Exynos and Z Flip7
# probes, 2026-10-25). Not every phone uses one of those two names -- the
# Galaxy A56 probe (2026-10-30) runs the AIDL composer as
# android.hardware.graphics.composer3-service.exynos -- so when neither is
# there, take the running init service whose own name says it is the display
# composer rather than skip the restart (here) or fail the return
# (return_to_oneui.sh).
COMPOSER_SVC=""
for c in vendor.qti.hardware.display.composer vendor.hwcomposer-3; do
    [ -n "$(getprop init.svc.$c)" ] && { COMPOSER_SVC=$c; break; }
done
[ -n "$COMPOSER_SVC" ] || COMPOSER_SVC=$(getprop | "$BB" sed -n 's/^\[init\.svc\.\([^]]*\)\]: \[running\]$/\1/p' | "$BB" grep -m1 -E 'hwcomposer|display\.composer|graphics\.composer')
echo "[Pivoted Root] Restarting the vendor display composer (${COMPOSER_SVC:-none found})..."
# Stopped and started, not ctl.restart: init runs a service's onrestart
# commands only when it restarts it, and the composer's "onrestart restart
# surfaceflinger" brought One UI's surfaceflinger back. When that one
# registered with the new composer before it was killed below, it took the
# hotplug of every built-in panel but the primary: SDM creates and announces
# a built-in display once, and the guest's SurfaceFlinger, registering later,
# was only given the primary again (Z Fold7 report 1b88226a: "Builtin display
# created ... client id 3" to the dead One UI surfaceflinger, BR_DEAD_REPLY;
# no cover in the guest, so no fold layout, inner panel only, touch lost).
# ONEOS_COMPOSER_RESTART=restart keeps ctl.restart.
if [ -n "$COMPOSER_SVC" ]; then
    if [ "${ONEOS_COMPOSER_RESTART:-stopstart}" = restart ]; then
        setprop ctl.restart "$COMPOSER_SVC"
    else
        setprop ctl.stop "$COMPOSER_SVC"
        n=0
        while [ $n -lt 30 ] && [ "$(getprop init.svc.$COMPOSER_SVC)" != stopped ]; do n=$((n + 1)); sleep 0.1; done
        echo "[Pivoted Root] Composer stopped after $((n * 100)) ms ($(getprop init.svc.$COMPOSER_SVC)); started again without its onrestart"
        setprop ctl.start "$COMPOSER_SVC"
    fi
fi
# With the gap splash, the black that is left is from here to the first boot
# animation frame, and most of it was fixed sleeps. Run 33 (all.log): the
# splash's surfaceflinger died 14:41:22.70, the new composer had registered
# AidlComposer at 14:41:23.157, the host surfaceflinger its onrestart revived
# (14:41:22.998) was gone before it got a composer client, but this sleep 2 and
# the one after the guest's surfaceflinger below kept the panel black until the
# animation's first frame at 14:41:27.31 (4.6 s). So wait for the new composer
# instead: 0.5 s first (the old one must be gone, or service check finds its
# entry), then until it is registered, at most the old 2 s.
# ONEOS_GAP_FAST=0 (guest_prepare.sh: /data/oneos_gap_slow) keeps both sleeps.
if [ -f /data/oneos_gap_slow ]; then
    sleep 2
else
    sleep 0.5
    n=0
    while [ $n -lt 15 ] && ! service check android.hardware.graphics.composer3.IComposer/default 2>/dev/null | grep -q ': found'; do
        n=$((n + 1)); sleep 0.1
    done
    echo "[Pivoted Root] Composer registered after $((5 + n))00 ms"
fi
# The composer's rc has "onrestart restart surfaceflinger", which brings the
# HOST surfaceflinger back. Any surfaceflinger alive now is the host's (the
# guest's is started below), so stop it before it owns the display and the
# "SurfaceFlinger" service name. oneos_switch.sh keeps it stopped.
setprop ctl.stop surfaceflinger
n=0
while [ $n -lt 20 ] && pidof surfaceflinger >/dev/null; do
    kill -9 $(pidof surfaceflinger) 2>/dev/null
    n=$((n + 1)); sleep 0.1
done
echo "[Pivoted Root] Host surfaceflinger after composer restart: $(pidof surfaceflinger || echo none)"

# What the composer has to offer, recorded BEFORE the guest's SurfaceFlinger
# asks for it. The diag rounds in oneos_switch.sh all start from
# `pidof surfaceflinger`, so a guest SF that dies leaves no display diag at all:
# the Galaxy S24 Ultra report of 2026-10-30 aborted with "No matching frame rate
# modes for primary range" and its bundle had nothing to say why, while its
# One UI offers 21 modes (its probe the same day). This runs first and keeps the
# mode list whatever SF then does with it.
# Reads files, and one lshal bounded by timeout, on a composer that has just
# registered: no plain dumpsys and no service walk here, the host's
# system_server is frozen at this point (0.4.11 hung every switch that way).
# $STAGE is the host side's name for the stage; this script runs inside the
# pivoted root, where the stage's own /data IS /data. Write it where the log
# collector already looks: collect.list takes "$S"/data/*.log for every guest
# log (takeover.log and the rest), so one .log there needs no collector change.
CD=/data/oneos_composer_before_sf.log
{
    echo "== composer service ${COMPOSER_SVC:-none found}"
    [ -z "$COMPOSER_SVC" ] || echo "init.svc.$COMPOSER_SVC: $(getprop "init.svc.$COMPOSER_SVC")"
    service check android.hardware.graphics.composer3.IComposer/default 2>&1
    echo
    echo "== panel modes the kernel reports (/sys/class/drm)"
    for c in /sys/class/drm/card*-*; do
        [ -r "$c/modes" ] || continue
        echo "-- $(basename "$c") status=$(cat "$c/status" 2>/dev/null) enabled=$(cat "$c/enabled" 2>/dev/null)"
        cat "$c/modes" 2>/dev/null
    done
    echo
    echo "== vendor display configs (the file name is the display id it is for)"
    ls -l /vendor/etc/displayconfig /odm/etc/displayconfig 2>&1
    echo
    echo "== the composer's own dump"
    # An AIDL composer (every phone OneOS knows) answers dumpsys, not lshal
    # debug (HIDL only); one named service, bounded.
    timeout 5 dumpsys android.hardware.graphics.composer3.IComposer/default 2>&1 | head -n 400 ||
        echo "dumpsys of the composer: no answer in 5 s"
    if command -v lshal >/dev/null 2>&1; then
        timeout 5 lshal debug android.hardware.graphics.composer3.IComposer/default 2>&1 ||
            echo "lshal debug: no answer in 5 s"
    else
        echo "no lshal in this image"
    fi
} > "$CD" 2>&1

# Shader caches. init.rc makes /data/misc/surfaceflinger (0700 system system)
# and sets service.sf.cache_dir_available; the container has no init, so the
# guest's RenderEngine could not save one (run 32 all.log:276689, 39 times:
# "error creating cache file /data/misc/surfaceflinger/skia_shaders" and
# egl_shaders, "No such file or directory") and compiled every shader again in
# each session: a stutter the first time each blur, animation or window shape
# is drawn. This is the guest's own /data (the stage).
mkdir -p /data/misc/surfaceflinger && chown 1000:1000 /data/misc/surfaceflinger && chmod 0700 /data/misc/surfaceflinger
[ "$(getprop service.sf.cache_dir_available)" = 1 ] || setprop service.sf.cache_dir_available 1 2>/dev/null || true
mkdir -p /data/misc/surfaceflinger/unirender_cache && chown 1000:1000 /data/misc/surfaceflinger/unirender_cache && chmod 0700 /data/misc/surfaceflinger/unirender_cache
echo "[Pivoted Root] Starting guest SurfaceFlinger..."
# sf.log used to grow without bound: the guest's RenderEngine dumps LLVM IR for
# every shader it compiles ("Global Value @fullLiteral...") and got to 300+ MB in
# ~3 minutes, filling /data. SurfaceFlinger's real diagnostics go through logcat,
# so stderr can be dropped.
/system/bin/surfaceflinger > /dev/null 2>&1 &
SF_PID=$!
echo "[Pivoted Root] SurfaceFlinger PID: $SF_PID"
# The loop below already waits for the "SurfaceFlinger" service (5 s at most),
# and nothing else can hold that name now: the frozen host one died above and
# the revived one was killed before its init finished (run 33: it never got a
# composer client). Run 33's guest surfaceflinger was up 0.2 s after it started
# (14:41:25.337 -> power mode set 14:41:25.55), the fixed 2 s only delayed the
# boot animation (see the composer restart above).
if [ -f /data/oneos_gap_slow ]; then sleep 2; else sleep 0.5; fi

# Samsung's composer rejected ColorOS's surfaceflinger's command batches
# (executeCommands BAD_VALUE, presentOrValidate NO_RESOURCES on every frame:
# black panel). Disable hardware overlays (developer options "Disable HW
# overlays", SurfaceFlinger transaction 1008) so everything is GPU-composed
# and the composer only gets the client target buffer.
n=0
while [ $n -lt 25 ] && ! service check SurfaceFlinger 2>/dev/null | grep -q ": found"; do
    n=$((n + 1)); sleep 0.2
done
# /data/oneos_hwc (guest_prepare.sh) leaves the overlays on: the default since
# run 44 for guests without oplus-services.jar and since 0.4.76 for ColorOS
# (see there), ONEOS_GUEST_HWC=0 for GPU composition.
# The docs record that 1008 did not stop the rejected frames (run 23 still had
# 3890); the surfaceflinger patch that skips IQtiComposer3Client did, and the
# Pixel surfaceflinger has no such client. Forcing GPU composition is costly:
# every frame of the 2504x2256 panel goes through RenderEngine (run 32 diag_90
# surfaceflinger.txt: clientType=DEVOPTFORCECLIENT) and SurfaceFlinger counted
# 4800 GPU missed frames by 110 s (run 31: 5291 without window blur), about 45
# a second; run 43's Pixel about 2 a second (221 by diag_90).
if [ -f /data/oneos_hwc ]; then
    echo "[Pivoted Root] SurfaceFlinger HW overlays left on (the default; ONEOS_GUEST_HWC=0 for GPU composition)"
    # Run 44: should the composer reject the frames anyway (a black panel),
    # force GPU composition by itself instead of waiting for the return keys.
    # Its rejections (run 23's executeCommands / presentOrValidate lines)
    # since now are counted 5, 15 and 30 s on; past 30, transaction 1008 once.
    HWC_T0=$(date +%s)
    (
        n=0
        for w in 5 10 15; do
            sleep $w
            n=$(logcat -d -b main -s SurfaceFlinger:E -T "$HWC_T0.000" 2>/dev/null | grep -c -E 'executeCommands failed|presentOrValidate failed')
            if [ "$n" -gt 30 ]; then
                service call SurfaceFlinger 1008 i32 1 > /data/sf_1008.log 2>&1
                : > /data/oneos_hwc_forced
                echo "[Pivoted Root] composer rejected $n frames with HW overlays: GPU composition forced: $(cat /data/sf_1008.log)"
                exit 0
            fi
        done
        echo "[Pivoted Root] SurfaceFlinger HW overlays kept: $n composer rejections in the first 30 s"
    ) </dev/null 2>/dev/null &
else
    service call SurfaceFlinger 1008 i32 1 > /data/sf_1008.log 2>&1
    echo "[Pivoted Root] SurfaceFlinger HW overlays disabled: $(cat /data/sf_1008.log)"
fi

# Fold layout (see "Foldable layouts" above), like the Find N6: lid closed
# (Samsung's device state 0) puts ColorOS on the cover, lid open (3) on the
# inner panel; the other panel is switched off. State 0 comes first and lists
# both panels with the cover enabled: ColorOS maps addresses by that rule, so
# with the real ids its mapping is the identity. The ids come from the guest
# SurfaceFlinger: port 147 is the inner panel, 148 the cover (run 30; the Find
# N6's own overlay uses the same two ports). SurfaceFlinger keeps the port in
# the id's low byte, which is where DeviceStateToLayoutMap takes the port from
# when the file has no <port>. ONEOS_GUEST_FOLD=off: inner panel only (run 30).
# OneOS: the ports come from the host's touch-to-display associations
# (sec_touchscreen = inner, sec_touchscreen2 = cover), 147/148 when the file
# does not say, so another foldable does not get the Fold's.
if [ "$LAYOUT_HIDDEN" = 1 ] && [ "${ONEOS_GUEST_FOLD:-layout}" != off ]; then
    IN_PORT=''; CV_PORT=''
    for f in /vendor/etc/input-port-associations.xml /vendor/odm/etc/input-port-associations.xml; do
        [ -f "$f" ] || continue
        IN_PORT=$(sed -n 's/.*<port display="\([0-9][0-9]*\)" input="sec_touchscreen".*/\1/p' "$f" | head -1)
        CV_PORT=$(sed -n 's/.*<port display="\([0-9][0-9]*\)" input="sec_touchscreen2".*/\1/p' "$f" | head -1)
        break
    done
    [ -n "$IN_PORT" ] && [ -n "$CV_PORT" ] && [ "$IN_PORT" != "$CV_PORT" ] || { IN_PORT=147; CV_PORT=148; }
    echo "[Pivoted Root] Fold ports: inner $IN_PORT, cover $CV_PORT"
    INNER=''; COVER=''; n=0
    while [ $n -lt 25 ]; do
        DIDS=$(dumpsys SurfaceFlinger --display-id 2>/dev/null)
        INNER=$(echo "$DIDS" | sed -n "s/^Display \([0-9][0-9]*\) (HWC display [0-9]*): port=$IN_PORT .*/\1/p" | head -1)
        COVER=$(echo "$DIDS" | sed -n "s/^Display \([0-9][0-9]*\) (HWC display [0-9]*): port=$CV_PORT .*/\1/p" | head -1)
        [ -n "$INNER" ] && [ -n "$COVER" ] && break
        n=$((n + 1)); sleep 0.2
    done
    if [ -n "$INNER" ] && [ -n "$COVER" ] && [ "$INNER" != "$COVER" ]; then
        # Each entry: state, the panel it shows, the panel it switches off.
        # Run 44: a guest without oplus-services.jar (Pixel) gets AOSP's fold
        # states as yogi's own file maps them: 0 closed and 3 rear display on
        # the cover, 1 half open and 2 open on the inner panel (4 and 5, both
        # panels on, left out). Run 43 had only 0 and 3, so its rear display
        # state went to the inner panel. ColorOS keeps Samsung's 0 and 3.
        if case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac && [ "${ONEOS_GUEST_FORM:-}" = fold ] &&
           grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' /system/build.prop 2>/dev/null; then
            # Fold8's native states mark CLOSE and TENT as OUTER_PRIMARY.
            STATES="-1:$INNER:$COVER 0:$COVER:$INNER 1:$COVER:$INNER 3:$INNER:$COVER"
            LNOTE="Fold8 One UI 9.5: closed and tent use the cover; open uses the inner."
        elif [ -e /system/framework/oplus-services.jar ]; then
            # Samsung's states from the phone's own device_state_configuration.xml:
            # 0 (lid closed) on the cover, every other one on the inner panel.
            # The Z Fold8 Ultra and Z Fold7 list 0 CLOSE and 3 OPEN; the Z Fold8
            # (h8q) adds 1 TENT, which had no layout.
            STATES="0:$COVER:$INNER"
            DSC=/vendor/etc/devicestate/device_state_configuration.xml
            # Match the same root-prepared state file the guest framework reads.
            if [ -f /data/system/devicestate/device_state_configuration.xml ] && [ ! -L /data/system/devicestate/device_state_configuration.xml ]; then
                DSC=/data/system/devicestate/device_state_configuration.xml
            fi
            for id in $(sed -n 's/.*<identifier>\([0-9][0-9]*\)<\/identifier>.*/\1/p' "$DSC" 2>/dev/null | sort -un); do
                [ "$id" = 0 ] || STATES="$STATES $id:$INNER:$COVER"
            done
            [ "$STATES" != "0:$COVER:$INNER" ] || STATES="$STATES 3:$INNER:$COVER"
            LNOTE="Samsung's device states: 0 (lid closed) on the cover, the others ($(echo "$STATES" | tr ' ' '\n' | sed -n 's/:.*//p' | grep -v '^0$' | tr '\n' ' ')) on the inner panel."
        elif [ -e /system/system_ext/framework/miui-services.jar ] || [ -e /system_ext/framework/miui-services.jar ]; then
            # HyperOS's own states (guest_prepare.sh binds a lid-switch copy of
            # its product device_state_configuration.xml): 0 CLOSED and 1 TENT
            # outer primary, 2 HALF_OPENED and 3 OPENED inner, 4 OPENED_REVERSE
            # outer (the Pixel order below put 3 on the cover).
            STATES="0:$COVER:$INNER 1:$COVER:$INNER 2:$INNER:$COVER 3:$INNER:$COVER 4:$COVER:$INNER"
            LNOTE="HyperOS fold states 0 closed and 1 tent on the cover, 2 half open and 3 open on the inner panel, 4 reverse on the cover."
        else
            # AOSP's numbering is only right for an image that brings its own
            # device states, because it is its own file that makes 1 and 2
            # happen (yogi: 0 closed, 1 half open, 2 open, 3 rear display).
            # A bar-phone image brings none, so the guest falls back to the
            # phone's /vendor/etc/devicestate, and this Fold declares just
            # 0 CLOSE and 3 OPEN on the lid switch: under AOSP's numbering
            # state 3 is the rear display, so folded AND unfolded both landed
            # on the cover and the inner panel was never enabled at all
            # (Nothing OS run 5, 2026-10-31 -- "inner display doesn't work").
            # So ask the guest's own filesystem first. /vendor is the host's
            # here and must not count as the image's.
            GDSC=""
            for f in /product/etc/devicestate /system/product/etc/devicestate \
                     /system_ext/etc/devicestate /system/system_ext/etc/devicestate \
                     /system/etc/devicestate /odm/etc/devicestate; do
                [ -f "$f/device_state_configuration.xml" ] && { GDSC="$f/device_state_configuration.xml"; break; }
            done
            if [ -n "$GDSC" ]; then
                STATES="0:$COVER:$INNER 1:$INNER:$COVER 2:$INNER:$COVER 3:$COVER:$INNER"
                LNOTE="AOSP fold states 0 closed, 1 half open, 2 open, 3 rear display (the image's own $GDSC)."
            else
                # The states the guest will really be handed, in its own search
                # order: 0 (lid closed) on the cover, every other one on the
                # inner panel, as the ColorOS branch above does.
                HDSC=/vendor/etc/devicestate/device_state_configuration.xml
                if [ -f /data/system/devicestate/device_state_configuration.xml ] &&
                        [ ! -L /data/system/devicestate/device_state_configuration.xml ]; then
                    HDSC=/data/system/devicestate/device_state_configuration.xml
                fi
                STATES="0:$COVER:$INNER"
                for id in $(sed -n 's/.*<identifier>\([0-9][0-9]*\)<\/identifier>.*/\1/p' "$HDSC" 2>/dev/null | sort -un); do
                    [ "$id" = 0 ] || STATES="$STATES $id:$INNER:$COVER"
                done
                [ "$STATES" != "0:$COVER:$INNER" ] || STATES="$STATES 3:$INNER:$COVER"
                LNOTE="the image brings no device states, so the phone's ($HDSC): 0 closed on the cover, every other one on the inner panel."
            fi
        fi
        {
            echo '<?xml version="1.0" encoding="utf-8"?>'
            echo "<!-- OneOS (guest_start.sh): $LNOTE -->"
            echo '<layouts>'
            for s in $STATES; do
                st=${s%%:*}; on=${s#*:}; off=${on#*:}; on=${on%%:*}
                cat <<LAYOUT
    <layout>
        <state>$st</state>
        <display enabled="true" defaultDisplay="true">
            <address>$on</address>
        </display>
        <display enabled="false">
            <address>$off</address>
        </display>
    </layout>
LAYOUT
            done
            echo '</layouts>'
        } > /data/oneos_displayconfig/display_layout_configuration.xml
        chmod 644 /data/oneos_displayconfig/display_layout_configuration.xml
        echo layout > /data/oneos_fold_mode
        # The inner panel's id for the UI activator's density and fold line
        # (oneos_switch.sh, run 44).
        echo "$INNER" > /data/oneos_inner_display; chmod 644 /data/oneos_inner_display
        # Fold8 One UI 9.5 reports 213 physical dpi for both displays even
        # when ro.sf.lcd_density is 420. Set a guest WindowManager default
        # for each physical panel before system_server reads its settings.
        if case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac && [ "${ONEOS_GUEST_FORM:-}" = fold ] &&
           grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' /system/build.prop 2>/dev/null; then
            f8_density=$(getprop ro.sf.lcd_density)
            case "$f8_density" in
                [2-6][0-9][0-9]) [ "$f8_density" -ge 240 ] && [ "$f8_density" -le 640 ] || f8_density=420 ;;
                *) f8_density=420 ;;
            esac
            f8_dset=/data/system/display_settings.xml
            if [ ! -L "$f8_dset" ] && [ ! -L /data/system ] &&
               f8_temp=$(mktemp -d /data/system/oneos-density.XXXXXX); then
                f8_input="$f8_temp/input"
                f8_output="$f8_temp/output"
                if [ ! -s "$f8_dset" ]; then
                    printf '%s\n' '<?xml version="1.0" encoding="utf-8"?>' '<display-settings>' '</display-settings>' > "$f8_input"
                elif [ "$(head -c 3 "$f8_dset")" = ABX ]; then
                    abx2xml "$f8_dset" "$f8_input" 2>/dev/null || : > "$f8_input"
                else
                    cat "$f8_dset" > "$f8_input"
                fi
                f8_id_type=$(sed -n 's/.*<config identifier="\([0-9]*\)".*/\1/p' "$f8_input" /vendor/etc/display_settings.xml 2>/dev/null | head -n 1)
                f8_inner="local:$INNER"; f8_cover="local:$COVER"
                if [ "$f8_id_type" = 1 ]; then
                    f8_inner="port:$((INNER % 256))"; f8_cover="port:$((COVER % 256))"
                fi
                if awk -v inner="$f8_inner" -v cover="$f8_cover" -v density="$f8_density" '
                    BEGIN {
                        panels[1] = inner; panels[2] = cover
                        policy = " isHomeSupported=\"false\" shouldShowSystemDecors=\"false\""
                    }
                    /<display[[:space:]]/ {
                        for (i = 1; i <= 2; i++) {
                            key = "name=\"" panels[i] "\""
                            if (!index($0, key)) continue
                            seen[i] = 1
                            # Display 0 always supports Home and system decorations.
                            # The other internal panel must never start a DeX Home.
                            gsub(/[[:space:]]+(isHomeSupported|shouldShowSystemDecors)="[^"]*"/, "")
                            sub(key, key policy)
                            if ($0 !~ /forcedDensity(Ratio)?=/)
                                sub(key, key " forcedDensity=\"" density "\"")
                        }
                    }
                    /<\/display-settings>/ {
                        for (i = 1; i <= 2; i++)
                            if (!seen[i]) print "    <display name=\"" panels[i] "\"" policy " forcedDensity=\"" density "\" />"
                        closed = 1
                    }
                    { print }
                    END { if (!closed) exit 1 }
                ' "$f8_input" > "$f8_output" &&
                   chown 1000:1000 "$f8_output" && chmod 600 "$f8_output" &&
                   "$BB" chcon u:object_r:system_data_file:s0 "$f8_output" &&
                   mv -f "$f8_output" "$f8_dset"; then
                    echo "[Pivoted Root] Fold8 One UI 9.5: $f8_density dpi defaults for $f8_inner and $f8_cover"
                else
                    echo "[Pivoted Root] Fold8 One UI 9.5: display density defaults not written"
                fi
                rm -f "$f8_input" "$f8_output"
                rmdir "$f8_temp"
            fi
        fi
        # vivo in fold mode 1 (ro.vivo.device.type=foldable): the inner panel as vivo's
        # main panel (patches/vivo_guards.py, OneOSVivoPrimaryDisplay). SurfaceFlinger
        # named the cover primary at boot and the inner panel's brightness never
        # followed the slider (F8U run 14). Before system_server, which reads it.
        if [ -e /system/framework/vivo-services.jar ] && [ "$(getprop ro.vivo.device.type)" = foldable ]; then
            setprop oneos.vivo.inner_display "$INNER" &&
                echo "[Pivoted Root] vivo main panel: inner $INNER (oneos.vivo.inner_display)"
        fi
        echo "[Pivoted Root] Fold layout: lid closed -> cover $COVER, lid open -> inner $INNER (states$(for s in $STATES; do printf ' %s' "${s%%:*}"; done))"
    else
        echo "[Pivoted Root] WARNING: no fold layout (SurfaceFlinger gave inner '$INNER', cover '$COVER'); inner display only"
    fi
fi

# Render rate, Pixel guest (run 42). Pixel's DisplayModeDirector gives
# SurfaceFlinger an app-request render range of [0, 120] next to the primary
# [120, 120] the UI activator's min/peak refresh rate set (the cover: [0, inf]
# for both), and on these VRR panels (one mode each, 240 Hz vsync, 120 fps peak,
# rates down to 1 Hz) SurfaceFlinger dropped to 1 Hz within 10 ms of every
# window transition: 9 freezes of 1-2.4 s in 5 minutes (Davey 1038 ms, "Faking
# VSYNC due to driver stall"). ColorOS kept [120, 120] and did not (below thermal status CRITICAL; at
# CRITICAL its range is capped to 0-60 Hz too and a fold stalled the same way:
# guest_props.sh, set_display_power_timer_ms, build 106). Each
# panel's primary and app-request render ranges are pinned with SurfaceFlinger's
# backdoor transaction 1035 (i32 mode id, i64 physical display id, f min, f max;
# this image's surfaceflinger: readInt32, readUint64, readFloat twice ->
# setActiveModeFromBackdoor), on the panel's active mode. While pinned,
# SurfaceFlinger ignores DisplayManager's policies
# (setDesiredDisplayModeSpecsInternal returns early on the backdoor flag), so
# the guest's thermal cap and refresh settings no longer reach it. Up to 0.4.22
# the range was [60, 120]: SurfaceFlinger's idle timer (250 ms) and content
# detection then rendered "normal" frame-rate-category content at 60 Hz (S25
# Ultra af6c2b17: 47 s of the first 2 minutes at 60 Hz, 74 s at 120; testers
# said it felt like 60 Hz). Since 0.4.23 it is [N, 120] with N the active
# mode's vsync rate, at most 120: 120 on the S25 Ultra and on the Fold's VRR
# panels (240 Hz vsync), and never more than a panel can show. The parcel result
# and the policy SurfaceFlinger then reports are logged. Pixel only (no
# oplus-services.jar); ONEOS_GUEST_SF_PIN=0 leaves the ranges to DisplayManager.
# 0.4.55: the pin goes through /data/oneos_sf_kick.sh, which oneos_switch.sh's
# panel keeper runs again later. Reports since 0.4.38 (S25 Ultra e6a54d95, S25+
# 5e94e07b, Z Flip5 51bad347; 10-15 fps "since the last update"): the guest's
# SurfaceFlinger at 120 Hz and pinned there, the panel at 24 Hz the whole session
# (/sys/class/lcd/panel/vrr "24", its low-frequency range 10-24 Hz where a good
# session has 10-120), every frame paced at 24 Hz. One UI's SurfaceFlinger,
# frozen on the switch screen, had left the panel in its idle 24 Hz mode, and
# the restarted composer took the guest's request for its default mode as
# already done. So each display is switched to another mode of its resolution
# and back to the top one (<= 120 Hz), which makes the composer program the
# panel, and pinned at that top rate (a 60 Hz cover at 60: "60-120" was
# refused there, Z Flip5). Displays not listed yet are left to the keeper.
# A VRR panel lists modes whose vsync is above its peak (Z Fold8 Ultra: 240 Hz
# vsync, 120 fps at most): such a mode counts as 120 and is pinned at
# [120, 120], as up to 0.4.54. 0.4.55-0.4.58 skipped it ("no modes in the dump,
# left alone"), so Pixel on the Fold dropped to 1 Hz whenever the screen was
# still (session 9455098f: 27 times in 6 minutes, up to 4 s; freezes, flicker
# on touch).
cat > /data/oneos_sf_kick.sh <<'SFKICK'
# OneOS (guest_start.sh): every physical display through another mode back to its top mode, pinned there.
D=$(dumpsys SurfaceFlinger 2>/dev/null)
n=0
for id in $(dumpsys SurfaceFlinger --display-id 2>/dev/null | sed -n 's/^Display \([0-9][0-9]*\) (HWC display .*/\1/p'); do
    sel=$(echo "$D" | awk -v d="$id" '$0 == "Display " d { f = 1; next } f && /^Display / { f = 0 }
        f && /^ *activeMode=\{id=[0-9]+,/ { r = $0; sub(/.*resolution=/, "", r); sub(/,.*/, "", r); res = r }
        f && /^ *\{id=[0-9]+, hwcId=/ { m = $0; sub(/^ *\{id=/, "", m); sub(/,.*/, "", m)
            rr = $0; sub(/.*resolution=/, "", rr); sub(/,.*/, "", rr)
            v = $0; if (!sub(/.*vsyncRate=/, "", v)) v = 0; k++; id_[k] = m; res_[k] = rr; hz[k] = int(v + 0.5) }
        END { b = -1; bv = 0; bh = 0; o = -1; ov = 0
            for (i = 1; i <= k; i++) if (res_[i] == res) { c = hz[i] > 120 ? 120 : hz[i]
                if (c > bv || (c == bv && hz[i] < bh)) { bv = c; bh = hz[i]; b = id_[i] } }
            for (i = 1; i <= k; i++) if (res_[i] == res && id_[i] != b && hz[i] != bv && hz[i] >= 48 && hz[i] > ov) { ov = hz[i]; o = id_[i] }
            if (b >= 0) print b, bv, o, ov }')
    set -- $sel
    [ $# = 4 ] || { echo "display $id: no modes in the dump, left alone"; continue; }
    # Each call waits on SurfaceFlinger's main thread: never longer than 5 s.
    [ "$3" = -1 ] || { timeout 5 service call SurfaceFlinger 1035 i32 "$3" i64 "$id" f "$4" f "$4" >/dev/null 2>&1; sleep 0.4; }
    # 0.5.35 adaptive (/data/oneos_adaptive, oneos_switch.sh): the panel stays at its top mode, rendering may go down
    # to the other mode's rate on a still screen. Otherwise [top, top].
    lo=$2; [ -f /data/oneos_adaptive ] && [ "$4" -ge 48 ] && [ "$4" -lt "$2" ] && lo=$4
    r=$(timeout 5 service call SurfaceFlinger 1035 i32 "$1" i64 "$id" f "$lo" f "$2" 2>&1 | tr -s ' \n' ' ' | cut -c1-120)
    echo "display $id: through mode $3 ($4 Hz) to mode $1, pinned at $2 Hz, rendering $lo-$2: $r"
    # 0.5.56 (owner, A36 Evolution X: "60hz for a36 etc ... not locked to 120hz always", tested live 11-30): on an
    # adaptive panel, once the composer has the top mode, the pin comes off again and DisplayManager switches the
    # panel itself (the guest's Screen refresh rate settings; 60 Hz on a still screen, 120 Hz on touch and while
    # anything moves, with the framework's default at 120: OneOSDefaultRefresh.apk). SurfaceFlinger clears its
    # backdoor flag only when a backdoor call fails, so a mode id the display does not have ends it.
    # ONEOS_GUEST_DM_REFRESH=0 keeps the render-only range above.
    if [ "$lo" != "$2" ] && [ -f /data/oneos_dm_refresh ]; then
        r=$(timeout 5 service call SurfaceFlinger 1035 i32 999 i64 "$id" f "$lo" f "$2" 2>&1 | tr -s ' \n' ' ' | cut -c1-80)
        echo "display $id: pin released to DisplayManager (panel $lo-$2 Hz): $r"
    fi
    n=$((n + 1))
done
[ "$n" -gt 0 ] || echo "no physical displays listed yet"
SFKICK
chmod 644 /data/oneos_sf_kick.sh
if [ -e /system/framework/oplus-services.jar ]; then
    :
elif [ "${ONEOS_GUEST_SF_PIN:-1}" = 0 ]; then
    echo "[Pivoted Root] SF render rate left to DisplayManager (ONEOS_GUEST_SF_PIN=0)"
else
    /system/bin/sh /data/oneos_sf_kick.sh 2>&1 | sed 's/^/[Pivoted Root] SF render rate: /'
    dumpsys SurfaceFlinger 2>/dev/null | awk '/^Display [0-9]+$/ { d = $2 } /debugDisplayModeSetByBackdoor/ { print "[Pivoted Root] SF " $0 }
        d != "" && /^ *displayManagerPolicy=/ { sub(/^ */, ""); print "[Pivoted Root] SF " d " " substr($0, 1, 440); d = "" }'
fi

# OneOS: screen recording from the boot animation on, when /data/oneos_record
# exists (the stage's data/oneos_record). ColorOS's screenrecord through its own
# SurfaceFlinger and the host's Codec2 encoder; 90 s segments at half size and
# 4 Mbps (each under Telegram's 50 MB), 6 segments. A segment that fails at
# once (SurfaceFlinger not ready yet) is retried. return_to_oneui.sh stops it
# with SIGINT so the last segment is finalised.
if [ -f /data/oneos_record ]; then
    rm -f /data/oneos_rec_*.mp4 /data/oneos_rec_stop
    (
        i=1; tries=0
        # return_to_oneui.sh creates /data/oneos_rec_stop before it stops the
        # recording, so no new segment starts during the teardown.
        while [ $i -le 6 ] && [ $tries -lt 30 ] && [ ! -f /data/oneos_rec_stop ]; do
            start=$(date +%s)
            /system/bin/screenrecord --time-limit 90 --size 1128x1252 --bit-rate 4000000 "/data/oneos_rec_$i.mp4" >> /data/screenrecord.log 2>&1
            if [ $(( $(date +%s) - start )) -ge 10 ]; then i=$((i + 1)); else tries=$((tries + 1)); sleep 2; fi
        done
    ) </dev/null >/dev/null 2>&1 &
    echo "[Pivoted Root] Recording the screen to /data/oneos_rec_N.mp4"
fi

echo "[Pivoted Root] Starting guest BootAnimation..."
setprop service.bootanim.exit 0
/system/bin/bootanimation > /data/anim.log 2>&1 &
ANIM_PID=$!
echo "[Pivoted Root] BootAnimation PID: $ANIM_PID"
# 0.5.62 (A55 report, 0.5.61 ColorOS: kernel panic "BUG: workqueue lockup", BootAnimation at real-time priority
# taking 99 % of CPU0 for 40 s while the first start's odrefresh ran dex2oat on every core): the boot animation is
# turned back into an ordinary task, every thread of it, twice (it may raise new ones), so CPU0's kernel workers
# still run; odrefresh below runs at nice 10. ONEOS_GUEST_ANIM_RT=1 leaves the animation as it sets itself.
if [ "${ONEOS_GUEST_ANIM_RT:-0}" != 1 ] && command -v chrt > /dev/null 2>&1; then
    (
        for w in 2 8; do
            sleep $w
            for t in /proc/$ANIM_PID/task/*; do
                t=${t##*/}
                case "$(chrt -p "$t" 2>/dev/null)" in
                    *FIFO*|*RR*|*fifo*|*rr*) chrt -o -p 0 "$t" 2>/dev/null && echo "[Pivoted Root] BootAnimation thread $t: real-time priority taken back" ;;
                esac
            done
        done
    ) &
fi
sleep 1

# Backlight. With the host framework stopped nothing drives the panel
# brightness until the guest's system_server does, so the boot animation can
# play on a dark panel. Log both Fold panels and keep the inner one
# (panel0-backlight) lit for the first 3 minutes if it sits at 0.
# Snapdragon: panel0-backlight and panel1-backlight; Exynos: panel and panel1.
# MediaTek phones without a backlight class device (Galaxy A07, 0.4.65): the
# panel's LED, /sys/class/leds/lcd-backlight (0..max_brightness, 255 there).
BL=/sys/class/backlight/panel0-backlight; BL2=/sys/class/backlight/panel1-backlight
[ -d "$BL" ] || { BL=/sys/class/backlight/panel; BL2=/sys/class/backlight/panel1; }
LEDBL=0
[ -d "$BL" ] || [ ! -w /sys/class/leds/lcd-backlight/brightness ] || { BL=/sys/class/leds/lcd-backlight; BL2=/nonexistent; LEDBL=1; }
# 928: about 135 nits on a Fold's inner panel (max/4 was ~660 nits); 40% of a smaller range.
BLMAX=$(cat $BL/max_brightness 2>/dev/null); BLON=928
case "$BLMAX" in ''|*[!0-9]*) [ $LEDBL = 1 ] && { BLMAX=255; BLON=102; } ;; *) [ "$BLMAX" -lt 928 ] && BLON=$((BLMAX * 2 / 5)) ;; esac
# The cover panel's own bridge: the Galaxy Z Fold4 as a fold only (pull request
# #361, jinkun1998: OxygenOS 16 left the cover at one dim level). Every other
# phone passes no cover node, and its bridge is the one described below.
BL2MAX=$(cat $BL2/max_brightness 2>/dev/null)
case "$BL2MAX" in ''|*[!0-9]*) BL2MAX=$BLMAX ;; esac
BLCOVER=""
[ "${ONEOS_PROFILE:-}" = f4 ] && [ "${ONEOS_GUEST_FORM:-fold}" = fold ] && [ $LEDBL = 0 ] && [ -w "$BL2/brightness" ] && BLCOVER=$BL2
echo "[Pivoted Root] Backlight: inner=$(cat $BL/brightness 2>/dev/null) cover=$(cat $BL2/brightness 2>/dev/null)$([ $LEDBL = 1 ] && echo " (LED $BL, max ${BLMAX:-?})")"
# A Fold switched while folded has the inner panel at 0 and the cover lit:
# the cover is the one kept lit then (guest_props.sh puts the boot animation
# there too), not the inner panel nobody can see.
# Never on a flip or bar phone (ONEOS_GUEST_FORM=phone): a Z Flip5 on HyperOS
# booted with its main panel dark and the cover lit (0.4.59 report 1e8846f4).
KBL=$BL; KNAME=inner
if [ "${ONEOS_GUEST_FORM:-fold}" = fold ] && [ "$(cat $BL/brightness 2>/dev/null)" = 0 ] && [ -w "$BL2/brightness" ] && [ "$(cat $BL2/brightness 2>/dev/null || echo 0)" != 0 ]; then
    KBL=$BL2; KNAME=cover
fi
if [ -w "$KBL/brightness" ]; then
    $BB sh -c "
        i=0
        while [ \$i -lt 60 ]; do
            # ColorOS drives the panel itself once the UI activator ran.
            [ \"\$(getprop service.bootanim.exit)\" = 1 ] && break
            if [ \"\$(cat $KBL/brightness)\" = 0 ]; then
                echo $BLON > $KBL/brightness
                echo \"\$(date +%T) $KNAME backlight was 0, set to \$(cat $KBL/brightness)\"
            fi
            sleep 3; i=\$((i + 1))
        done
    " </dev/null >> /data/backlight.log 2>&1 &
fi
# The brightness bridge. Two cases, one loop (/data/oneos_bl_bridge.sh):
# 1. The LED bridge (0.4.65). On the Galaxy A07 the composer refuses every
#    brightness the guest sets ("HWCDisplay setBrightness() failed to set
#    brightness: 8"), One UI drives the LED through its lights HAL instead, and
#    ColorOS's screen stayed black after boot (0.4.62 1d1308c4: screen on,
#    backlight 0). Where the panel is that LED: always.
# 2. The panel node (0.4.81). The same refusal on every Galaxy A with a backlight
#    class device (A15, A16, A17, A24, A26, A34, A35: "useSurfaceControl=false" in
#    the guest's display dump). ColorOS and OxygenOS send the brightness to the
#    composer anyway ("force_anyway? true"), so nothing ever reached the panel:
#    the node read the same at 20, 40 and 90 s in all 12 such reports of 0.4.72 to
#    0.4.74 (A34 7e5896b0 81 of 510, A15 336e9373, A17 5G 98780abb, A24 80412f38
#    ...), the slider did nothing. Only for that pair. A system that goes through
#    Samsung's lights HAL (HyperOS, Pixel, Infinity-X: "force_anyway? false") is
#    left alone: two writers on one node would fight. A HAL that silently stops
#    reaching the panel gets taken over: the bridge watches (fail-closed) and
#    takes the node over after 15 s of a node stuck at 0 with the screen awake
#    and asking for light (HyperOS on the A15, 2026-11-15).
# The guest's brightness (cmd display get-brightness) and wakefulness (dumpsys
# power) are copied once a second. ColorOS and OxygenOS give a level, not 0..1
# (222..8191, sunlight boost to 10239: the 0.4.65 loop took that for no value and
# wrote 40% for good, A07 9e6398f5); the range is read from the display dump.
# On Samsung's panel node 255 is One UI's full slider and the rest of the range
# its sunlight boost, so the guest's normal range ends at 255 and only its own
# boost goes above. Asleep: 0 on the LED (it has no other off switch), nothing on
# a panel node; dozing: 1/20. Ends with the guest.
# The Galaxy Z Fold4 (profile f4, as a fold; 0.5.38, pull request #361) also
# gets the cover panel: the same watch on the inner node (a folded phone, cover
# lit, never counts as a dead one), and when the lights HAL drives the inner
# panel the bridge stays for the cover alone, copying the guest's brightness to
# whichever panel is in use.
# 0.5.75: the fingerprint's full brightness where the brightness bridge does not drive the panel. OneOSSehTouch's
# temporary brightness never reaches these panels, and its flag file (/data/system/oneos_fp_bright, present while the
# finger is down) had only the bridge's own loop to read it:
# - no bridge at all (Galaxy F55 ColorOS, panel0-backlight; Harsh 12-14: "only reads when screen brightness is set
#   to full", R3321 had no backlight.log);
# - a bridge that leaves the node to the system's lights HAL and ends (Galaxy S23 FE ColorOS, R3293: "inner node
#   moved on its own ... leaving it to the lights HAL"; Zeydush 12-14: fingerprint still not read).
# /data/oneos_fp_boost.sh puts the panel node at its maximum while the flag is there (a flag older than 15 s is a
# leftover), then back to the value it had unless the system wrote another one meanwhile. Started here without a
# bridge, by the bridge when it leaves the node. Only with persist.oneos.fp_bright=1 (guest_props.sh: an in-display
# sensor that is not ultrasonic, on a panel without local HBM). ONEOS_GUEST_FP_BOOST=0: off.
FPBOOST=0
rm -f /data/oneos_fp_boost.sh
if [ $LEDBL != 1 ] && [ "${ONEOS_GUEST_FP_BOOST:-1}" = 1 ] && [ -w "$BL/brightness" ] &&
   [ -n "$(head -n 1 /sys/class/fingerprint/fingerprint/position 2>/dev/null)" ] &&
   case "$BLMAX" in ''|*[!0-9]*) false ;; *) [ "$BLMAX" -gt 0 ] ;; esac; then
    FPBOOST=1
    cat > /data/oneos_fp_boost.sh <<'FPBEOF'
BL=$1; MAX=$2; F=/data/system/oneos_fp_bright
i=0; while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
[ "$(getprop persist.oneos.fp_bright)" = 1 ] || { echo "$(date +%T) fingerprint boost: persist.oneos.fp_bright is not 1, not started"; exit 0; }
echo "$(date +%T) fingerprint boost: $BL to $MAX while the finger is down"
saved=""
while :; do
    if [ -f $F ] && [ $(( $(date +%s) - $(stat -c %Y $F 2>/dev/null || echo 0) )) -le 15 ]; then
        if [ -z "$saved" ]; then
            saved=$(cat $BL/brightness 2>/dev/null)
            case "$saved" in ""|*[!0-9]*) saved=$MAX ;; esac
            echo $MAX > $BL/brightness && echo "$(date +%T) finger down: $saved -> $MAX"
        elif [ "$(cat $BL/brightness 2>/dev/null)" != "$MAX" ]; then
            # 0.5.77: the system's brightness wrote its level back while the finger was down (S23 FE 0.5.76,
            # Zeydush 144408: "rises but not to full", read only at a manual 100 %): kept at max until the up.
            echo $MAX > $BL/brightness
        fi
    elif [ -n "$saved" ]; then
        [ "$(cat $BL/brightness 2>/dev/null)" = "$MAX" ] && echo $saved > $BL/brightness
        echo "$(date +%T) finger up: $saved"; saved=""
    fi
    sleep 0.2
done
FPBEOF
fi
# ONEOS_GUEST_LED_BRIDGE=0 / ONEOS_GUEST_BL_BRIDGE=0: off.
BRIDGE=0
case "${ONEOS_GUEST_BL_BRIDGE:-1}" in force) BLFORCE=1 ;; *) BLFORCE=0 ;; esac
if [ $LEDBL = 1 ]; then [ "${ONEOS_GUEST_LED_BRIDGE:-1}" = 1 ] && BRIDGE=1
elif [ "${ONEOS_GUEST_BL_BRIDGE:-1}" != 0 ] && [ -w "$BL/brightness" ]; then
    if [ "$BL" = /sys/class/backlight/panel ] || [ -n "$BLCOVER" ]; then
        case "$BLMAX" in ''|*[!0-9]*) ;; *) BRIDGE=1 ;; esac
    fi
fi
# The Galaxy Tab S9 FE only (pull request #371, its Himax TDDI panel): the bridge polls the panel's dpms node and
# runs at 0.2 s; every other phone keeps the 1 s loop.
BLFAST=0
case "${ONEOS_PROFILE:-}:$(getprop ro.product.model)" in tab-s9-fe:*|tab-s9-fe-5g:*|*:SM-X51*) BLFAST=1 ;; esac
# 0.5.79 test 9: the lowest awake level where the bridge owns the panel. The Galaxy A16 4G's panel is black at 1
# (R3168: the slider's lowest step went black), so there it is the doze level (max/20 + 1 of the slider's range), lit
# by design. Every other phone keeps 1. ONEOS_GUEST_BL_FLOOR=<n>: that floor on any phone.
BLFLOOR=${ONEOS_GUEST_BL_FLOOR:-}
case "$BLFLOOR" in ''|*[!0-9]*) BLFLOOR=1; case "$(getprop ro.product.model)" in SM-A165*) BLFLOOR=auto ;; esac ;; esac
if [ $BRIDGE = 1 ]; then
    cat > /data/oneos_bl_bridge.sh <<'BLEOF'
BL=$1; MAX=$2; ON=$3; LED=$4; BL2=$5; MAX2=$6; FAST=${7:-0}; FLOOR=${8:-1}
# DUAL: a cover panel node passed (the Galaxy Z Fold4 only, see guest_start.sh).
DUAL=0; [ -n "$BL2" ] && [ -w "$BL2/brightness" ] && DUAL=1
case "${ONEOS_GUEST_BL_BRIDGE:-1}" in force) BLFORCE=1 ;; *) BLFORCE=0 ;; esac
i=0
while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
D=""; n=0
while [ $n -lt 10 ]; do
    D=$(timeout 15 dumpsys display 2>/dev/null | sed -n \
        -e 's/.*\(useSurfaceControl=[a-z]* (force_anyway? [a-z]*)\).*/\1/p' \
        -e 's/^ *\(mScreenBrightnessRangeMinimum=[0-9.]*\).*/\1/p' \
        -e 's/^ *\(mScreenBrightnessRangeMaximum=[0-9.]*\).*/\1/p' \
        -e 's/^ *\(mScreenBrightnessNormalMaximum=[0-9.]*\).*/\1/p')
    case "$D" in *useSurfaceControl=*) break ;; esac
    n=$((n + 1)); sleep 3
done
usc=$(echo "$D" | sed -n 's/^useSurfaceControl=\([a-z]*\) .*/\1/p' | head -n 1)
# For the next prepare (guest_prepare.sh BL_LIGHTS): whether this phone's composer takes the brightness.
case "$usc" in true|false) echo "$usc" > /data/oneos_bl_usc 2>/dev/null ;; esac
force=$(echo "$D" | sed -n 's/^useSurfaceControl=[a-z]* (force_anyway? \([a-z]*\))$/\1/p' | head -n 1)
lo=$(echo "$D" | sed -n 's/^mScreenBrightnessRangeMinimum=//p' | head -n 1)
hi=$(echo "$D" | sed -n 's/^mScreenBrightnessRangeMaximum=//p' | head -n 1)
nm=$(echo "$D" | sed -n 's/^mScreenBrightnessNormalMaximum=//p' | head -n 1)
TAKE_BL=1
if [ "$LED" != 1 ] && [ "${BLFORCE:-0}" = 1 ]; then
    # ONEOS_GUEST_BL_BRIDGE=force skips the watch entirely: for a stage whose
    # HAL thrashes the node instead of sticking at 0 (HyperOS on the A15,
    # 2026-11-15: the node jumped 90..469 with the slider at minimum, and a
    # direct write was over-written within seconds), the bridge restores the
    # proportional value every second — one writer wins by out-writing.
    echo "$(date +%T) brightness bridge: forced by ONEOS_GUEST_BL_BRIDGE=force (the HAL thrashes the node; restoring every second)"
elif [ "$LED" != 1 ] && { [ "$usc" != false ] || [ "$force" != true ]; }; then
    # A lights-HAL system is normally left alone: two writers on one node would
    # fight. But a HAL can silently stop reaching the panel: HyperOS on the A15
    # (2026-11-15) read the node at 0 of 483 while the panel glowed at the
    # host's last level, and the slider moved the setting without moving the
    # panel. Watch, fail-closed: take the node over only when it sits at 0 for
    # 15 s in a row while the screen is awake and asks for light (a real
    # minimum is a wish, not a dead HAL), and give up after 600 s if the node
    # moves on its own. Healthy systems never see the takeover.
    # 0.5.34: or when the HAL refuses the guest's brightness outright. HyperOS on the Galaxy A16 4G (report
    # f036b5fa, "brightness not fixed"): Samsung's lights HAL answered every MiuiLightsService.setBrightness
    # with UnsupportedOperationException ("Failed issuing setLightState", 50 times), the node stayed at the
    # host's last level (not 0), and after 600 s the watch gave the panel to a HAL that never wrote it.
    # Three such refusals take the node over too.
    echo "$(date +%T) brightness bridge: watching $BL (useSurfaceControl=${usc:-not read}, force_anyway=${force:-not read}; takes over after 15 s of a dead node or 3 refusals of the lights HAL)"
    rm -f /data/oneos_bl_refused
    ( timeout 600 logcat -v brief -T 1 -s LightsService:E 2>/dev/null | grep --line-buffered -F "Failed issuing setLightState" | head -n 3 > /data/oneos_bl_refused ) &
    RMON=$!
    # 0.5.79 test 9: a move of the node counts only when it follows the guest's brightness. On the Galaxy A16 4G
    # ColorOS (end3r R3815, 4 sessions; itzse7s 152272: "fine, then after One UI and back stuck at the lowest") the
    # node moved once at the unlock, the watch left it to a lights HAL that never wrote it again, and the slider was
    # dead for the session (A34 R3753 the same). Now the brightness is read every second too: the node moving within
    # 3 s of a change of it is a live HAL (left to it), the node standing still through 2 such changes while awake
    # is a dead one (taken over). A move with no change of the brightness (unlock, screen on) is only noted.
    n=0; i=0; b_seen=""; moved=0; ign=0; fref=""; fpend=""; cpend=""; ipend=0
    while [ $i -lt 600 ]; do
        i=$((i + 1)); sleep 1
        if [ "$(wc -l < /data/oneos_bl_refused 2>/dev/null)" -ge 3 ] 2>/dev/null; then n=15; refused=1; break; fi
        cb=$(cat $BL/brightness 2>/dev/null)
        fx=$(timeout 3 cmd display get-brightness 0 2>/dev/null | head -n 1 | awk '{
            for (i = 1; i <= NF; i++) if ($i ~ /^[0-9]*[.]?[0-9]+(E-?[0-9]+)?$/) { print $i + 0; exit } }')
        case "$cb" in ''|*[!0-9]*) ;; *)
            if [ -n "$fpend" ]; then
                if [ "$cb" != "$cpend" ]; then
                    n=0; moved=1; break
                elif [ $((i - ipend)) -ge 3 ]; then
                    fpend=""
                    if [ "$cb" != 0 ] && timeout 3 dumpsys power 2>/dev/null | grep -q '^ *mWakefulness=Awake'; then
                        ign=$((ign + 1))
                        echo "$(date +%T) brightness bridge: the brightness changed to $fx and the node stayed at $cb ($ign)"
                        [ $ign -ge 2 ] && { n=15; ignored=1; break; }
                    fi
                fi
            # The brightness read here is a fraction (0..1) even where the range is in levels (ColorOS 222..10239,
            # end3r R3822 on test 9: no change was ever seen and the watch left the node after 600 s again).
            elif [ -n "$fx" ] && [ -n "$fref" ] && [ "$cb" != 0 ] &&
                 awk -v a="$fx" -v b="$fref" -v lo="${lo:-0}" -v hi="${hi:-1}" 'BEGIN {
                     d = a - b; if (d < 0) d = -d; r = (a <= 1 && b <= 1) ? 1 : hi - lo; exit !(d > 0.03 * r) }'; then
                fpend=$fx; cpend=$cb; ipend=$i
            fi ;;
        esac
        [ -z "$fpend" ] && [ -n "$fx" ] && fref=$fx
        case "$cb" in
            ''|*[!0-9]*) n=0; continue ;;
            0) ;;
            *)
                [ -z "$b_seen" ] && b_seen=$cb
                [ "$cb" != "$b_seen" ] && { [ $moved = 0 ] && echo "$(date +%T) brightness bridge: node $b_seen -> $cb with no change of the brightness; watching on"; moved=2; b_seen=$cb; }
                n=0; continue
                ;;
        esac
        # Folded (the cover lit): the inner panel is meant to be dark.
        [ "$DUAL" = 1 ] && [ "$(cat $BL2/brightness 2>/dev/null || echo 0)" != 0 ] && { n=0; continue; }
        # Proximity screen-off during voice/VoIP calls keeps mWakefulness=Awake with Display Power state=OFF
        # and mProximityPositive=true (exteraGram call bug: 15 s at the ear falsely triggered takeover).
        ps=$(timeout 3 dumpsys power 2>/dev/null | sed -n \
            -e 's/^ *mWakefulness=\([A-Za-z][A-Za-z]*\).*/W=\1/p' \
            -e 's/^ *Display Power: state=\([A-Z_]*\).*/S=\1/p' \
            -e 's/^ *mProximityPositive=\([a-z]*\).*/P=\1/p' | tr '\n' ' ')
        case " $ps " in
            *" W=Awake "*) ;;
            *) n=0; continue ;;
        esac
        case " $ps " in
            *" P=true "*|*" S=OFF "*|*" S=DOZE"*) n=0; continue ;;
        esac
        f=$(timeout 3 cmd display get-brightness 0 2>/dev/null | head -n 1)
        light=$(echo "$f" | awk -v lo="${lo:-0}" -v hi="${hi:-1}" '{
            for (i = 1; i <= NF; i++) if ($i ~ /^[0-9]*[.]?[0-9]+(E-?[0-9]+)?$/) {
                x = $i + 0; print ((x <= 1 && hi + 0 > 1) ? (x > 0.05) : (x > lo + 0.05 * (hi - lo))) ? 1 : 0; exit } }')
        [ "$light" = 1 ] && n=$((n + 1)) || n=0
        [ $n -ge 15 ] && break
    done
    kill $RMON 2>/dev/null
    if [ $n -lt 15 ]; then
        echo "$(date +%T) brightness bridge: inner node moved on its own after $i s (moved=$moved); leaving it to the lights HAL"
        TAKE_BL=0
        # 0.5.75: the fingerprint boost goes on where the bridge leaves the node (S23 FE ColorOS, R3293).
        [ "$DUAL" = 1 ] || { [ -s /data/oneos_fp_boost.sh ] && exec /system/bin/sh /data/oneos_fp_boost.sh "$BL" "$MAX"; exit 0; }
    else
        if [ "${refused:-0}" = 1 ]; then
            echo "$(date +%T) brightness bridge: the lights HAL refuses the guest's brightness (3x Failed issuing setLightState after $i s); taking the node over"
        elif [ "${ignored:-0}" = 1 ]; then
            echo "$(date +%T) brightness bridge: the node did not follow 2 changes of the brightness after $i s; taking the node over"
        else
            echo "$(date +%T) brightness bridge: the lights HAL does not reach the panel (node 0, awake and asking for light for 15 s); taking the node over"
        fi
        TAKE_BL=1
    fi
fi
# A level scale when the range ends above 1 (ColorOS, OxygenOS); else 0..1.
SCALE=$(echo "${lo:-x} ${hi:-x} ${nm:-x}" | awk '{ t = $3; if (t !~ /^[0-9.]+$/) t = $2
    if ($1 ~ /^[0-9.]+$/ && $2 ~ /^[0-9.]+$/ && $2 + 0 > 1 && t + 0 > $1 + 0 && $2 + 0 >= t + 0) print "level"; else print "unit" }')
case "$nm" in ''|*[!0-9.]*) nm=$hi ;; esac
NORM=$MAX
if [ "$LED" != 1 ]; then
    if [ "$MAX" -ge 2550 ]; then NORM=2550
    elif [ "$MAX" -gt 255 ]; then NORM=255
    fi
fi
NORM2=$MAX2
case "$NORM2" in ''|*[!0-9]*) NORM2=$NORM ;; *) if [ "$NORM2" -ge 2550 ]; then NORM2=2550; elif [ "$NORM2" -gt 255 ]; then NORM2=255; fi ;; esac
echo "$(date +%T) brightness bridge: inner $BL (max $MAX, slider $NORM, take $TAKE_BL); cover ${BL2:-none} (max ${MAX2:-?}, slider $NORM2); scale $SCALE ${lo:-?}..${nm:-?}..${hi:-?}; useSurfaceControl=${usc:-not read}, force_anyway=${force:-not read}"
DPMS=""; SLP=1
[ "$FAST" = 1 ] && { DPMS=/sys/class/drm/card0-DSI-1/dpms; SLP=0.2; }
last=""; last2=""; pw=""; pdp=""; tick=5
prev_folded=0
# 0.5.71: the fingerprint's full brightness. OneOSSehTouch asks for it with a temporary brightness, which the
# brightness setting read below never shows, so where this bridge owns the panel the screen stayed dark under the
# finger and every optical capture was too poor (Galaxy A34 ColorOS, R2934). It also writes
# /data/system/oneos_fp_bright while the finger holds the screen bright: the panel goes to its maximum at once and
# stays there until the file is gone. A file older than 15 s is a leftover (system_server died with a finger down).
FPF=/data/system/oneos_fp_bright; fpb=0
fp() {
    if [ -f $FPF ]; then
        age=$(( $(date +%s) - $(stat -c %Y $FPF 2>/dev/null || date +%s) ))
        if [ $age -le 15 ]; then
            if [ "$fpb" != 1 ]; then
                echo $MAX > $BL/brightness 2>/dev/null && echo "$(date +%T) inner fingerprint: $MAX"
                fpb=1; last=$MAX
            fi
            return 0
        fi
        rm -f $FPF
    fi
    [ "$fpb" = 1 ] && { fpb=0; last=""; }
    return 1
}
if [ "$DUAL" = 1 ]; then
    [ "$(cat $BL/brightness 2>/dev/null)" = 0 ] && [ "$(cat $BL2/brightness 2>/dev/null || echo 0)" != 0 ] && prev_folded=1
fi
while :; do
    if [ "$TAKE_BL" = 1 ] && [ "$DUAL" != 1 ] && fp; then sleep 0.2; continue; fi
    dp=""; [ -r "$DPMS" ] && read -r dp < "$DPMS" 2>/dev/null
    if [ "$dp" != "$pdp" ]; then
        pdp=$dp; last=""; tick=5
    fi
    if [ "$FAST" = 1 ] && [ $tick -lt 5 ]; then
        tick=$((tick + 1)); sleep 0.2; continue
    fi
    tick=0
    ps_loop=$(timeout 3 dumpsys power 2>/dev/null | sed -n \
        -e 's/^ *mWakefulness=\([A-Za-z][A-Za-z]*\).*/W=\1/p' \
        -e 's/^ *Display Power: state=\([A-Z_]*\).*/S=\1/p' \
        -e 's/^ *mProximityPositive=\([a-z]*\).*/P=\1/p' | tr '\n' ' ')
    # The first W= only, letters only: Android 17's dump also has an unindented 'mWakefulness=3' (a number), and the
    # greedy '.*W=' took that one: w was empty in every state and the bridge never wrote the panel (Galaxy A34 on
    # ColorOS 17 for One UI 9, slider dead, R3007/R2934; reproduced in the A36's ColorOS 12-12).
    w=$(echo " $ps_loop" | sed -n 's/^[^W]* W=\([A-Za-z][A-Za-z]*\).*/\1/p')
    case " $ps_loop " in *" W=Awake "*) case " $ps_loop " in *" P=true "*|*" S=OFF "*) w=ProximityOff ;; esac ;; esac
    [ "$w" = "$pw" ] || { last=""; last2=""; }
    pw=$w
    is_folded=0
    if [ "$DUAL" = 1 ]; then
        d2=""
        [ -r /sys/class/drm/card0-DSI-2/dpms ] && read -r d2 < /sys/class/drm/card0-DSI-2/dpms
        d1=""
        [ -r /sys/class/drm/card0-DSI-1/dpms ] && read -r d1 < /sys/class/drm/card0-DSI-1/dpms
        case "$d2" in
            On|on) is_folded=1 ;;
            Off|off)
                case "$d1" in
                    On|on) is_folded=0 ;;
                    *)
                        if [ -r /data/oneos_dt2w_lid ]; then
                            read -r lid < /data/oneos_dt2w_lid
                            [ "$lid" = 1 ] && is_folded=1
                        elif [ -r /sys/class/sec/tsp2/enabled ]; then
                            read -r t2 < /sys/class/sec/tsp2/enabled
                            [ "$t2" = 1 ] && is_folded=1
                        else
                            is_folded=$prev_folded
                        fi
                        ;;
                esac
                ;;
            *)
                if [ -r /data/oneos_dt2w_lid ]; then
                    read -r lid < /data/oneos_dt2w_lid
                    [ "$lid" = 1 ] && is_folded=1
                elif [ -r /sys/class/sec/tsp2/enabled ]; then
                    read -r t2 < /sys/class/sec/tsp2/enabled
                    [ "$t2" = 1 ] && is_folded=1
                else
                    is_folded=$prev_folded
                fi
                ;;
        esac
        prev_folded=$is_folded
    fi
    case "$w" in
        Asleep)
            if [ "$LED" = 1 ] || [ "$dp" = Off ]; then v=0; else v=""; fi
            v2=0
            ;;
        Dozing)
            v=$((NORM / 20 + 1))
            v2=$((NORM2 / 20 + 1))
            ;;
        Awake)
            if [ "$is_folded" = 1 ] && [ "$DUAL" = 1 ]; then
                f2=$(timeout 3 cmd display get-brightness 1 2>/dev/null | head -n 1)
                case "$f2" in
                    ''|*'-1'*|*[!0-9.eE+-]*)
                        f2=$(timeout 3 cmd display get-brightness 0 2>/dev/null | head -n 1)
                        ;;
                esac
                case "$f2" in
                    ''|*'-1'*|*[!0-9.eE+-]*)
                        # The setting is 0..255, or a level already where it is larger;
                        # on a level scale 0..255 becomes the guest's own lo..normal range
                        # (as a fraction it read as below lo there: the cover stuck at 1).
                        sb=$(settings get system screen_brightness 2>/dev/null)
                        case "$sb" in
                            ''|*[!0-9]*) ;;
                            *) f2=$(awk -v s="$sb" -v sc="$SCALE" -v lo="$lo" -v nm="$nm" 'BEGIN {
                                   if (sc != "level") printf "%.4f", s / 255.0
                                   else if (s > 255) print s
                                   else printf "%.4f", lo + s / 255.0 * (nm - lo) }') ;;
                        esac
                        ;;
                esac
                v2=$(echo "$f2" | awk -v m="$MAX2" -v n="$NORM2" -v lo="$lo" -v nm="$nm" -v hi="$hi" -v s="$SCALE" '
                    {
                        x = -1
                        for (i = 1; i <= NF; i++) if ($i ~ /^[0-9]*[.]?[0-9]+(E-?[0-9]+)?$/) { x = $i + 0; break }
                        if (x <= 0) exit
                        if (s == "level") {
                            if (lo + 0 > 1 && x <= 1) { y = x * n }
                            else if (x <= nm) { p = (x - lo) / (nm - lo); if (p < 0) p = 0; y = 1 + p * (n - 1) }
                            else { p = (hi > nm) ? (x - nm) / (hi - nm) : 1; if (p > 1) p = 1; y = n + p * (m - n) }
                        } else {
                            if (x > 1) exit
                            y = x * n
                        }
                        y = int(y + 0.5); if (y < 1) y = 1; if (y > m) y = m; print y; exit
                    }')
                v=0
            else
                v2=0
                f=$(timeout 3 cmd display get-brightness 0 2>/dev/null | head -n 1)
                v=$(echo "$f" | awk -v m="$MAX" -v n="$NORM" -v lo="$lo" -v nm="$nm" -v hi="$hi" -v s="$SCALE" '
                    {
                        x = -1
                        for (i = 1; i <= NF; i++) if ($i ~ /^[0-9]*[.]?[0-9]+(E-?[0-9]+)?$/) { x = $i + 0; break }
                        if (x <= 0) exit
                        if (s == "level") {
                            if (lo + 0 > 1 && x <= 1) { y = x * n }
                            else if (x <= nm) { p = (x - lo) / (nm - lo); if (p < 0) p = 0; y = 1 + p * (n - 1) }
                            else { p = (hi > nm) ? (x - nm) / (hi - nm) : 1; if (p > 1) p = 1; y = n + p * (m - n) }
                        } else {
                            if (x > 1) exit
                            y = x * n
                        }
                        y = int(y + 0.5); if (y < 1) y = 1; if (y > m) y = m; print y; exit
                    }')
                if [ -z "$v" ] && [ "$LED" = 1 ]; then v=$ON; fi
                [ "$FLOOR" = auto ] && FLOOR=$((NORM / 20 + 1))
                case "$v" in ''|*[!0-9]*) ;; *) [ "$LED" != 1 ] && [ "$v" -lt "$FLOOR" ] && v=$FLOOR ;; esac
            fi
            ;;
        *) v=""; v2="" ;;
    esac
    if [ "$is_folded" = 1 ] && [ "$DUAL" = 1 ]; then
        if [ "$last" != 0 ] && [ "$TAKE_BL" = 1 ]; then
            echo 0 > $BL/brightness 2>/dev/null
            last=0
        fi
    elif [ "$TAKE_BL" = 1 ] && [ -n "$v" ] && [ "$v" != "$last" ]; then
        echo $v > $BL/brightness && echo "$(date +%T) inner $w: $v"
        last=$v
    fi
    if [ "$DUAL" = 1 ]; then
        if [ -n "$v2" ] && [ "$v2" != "$last2" ]; then
            echo $v2 > $BL2/brightness && echo "$(date +%T) cover $w: $v2"
            last2=$v2
        fi
    fi
    if [ "$TAKE_BL" = 1 ] && [ "$DUAL" != 1 ] && [ "$SLP" = 1 ]; then
        k=0; while [ $k -lt 5 ] && [ ! -f $FPF ]; do sleep 0.2; k=$((k + 1)); done
    else
        sleep $SLP
    fi
done
BLEOF
    $BB sh /data/oneos_bl_bridge.sh "$BL" "$BLMAX" "$BLON" "$LEDBL" "$BLCOVER" "$BL2MAX" "$BLFAST" "$BLFLOOR" </dev/null >> /data/backlight.log 2>&1 &
    if [ $LEDBL = 1 ]; then echo "[Pivoted Root] Backlight: LED bridge started for $BL"
    elif [ -n "$BLCOVER" ]; then echo "[Pivoted Root] Backlight: dual-panel brightness bridge started for inner $BL and cover $BL2; see backlight.log"
    else echo "[Pivoted Root] Backlight: brightness bridge started for $BL (it runs only if the composer refuses brightness and the system does not use the lights HAL; see backlight.log)"; fi
fi
if [ $FPBOOST = 1 ] && [ $BRIDGE = 0 ]; then
    $BB sh /data/oneos_fp_boost.sh "$BL" "$BLMAX" </dev/null >> /data/backlight.log 2>&1 &
    echo "[Pivoted Root] Backlight: fingerprint boost watcher for $BL (max $BLMAX; see backlight.log)"
elif [ $FPBOOST = 1 ]; then
    echo "[Pivoted Root] Backlight: fingerprint boost by the brightness bridge for $BL (its own loop, or this watcher if it leaves the node)"
fi

# aconfig flag storage. init/aconfigd normally build /metadata/aconfig from
# every partition's and APEX's etc/{package.map,flag.map,flag.val,flag.info};
# the container had none, so flag lookups failed ("failed to open
# /metadata/aconfig/maps/system.package.map") and AdvancedProtectionService
# took system_server down on "Invalid feature flag". Lay out the guest's own
# files the same way on a tmpfs in this namespace.
AC=/metadata/aconfig
if $BB mount -t tmpfs -o mode=755 tmpfs /metadata 2>/dev/null; then
    mkdir -p $AC/maps $AC/boot $AC/flags
    n=0
    add_flags() {
        [ -f "$2/package.map" ] && [ -f "$2/flag.map" ] && [ -f "$2/flag.val" ] || return 0
        cp "$2/package.map" "$AC/maps/$1.package.map"
        cp "$2/flag.map" "$AC/maps/$1.flag.map"
        cp "$2/flag.val" "$AC/boot/$1.val"
        [ -f "$2/flag.info" ] && cp "$2/flag.info" "$AC/boot/$1.info"
        n=$((n + 1))
    }
    add_flags system /system/etc/aconfig
    add_flags system_ext /system_ext/etc/aconfig
    add_flags product /product/etc/aconfig
    add_flags vendor /vendor/etc/aconfig
    for a in /apex/*; do
        case "$a" in *@*) continue ;; esac
        add_flags "$(basename "$a")" "$a/etc"
    done
    chown -R 1000:1000 /metadata/aconfig
    chmod 775 $AC $AC/maps $AC/boot; chmod 770 $AC/flags; chmod 644 $AC/maps/* $AC/boot/* 2>/dev/null
    echo "[Pivoted Root] aconfig storage for $n containers on /metadata"
else
    echo "[Pivoted Root] WARNING: could not mount /metadata for aconfig storage"
fi
# (Built only after surfaceflinger and the boot animation started: with the
# guest's flag values surfaceflinger used composer features Samsung's composer
# rejects, executeCommands BAD_VALUE / presentOrValidate NO_RESOURCES on every
# frame, a black panel. Without flag storage it runs on defaults, which worked.)

# OneOS: the guest framework must get THIS vold, never One UI's (which holds the
# phone's real storage). Up to run 43 both registered "vold" in the shared
# servicemanager, the guest's last. Run 44: with vold_patched bound
# (guest_prepare.sh then writes gvld to /data/oneos_vold_name) the guest vold
# registers "gvld" and neither "vold" nor android.system.vold.IVold/default,
# and the guest framework looks up "gvld" (services.jar, service.incremental.so;
# docs/inplace-return.md). One UI's vold cannot be restarted (init.rc:
# reboot_on_failure), so returning to One UI without a reboot needs both names
# to stay its own all session. "gvld" has no service_contexts entry:
# servicemanager labels it default_android_service, which only this permissive
# session (oneos_switch.sh: setenforce 0) lets the guest add and find. Images
# without vold_patched (ColorOS) keep the guest vold on "vold", as up to run 43.

# The pid servicemanager has for a name, or nothing: only an all-digit line
# counts ("Can't find service: ..." is not a pid).
svc_pid() {
    o=$(timeout 5 dumpsys --pid "$1" 2>/dev/null | head -n 1)
    case "$o" in ''|*[!0-9]*) ;; *) echo "$o" ;; esac
}
# Why One UI's vold no longer has its names, or nothing: "vold" is the pid init
# started it as, and android.system.vold.IVold/default, when registered, too.
host_vold_lost() {
    hv=$(svc_pid vold)
    if [ -z "$HOST_VOLD" ] || [ "$hv" != "$HOST_VOLD" ]; then
        echo "servicemanager's vold is pid '$hv', not One UI's vold '$HOST_VOLD' (init.svc_debug_pid.vold)"
    elif [ "$(getprop init.svc_debug_pid.vold)" != "$HOST_VOLD" ]; then
        echo "One UI's vold is pid '$(getprop init.svc_debug_pid.vold)' now, was $HOST_VOLD"
    elif service check android.system.vold.IVold/default 2>/dev/null | grep -q ': found'; then
        hv=$(svc_pid android.system.vold.IVold/default)
        [ "$hv" = "$HOST_VOLD" ] || echo "android.system.vold.IVold/default is pid '$hv', not One UI's vold $HOST_VOLD"
    fi
}
# For the log: android.system.vold.IVold/default's pid, if registered.
vdef() { hv=$(svc_pid android.system.vold.IVold/default); echo "${hv:-not registered}"; }
VOLD_NAME=vold
if [ "$(cat /data/oneos_vold_name 2>/dev/null)" = gvld ]; then
    VOLD_NAME=gvld
    HOST_VOLD=$(getprop init.svc_debug_pid.vold)
    why=$(host_vold_lost)
    # Bound by guest_prepare.sh, which checked them against guards.txt. And the
    # services.jar: one that still looked up "vold" would hand the guest
    # StorageManagerService One UI's vold (connectVold, then IVold.reset()).
    # Its patched dex is stored, not deflated (make-overlays.sh: zip -0). On
    # ColorOS also oplus-services.jar (OplusStorageManagerFeature.connectVold),
    # HyperOS miui-services.jar (ExtendMImpl, AppCacheOptimizer).
    for f in /system/bin/vold /system/lib64/service.incremental.so /system/framework/services.jar \
             $([ -f /system/framework/oplus-services.jar ] && echo /system/framework/oplus-services.jar) \
             $([ -f /system/system_ext/framework/miui-services.jar ] && echo /system/system_ext/framework/miui-services.jar); do
        $BB grep -q gvld "$f" || why="$f is not the gvld build"
    done
    [ "$(cat /sys/fs/selinux/enforce 2>/dev/null)" = 1 ] && why="SELinux is enforcing: servicemanager refuses gvld (default_android_service)"
    # RecoverySystem.rebootPromptAndWipeUserData (framework.jar) asks
    # checkService("vold"), One UI's vold now, for needsCheckpoint/abortChanges.
    # services.jar no longer calls it (patches/guest_storage_guards.py,
    # guest_own_vold.py); RescueParty's factory reset (crashrecovery APEX) does,
    # only when RescueParty is on: isDisabled() is false with
    # persist.sys.enable_rescue, true with persist.sys.disable_rescue
    # (oneos_switch.sh [1/6]).
    case "$(getprop persist.sys.disable_rescue)" in true|1|y|yes|on) ;; *) why="persist.sys.disable_rescue is not true (RescueParty would reach One UI's vold)" ;; esac
    case "$(getprop persist.sys.enable_rescue)" in true|1|y|yes|on) why="persist.sys.enable_rescue is set (RescueParty would reach One UI's vold)" ;; esac
    if [ -n "$why" ]; then
        echo "[Pivoted Root] FATAL: $why. Not starting the guest."
        exit 1
    fi
    echo "[Pivoted Root] One UI's vold: pid $HOST_VOLD, android.system.vold.IVold/default: $(vdef); SELinux $(getenforce 2>/dev/null); the guest's will register gvld"
fi
echo "[Pivoted Root] Starting guest Vold..."
# The four SELinux contexts every vold since 3.0 takes, and any further
# --*_context= flag this image's own vold.rc passes: a build that needs one and
# does not get it dies in main() before it registers anything. Nothing OS 5.0
# adds --fuseblk_fs_context=u:r:nt_ntfs_3g:s0 for its NTFS-3G helper, and
# aborted on "Check failed: sFuseblkFsContext != nullptr" (main.cpp:195)
# without it; the Pixel's Android 17 vold has no such flag. Taking them from
# the image's vold.rc keeps the next vendor's addition working too. The
# context only has to parse here: it is used when a fuseblk volume is mounted,
# which a session never does, and One UI's policy has no nt_ntfs_3g.
VOLD_RC=""
for f in /system/etc/init/vold.rc /etc/init/vold.rc; do
    [ -f "$f" ] && { VOLD_RC=$f; break; }
done
VOLD_EXTRA=""
if [ -n "$VOLD_RC" ]; then
    VOLD_EXTRA=$(awk '
        /^service vold / { inv = 1 }
        inv {
            for (i = 1; i <= NF; i++)
                if ($i ~ /^--[a-z_]+_context=/ && $i !~ /^--(blkid|blkid_untrusted|fsck|fsck_untrusted)_context=/)
                    printf "%s ", $i
            if ($0 !~ /\\$/) inv = 0
        }' "$VOLD_RC")
fi
[ -z "$VOLD_EXTRA" ] || echo "[Pivoted Root] Guest vold flags from ${VOLD_RC}: $VOLD_EXTRA"
# shellcheck disable=SC2086
/system/bin/vold --blkid_context=u:r:blkid:s0 --blkid_untrusted_context=u:r:blkid_untrusted:s0 --fsck_context=u:r:fsck:s0 --fsck_untrusted_context=u:r:fsck_untrusted:s0 $VOLD_EXTRA > /data/vold.log 2>&1 &
VOLD_PID=$!
echo "[Pivoted Root] Vold PID: $VOLD_PID"
# Shared folders (held above): once the guest's vold has bound its /data/media
# to /mnt/pass_through/0/emulated (the storage its MediaProvider serves apps
# from; /mnt is shared in this namespace, so the binds there reach the app
# namespaces as slaves), each held folder goes over the guest's own at both
# places; the guest's files in those folders stay underneath, untouched.
# Then a rescan of the volume so the gallery lists them. Log: /data/oneos_share.log.
if [ -n "$SHARE_HELD" ]; then
    (
        PT=/mnt/pass_through/0/emulated
        n=0
        until awk -v m="$PT" '$5 == m {f = 1} END {exit !f}' /proc/self/mountinfo && [ -d "$PT/0" ]; do
            n=$((n + 1)); [ $n -ge 300 ] && { echo "$(date +%T) the guest's storage ($PT) never came up; nothing shared"; exit 0; }
            sleep 1
        done
        done_=""
        for d in $SHARE_HELD; do
            ok=1
            for t in "$PT/0/$d" "/data/media/0/$d"; do
                [ -L "$t" ] && { ok=0; break; }
                mkdir -p "$t" && chown 1023:1023 "$t" 2>/dev/null
                $BB mount --bind "$SHARE_HOLD/$d" "$t" || { ok=0; break; }
            done
            [ $ok = 1 ] && done_="$done_ $d"
        done
        echo "$(date +%T) shared from One UI after ${n}s:${done_:- none}"
        $BB umount -l "$SHARE_HOLD" 2>/dev/null
        n=0
        while [ "$(getprop sys.boot_completed)" != 1 ] && [ $n -lt 600 ]; do sleep 2; n=$((n + 2)); done
        sleep 20
        /system/bin/content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1 &&
            echo "$(date +%T) media rescan asked" || echo "$(date +%T) media rescan refused; the gallery lists them at its next scan"
    ) </dev/null >> /data/oneos_share.log 2>&1 &
fi
n=0
while [ $n -lt 50 ]; do
    [ "$(svc_pid $VOLD_NAME)" = "$VOLD_PID" ] && break
    n=$((n + 1)); sleep 0.2
done
if [ "$(svc_pid $VOLD_NAME)" != "$VOLD_PID" ]; then
    echo "[Pivoted Root] FATAL: servicemanager's $VOLD_NAME is pid '$(dumpsys --pid $VOLD_NAME 2>&1 | head -n 1)', not the guest's $VOLD_PID. Not starting the guest."
    exit 1
fi
echo "[Pivoted Root] servicemanager's $VOLD_NAME is the guest's ($VOLD_PID)"
# And One UI's vold kept both its names. Again right before zygote: the guest
# vold's vendor name would come a moment after gvld.
if [ "$VOLD_NAME" = gvld ]; then
    why=$(host_vold_lost)
    if [ -n "$why" ]; then
        echo "[Pivoted Root] FATAL: $why. Not starting the guest."
        exit 1
    fi
    echo "[Pivoted Root] One UI's vold ($HOST_VOLD) still has vold and android.system.vold.IVold/default ($(vdef))"
fi

# Wifi. oneos_switch.sh stops the host wificond; the guest's own registers
# IWificond before WifiService initialises, and drives Samsung's wifi HAL (which
# is still registered by host init) with matching AIDL.
# Pixel 17 has none and needs none: its wifi module drives nl80211 itself
# (useWificond: false); oneos_switch.sh restarts One UI's idle.
if [ -x /system/bin/wificond ]; then
    echo "[Pivoted Root] Starting guest wificond..."
    /system/bin/wificond > /data/wificond.log 2>&1 &
    WIFICOND_PID=$!
    echo "[Pivoted Root] wificond PID: $WIFICOND_PID"
    sleep 1
else
    echo "[Pivoted Root] No wificond in the image: the guest's wifi module drives nl80211 itself"
fi

# ColorOS list/feedback daemons ("class main" in system_ext/etc/init/
# mmlistservice.rc and atlasservice.rc; host init never starts them). ColorOS's
# AudioTrack, ToneGenerator and NuPlayer and its audioserver look them up with a
# blocking getService(): 5 s per lookup, several per track (run 29: Telecom built
# its call-connected tone for 25 s under its lock; the hang-up waited 16 s).
# Other systems (Pixel) have neither: no wait then.
MMLIST=0
for d in "/system_ext/bin/mmlistservice" "/system_ext/bin/atlasservice"; do
    [ -x "$d" ] || continue
    "$d" > /dev/null 2>&1 &
    echo "[Pivoted Root] $(basename "$d") PID: $!"
    MMLIST=1
done
if [ "$MMLIST" = 1 ]; then
    n=0
    while [ $n -lt 25 ] && ! service check MMListService 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.2; done
    echo "[Pivoted Root] MMListService:$(service check MMListService 2>/dev/null | cut -d: -f2), AtlasService:$(service check AtlasService 2>/dev/null | cut -d: -f2) after $((n / 5))s"
fi

# Guest media stack (see oneos_switch.sh: the host's copies are stopped).
# ColorOS ships mediaserverwrapper on Qualcomm; its plain mediaserver is 32-bit
# only and cannot run on this arm64-only phone.
if [ -f /data/guest_media.flag ]; then
    echo "[Pivoted Root] Starting guest media services..."
    # The wrapper picks mediaserver64 only when ro.mediaserver.64b.enable is
    # set, which OPPO's vendor does and Samsung's does not; it then ran the
    # 32-bit one, and media.player / media.resource_manager never registered.
    # Pixel has only a 64-bit /system/bin/mediaserver.
    MS=/system/bin/mediaserver64
    [ -x "$MS" ] || MS=/system/bin/mediaserverwrapper
    [ -x "$MS" ] || MS=/system/bin/mediaserver
    $MS > /dev/null 2>&1 &
    echo "[Pivoted Root] $(basename $MS) PID: $!"
    /system/bin/mediaextractor > /dev/null 2>&1 &
    echo "[Pivoted Root] mediaextractor PID: $!"
    /system/bin/mediametrics > /dev/null 2>&1 &
    echo "[Pivoted Root] mediametrics PID: $!"
fi

# Guest audioserver (oneos_switch.sh stopped Samsung's): ColorOS's audio
# interfaces are not numbered like Samsung's (run 29: no routing strategies,
# volume groups or ports; Samsung's AudioFlinger refused every app stream). The
# guest's drives Samsung's audio HAL through the stable audio.core AIDL, as a
# GSI does. It registers media.audio_flinger/media.audio_policy only after the
# guest framework's "activity" service exists (run 30: it waited for it, while
# this script waited for it to register before starting zygote), so it is
# started here and watched alongside the boot: if it has not registered after
# 60 s, or keeps dying, Samsung's audioserver takes over (AudioService waits
# for the policy service without a timeout).
# The Galaxy Tab S9 FE only (pull request #371): real-time priority for the guest audioserver, and One UI guests keep Dolby to SoundAlive (marker file).
rm -f /data/oneos_audio_rt
case "${ONEOS_PROFILE:-}:$(getprop ro.product.model)" in tab-s9-fe:*|tab-s9-fe-5g:*|*:SM-X51*|gta9:*|gta9wifi:*|gta11wifi:*|*:SM-X11*|*:SM-X13*) : > /data/oneos_audio_rt ;; esac
# 0.5.77 (owner 12-16, One UI 9.5 beta 3 on the A36: the speaker "laggy and stuck", distorted, screeching, dropping
# out, Dolby on or off): init gives the audioserver the real-time limit its own audioserver.rc asks for (rlimit
# rtprio 10 10); started from here it had 0, so its FastMixer threads (one 0.5 ms mix per period) could not make
# themselves SCHED_FIFO and ran as ordinary threads: 7,282 underruns in one session. chrt -f 3 on them live ended
# the screeching. Every guest now gets the image's own rtprio line (the Tab S9 FE / Tab A9 keep their 99);
# ONEOS_GUEST_AUDIO_RTPRIO=0 starts it as before.
AS_RTPRIO=$(sed -n 's/^[[:space:]]*rlimit[[:space:]][[:space:]]*rtprio[[:space:]][[:space:]]*\([0-9][0-9]*\)[[:space:]].*/\1/p' /system/etc/init/audioserver.rc 2>/dev/null | head -n 1)
as_rtprio() {
    if [ -f /data/oneos_audio_rt ]; then ulimit -r 99 2>/dev/null
    elif [ "${ONEOS_GUEST_AUDIO_RTPRIO:-1}" = 1 ] && [ -n "$AS_RTPRIO" ]; then ulimit -r "$AS_RTPRIO" 2>/dev/null
    fi
}
[ -n "$AS_RTPRIO" ] && [ "${ONEOS_GUEST_AUDIO_RTPRIO:-1}" = 1 ] && echo "[Pivoted Root] audioserver real-time limit $AS_RTPRIO (its audioserver.rc)"
if [ -f /data/guest_audio.flag ]; then
    echo "[Pivoted Root] Starting guest audioserver..."
    mkdir -p /data/misc/audioserver && chown 1041:1005 /data/misc/audioserver && chmod 0700 /data/misc/audioserver
    # A guest restart that keeps the previous generation's audio HAL leaves the
    # new audioserver without a primary output: the HAL holds the old streams,
    # openOutput for AUDIO_DEVICE_OUT_SPEAKER fails ("Cannot open output stream
    # ... on hw module primary", "The policy configuration does not declare a
    # primary output") and every createTrack gets error -19 for the rest of the
    # session. Galaxy A15 Infinity-X: audioserver 8035 registered at 16:10:33,
    # two minutes after the 16:10 soft reboot, and the sound stayed dead until
    # the 14:25 full launch; the 03:33 and 04:05 sessions died the same way
    # (sound_watch.log / sound_watch.prev). A full launch never sees this:
    # oneos_switch.sh restarts the HAL services before us, so only a HAL whose
    # pid survived the guest restart needs this. Restart it the way the full
    # launch does, through the HAL's init services, and fall back to the
    # pid when the property did not move it: init starts the service again,
    # and the fresh HAL takes the new audioserver's streams. The recorded pid
    # lives in the guest's /data like the other keeper logs; the pid file also
    # guards against pid reuse restarting a fresh HAL, which would only cost
    # another HAL restart, never a broken one.
    hpid=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9)
    hprev=$(cat /data/oneos_audio_hal.pid 2>/dev/null)
    if [ -n "$hpid" ] && [ "$hpid" = "$hprev" ]; then
        echo "[Pivoted Root] audio HAL survived the guest restart as pid $hpid; restarting it for a fresh primary output"
        for hsv in $(getprop | sed -n 's/^\[init\.svc\.\(vendor\.audio-hal[^]]*\)\]: \[running\]$/\1/p' | tr '\n' ' '); do
            setprop ctl.restart "$hsv"
        done
        n=0
        while [ $n -lt 100 ]; do
            sleep 0.2
            hpid=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9)
            if [ -n "$hpid" ] && [ "$hpid" != "$hprev" ]; then break; fi
            n=$((n + 1))
        done
        if [ -n "$hpid" ] && [ "$hpid" = "$hprev" ]; then
            echo "[Pivoted Root] audio HAL still pid $hpid after the ctl.restart; killing it"
            kill -9 "$hpid" 2>/dev/null || true
            n=0
            while [ $n -lt 100 ]; do
                sleep 0.2
                hpid=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9)
                if [ -n "$hpid" ] && [ "$hpid" != "$hprev" ]; then break; fi
                n=$((n + 1))
            done
        fi
        echo "[Pivoted Root] audio HAL pid after the restart: ${hpid:-none} (waited $((n / 5))s)"
    fi
    if [ -n "$hpid" ]; then echo "$hpid" > /data/oneos_audio_hal.pid; fi
    n=0
    while [ $n -lt 50 ] && ! service check android.hardware.audio.core.IModule/default 2>/dev/null | grep -q ": found"; do n=$((n + 1)); sleep 0.2; done
    echo "[Pivoted Root] audio HAL IModule/default:$(service check android.hardware.audio.core.IModule/default 2>/dev/null | cut -d: -f2) after $((n / 5))s"
    # The record above ran while the full launch's own HAL restart (oneos_switch.sh)
    # may not have registered the module yet; record the pid now that it is up, so
    # the next guest restart can tell a surviving HAL from a fresh one.
    hpid=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9)
    if [ -n "$hpid" ]; then echo "$hpid" > /data/oneos_audio_hal.pid; fi
    # A2DP offload (run 44): Samsung's QTI HAL turns its Bluetooth offload path
    # on only from the vendor parameter l_a2dp_format (bit 21 of the number,
    # Platform+8), which One UI's audioserver sends and a GSI's never does: every
    # connect logged "bt_offload state is disabled" and the earbuds played on the
    # speaker. Sent with the call keeper's IModule parcel (sizes 124, 76, 24 for
    # 2097152) and again whenever the HAL restarts. Never l_support_sec_audio_feature,
    # which would switch the HAL to One UI's module config. The value lives in the
    # HAL process only, and the return restarts the HAL before One UI's
    # audioserver. ColorOS and Infinity-X too since 0.4.37: on the S25 Ultra and
    # S25+ their earbuds connected and played nothing, the HAL logging
    # "bt_offload state is disabled" at each connect as the Pixel did before
    # this (reports 1b63fc7a, 65339344); they were left out only by caution.
    # ONEOS_GUEST_A2DP_FORMAT=0 skips it.
    # Each send is checked against the HAL's own log, as the call keeper does
    # (run 43: a binder reply of 00000000 for a key the HAL never got), and
    # oneos_a2dp.log gets the HAL's line ("configured l_a2dp_format", or "not
    # configured ..." for a key it does not take). The log, like the keepers'
    # logs, grows across sessions: each session starts with a dated line.
    # Qualcomm's HAL only (0.5.10): the parcel names qti.audio.core.VString, which
    # Samsung's Exynos HAL refuses (Galaxy S26: status -3 three times a session,
    # report cdd92328); its offload path needs no such key. MediaTek's refuses it
    # as well (A16 4G ColorOS, report 33e2bc9b: -3, five sessions), so only QTI.
    A2F=${ONEOS_GUEST_A2DP_FORMAT:-2097152}
    [ -n "${ONEOS_GUEST_A2DP_FORMAT:-}" ] || [ "$(getprop ro.soc.manufacturer)" = QTI ] || A2F=0
    case "$A2F" in ""|*[!0-9]*) A2F=0 ;; esac
    if [ "$A2F" != 0 ]; then
        echo "=== $(date '+%F %T') session: l_a2dp_format=$A2F to the audio HAL" >> /data/oneos_a2dp.log
        # S23 uses HIDL 7.1. Send through guest AudioSystem once AudioFlinger is ready.
        if [ "$(getprop ro.product.vendor.device)" = dm1q ] &&
           [ "$(getprop ro.soc.manufacturer)" = QTI ] &&
           ! service check android.hardware.audio.core.IModule/default | grep -q ": found"; then
            (
                # ART may compile for minutes before system_server publishes activity.
                remaining=120
                while ! service check media.audio_flinger 2>/dev/null | grep -q ": found"; do
                    if [ "$remaining" -le 0 ]; then
                        echo "S23 HIDL: timed out waiting for AudioFlinger"
                        exit 1
                    fi
                    remaining=$((remaining - 1))
                    sleep 3
                done
                for delay in 0 5 10; do
                    sleep "$delay"
                    service check media.audio_flinger | grep -q ": found" || continue
                    echo "S23 HIDL: sending l_a2dp_format=$A2F through AudioSystem"
                    /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "l_a2dp_format=$A2F" && exit 0
                done
                echo "S23 HIDL: AudioSystem unavailable or parameter rejected"
            ) >> /data/oneos_a2dp.log 2>&1 &
        else
            $BB sh -c 'v=$1; bb=$2
            s16() { echo $((4 + (${#1} * 2 + 5) / 4 * 4)); }
            vs=$((4 + $(s16 "$v"))); hs=$(($(s16 qti.audio.core.VString) + vs)); ps=$((4 + $(s16 l_a2dp_format) + 12 + hs))
            # The HAL (pid h) line for the key, the last one; empty if none.
            seen() { logcat -d --pid="$h" -s AHAL_SecModulePrimary 2>/dev/null | $bb grep -F "configured l_a2dp_format" | tail -n 1; }
            hp=""; n=0
            while :; do
                h=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9)
                if [ -n "$h" ] && [ "$h" != "$hp" ]; then
                    b=$(seen)
                    r=$(service call android.hardware.audio.core.IModule/default 34 i32 1 i32 1 i32 $ps s16 l_a2dp_format i32 1 i32 1 i32 $hs s16 qti.audio.core.VString i32 $vs s16 "$v" i32 0 2>&1 | tr -s " \n" " " | head -c 100 | $bb sed "s/ *\$//")
                    sleep 1; a=$(seen)
                    [ -n "$a" ] && [ "$a" != "$b" ] || { sleep 2; a=$(seen); }
                    if [ -n "$a" ] && [ "$a" != "$b" ]; then ok="HAL: ${a#*: }"
                    else ok="HAL NEVER logged it (no AHAL_SecModulePrimary line for l_a2dp_format from pid $h)"; fi
                    echo "$(date +%T) l_a2dp_format=$v (sizes $ps $hs $vs) to the audio HAL pid $h: $r; $ok"
                    # Not logged by the HAL: sent again on the next round, 3 tries per HAL pid.
                    if [ -n "$a" ] && [ "$a" != "$b" ]; then hp=$h; n=0
                    else n=$((n + 1)); [ $n -lt 3 ] || { hp=$h; n=0; echo "$(date +%T) l_a2dp_format: gave up on HAL pid $h after 3 tries"; }; fi
                fi
                sleep 10
            done' oneos_a2dp "$A2F" "$BB" >> /data/oneos_a2dp.log 2>&1 &
            echo "[Pivoted Root] A2DP offload: l_a2dp_format=$A2F to the audio HAL, again on every HAL restart, each send checked in the HAL log (/data/oneos_a2dp.log)"
        fi
    else
        echo "[Pivoted Root] A2DP offload: l_a2dp_format not sent (${ONEOS_GUEST_A2DP_FORMAT:+ONEOS_GUEST_A2DP_FORMAT=$ONEOS_GUEST_A2DP_FORMAT}${ONEOS_GUEST_A2DP_FORMAT:-$(getprop ro.soc.manufacturer) is not a Qualcomm SoC})"
    fi
    # Bluetooth stream left disabled (0.5.11): Samsung's AIDL audio HAL with a
    # "bluetooth" module (MediaTek Galaxy A, A16 4G ColorOS report 33e2bc9b)
    # hands every A2DP output of a device the one Bluetooth port it made at
    # connect (ModuleBluetooth fetchAndCheckProxy). The guest audio policy
    # opens the output once to read its dynamic profiles, closes it and opens
    # it again; the close stops that shared port (state DISABLED), and the
    # real output then drops every write ("transfer: stream state is disabled",
    # 10,134 lines in the session): earbuds connected, no sound. One UI's
    # module config has no such probe. The HAL puts a disabled port back in
    # standby when A2DP is re-enabled (IBluetoothA2dp.setEnabled(true), which
    # libaudiohal sends for the standard key A2dpSuspended=false). So while
    # the HAL logs that line outside a call, A2dpSuspended=false goes to the
    # guest AudioFlinger (setParameters, transaction 18 as the call keeper);
    # a call suspends A2DP on purpose (SCO), so never during one. Follows the
    # HAL's own log tag only (no polling); at most once in 3 s, 5 tries a
    # session without a recovery. Log /data/oneos_a2dp.log.
    # Exynos (0.5.12): Samsung's Exynos HAL opens its A2DP offload stream
    # (proxy_a2dp_open, A2DP_STATUS_STANDBY) only once A2dpSuspended=false came,
    # which One UI's Bluetooth app sends at every connect and ColorOS's never
    # does (AudioDeviceBroker "clearA2dpSuspended, internalOnly: true"): the
    # earbuds connected, the policy routed music to them, and the HAL logged
    # "A2dp routing was requested even though not ready" and kept the speaker
    # (Galaxy S26 b025cad0 and cdd92328; One UI's order on the S24: 87a4d7f1).
    # That line triggers the same key.
    # Exynos AIDL (A56 s5e8855 / S26): in libaudioproxy2_aidl.so, bta2dp_control(proxy, true)
    # checks bit 21 of [a2dp_proxy+0x40] (0x00200000 = 2097152) before calling proxy_a2dp_open(),
    # while proxy_a2dp_set_parameters stores stoi(val) into [a2dp_proxy+0x40] under param_type 48
    # (key "l_a2dp_format" in libaudioprimary_exynos.so). OneOSAudioParam --exynos-module sends
    # "l_a2dp_format=2097152" first in its own IModule::setVendorParameters (tx 34) parcel, then
    # "connect=128;format=2097152", followed by A2dpSuspended=false and (on 0.5.57 skip lines)
    # OneOSAudioParam --reroute (media off A2DP 300 ms and back). 0.5.59 lowers log.tag levels for
    # the five A2DP HAL tags so ColorOS surfaces them for the watch.
    # ONEOS_GUEST_A2DP_NUDGE=0 leaves it out.
    case "$(getprop ro.soc.manufacturer)" in Samsung|S.LSI) _a2dp_sam=1 ;; *) _a2dp_sam=0 ;; esac
    _a2dp_aidl=0
    service check android.hardware.audio.core.IModule/default 2>/dev/null | grep -q ": found" && _a2dp_aidl=1
    _a2dp_sw=0
    [ "$(getprop persist.bluetooth.a2dp_offload.disabled)" = true ] && _a2dp_sw=1
    # MediaTek AIDL split-module A2DP (gta9/gta9wifi, MT8781, 0.5.65):
    # guest_props.sh writes $STAGE/guest_bt_sw before the pivot when it detects
    # MTK AIDL (IModule/bluetooth present, ro.soc.manufacturer=Mediatek).
    # Read the marker from /data/oneos_guest_bt_sw (stage data dir = /data in pivot).
    # The proactive arm below activates when _a2dp_mtk_aidl=1.
    _a2dp_mtk_aidl=0
    [ -f /data/oneos_guest_bt_sw ] && _a2dp_mtk_aidl=1 &&         echo "[Pivoted Root] MTK AIDL A2DP: marker present (sw=$_a2dp_sw); proactive A2dpSuspended=false arm enabled"
    if [ "${ONEOS_GUEST_A2DP_NUDGE:-1}" = 1 ] &&
       { service check android.hardware.audio.core.IModule/bluetooth 2>/dev/null | grep -q ": found" ||
         [ "$_a2dp_sam" = 1 ]; }; then
        echo "=== $(date '+%F %T') session: Bluetooth stream watch (sam=$_a2dp_sam aidl=$_a2dp_aidl sw=$_a2dp_sw; A2dpSuspended=false / Exynos offload --exynos-module + --reroute)" >> /data/oneos_a2dp.log
        # 0.5.59 (A56 ColorOS 003a2832): One UI global log.tag=E hides HAL messages; enable session log tags (restored on return).
        for tl in audio_hw_playback:W audio_hw_HalOdmAdapter:I audio_hw_a2dp_proxy:I audio_hw_proxy2:I AHAL_StreamBluetooth:D AHAL_BluetoothAudioPort:I AHAL_ModuleBluetooth:W; do
            setprop "log.tag.${tl%%:*}" "${tl#*:}" 2>/dev/null
        done
        $BB sh -c 'bb=$1; sam=$2; aidl=$3; sw=${4:-0}; mtk_aidl=${5:-0}; last=0; fails=0; sent=0; a2dp_armed=0; skips=0
            af_param() {
                /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "$@" ||
                    { [ $# -eq 1 ] && service call media.audio_flinger 18 i32 0 s16 "$1"; }
            }
            exynos_mod_param() {
                /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam --exynos-module "$@"
            }
            ahal_pid() {
                if [ "${aidl:-0}" = 1 ]; then
                    bp=$(dumpsys --pid android.hardware.audio.core.IModule/bluetooth 2>/dev/null | head -n 1 | tr -dc 0-9)
                    dp=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9)
                    if [ -n "$bp" ]; then
                        if [ -z "$dp" ] || [ "$bp" = "$dp" ]; then
                            echo "$bp"
                        fi
                        return 0
                    fi
                fi
                pids=$(ps -A -o PID,ARGS 2>/dev/null | $bb awk "\$2 ~ /android\\.hardware\\.audio\\.service|vendor\\.samsung\\.hardware\\.audio|vendor\\.qti\\.hardware\\.audio/ && \$2 !~ /effect/ { print \$1 }" || true)
                set -- $pids
                if [ $# -eq 1 ]; then echo "$1"; fi
            }
            run_watch() {
                parg=""
                [ -n "$1" ] && parg="--pid=$1"
                logcat -v brief -T 1 $parg -s AHAL_StreamBluetooth:D AHAL_BluetoothAudioPort:I AHAL_ModuleBluetooth:W audio_hw_playback:W audio_hw_a2dp_proxy:I audio_hw_proxy2:I audio_hw_HalOdmAdapter:V 2>/dev/null | while IFS= read -r l; do
                    proactive=0
                    act=key
                    case "$l" in
                        *"disconnected BT A2DP Out Device"*|*"unregisterPort:"*"A2DP_SOFTWARE_ENCODING_DATAPATH"*|*"stop:"*"A2DP_SOFTWARE_ENCODING_DATAPATH"*"DISABLED done"*|*"onExternalDeviceConnectionChanged: erase"*)
                            a2dp_armed=0; sent=0; fails=0; skips=0
                            continue ;;
                        *"connected BT A2DP Out Device"*)
                            # Proactive arm: Exynos AIDL offload (sw=0) or MTK AIDL.
                            { { [ "$sam" = 1 ] && [ "$sw" = 0 ]; } || [ "$mtk_aidl" = 1 ]; } && [ "$aidl" = 1 ] && [ "$a2dp_armed" = 0 ] || continue
                            a2dp_armed=1
                            proactive=1 ;;
                        *"registerPort:"*"A2DP_SOFTWARE_ENCODING_DATAPATH"*|*"session_changed_cb:"*"A2DP_SOFTWARE_ENCODING_DATAPATH"*"previous_state=DISABLED"*|*"checkAudioPatchEndpointsMatch:"*"A2DP_SOFTWARE_ENCODING_DATAPATH"*)
                            # Exynos AIDL software A2DP (A56): primary A2DP is stripped so audio_hw_HalOdmAdapter
                            # never logs "connected BT A2DP Out Device"; arm on IModule/bluetooth port/patch events.
                            [ "$sam" = 1 ] && [ "$aidl" = 1 ] && [ "$sw" = 1 ] && [ "$a2dp_armed" = 0 ] || continue
                            a2dp_armed=1
                            proactive=1 ;;
                        *"stream state is disabled"*|*"A2dp routing was requested even though not ready"*|*"start:"*"A2DP_SOFTWARE_ENCODING_DATAPATH"*"state=DISABLED"*) ;;
                        *"checkPreConditionForWrite: skip"*)
                            skips=$((skips + 1))
                            [ $((skips % 50)) = 1 ] || continue
                            act=reroute ;;
                        *"standby"*"done"*|*"start"*"STARTED"*|*"proxy_a2dp_open"*)
                            case "$l" in *"proxy_a2dp_open"*) a2dp_armed=1 ;; esac
                            skips=0
                            [ "$sent" = 1 ] && { echo "$(date +%T) Bluetooth stream back: ${l#*: }" | cut -c1-200; sent=0; fails=0; }
                            continue ;;
                        *) continue ;;
                    esac
                    now=$($bb date +%s)
                    [ "$proactive" = 1 ] || [ $((now - last)) -ge 3 ] || continue
                    [ "$proactive" = 1 ] || last=$now
                    cs=$(dumpsys telephony.registry 2>/dev/null | $bb grep -m1 -o "mCallState=[0-9]*" | $bb grep -o "[0-9]*$")
                    [ "${cs:-0}" = 0 ] || continue
                    if [ "$proactive" = 0 ] && [ "$sent" = 1 ]; then
                        fails=$((fails + 1))
                        [ $fails -lt 5 ] || { echo "$(date +%T) Bluetooth stream still disabled after 5 tries: watch off for the session"; exit 0; }
                    fi
                    r_conn=""
                    if [ "$sam" = 1 ] && [ "$aidl" = 1 ] && [ "$sw" = 0 ]; then
                        if [ "$proactive" = 1 ]; then
                            $bb usleep 300000 2>/dev/null || sleep 1
                        fi
                        a2dp_armed=1
                        r_conn=$(exynos_mod_param "l_a2dp_format=2097152" "connect=128;format=2097152" 2>&1 | tr -s " \n" " " | head -c 240)
                    elif { [ "$mtk_aidl" = 1 ] || { [ "$sam" = 1 ] && [ "$aidl" = 1 ] && [ "$sw" = 1 ]; }; } && [ "$proactive" = 1 ]; then
                        # AIDL software A2DP port needs ~300 ms after connect before A2dpSuspended=false takes.
                        $bb usleep 300000 2>/dev/null || sleep 1
                        a2dp_armed=1
                    fi
                    r=$(af_param "A2dpSuspended=false" 2>&1 | tr -s " \n" " " | head -c 80)
                    if [ "$act" = reroute ]; then
                        r="$r; $(af_param --reroute 2>&1 | tr -s " \n" " " | head -c 80)"
                    fi
                    [ "$proactive" = 1 ] || sent=1
                    echo "$(date +%T) A2DP recovery (${l#*: }): ${r_conn:+l_a2dp_format+connect -> $r_conn; }A2dpSuspended=false$([ "$act" = reroute ] && echo ", media route again") -> $r" | cut -c1-440
                done
            }
            while :; do
                hp=$(ahal_pid)
                if [ -n "$hp" ]; then
                    ( while kill -0 "$hp" 2>/dev/null; do sleep 15; done; pkill -f "logcat -v brief -T 1 --pid=$hp -s AHAL_StreamBluetooth" 2>/dev/null || true ) </dev/null >/dev/null 2>&1 &
                    wp=$!
                    run_watch "$hp"
                    kill "$wp" 2>/dev/null || true
                    wait "$wp" 2>/dev/null || true
                    kill -0 "$hp" 2>/dev/null && break
                    sleep 2
                else
                    run_watch ""
                    break
                fi
            done' oneos_a2dp_watch "$BB" "$_a2dp_sam" "$_a2dp_aidl" "$_a2dp_sw" "$_a2dp_mtk_aidl" >> /data/oneos_a2dp.log 2>&1 &
        echo "[Pivoted Root] A2DP: Bluetooth stream watch on (sam=$_a2dp_sam aidl=$_a2dp_aidl sw=$_a2dp_sw mtk_aidl=$_a2dp_mtk_aidl; /data/oneos_a2dp.log)"
    fi
    (as_rtprio; exec /system/bin/audioserver) > /dev/null 2>&1 &
    AS_PID=$!
    echo "[Pivoted Root] guest audioserver PID: $AS_PID (registers once the guest framework is up)"
    echo "=== $(date '+%F %T') session: guest audioserver $AS_PID" >> /data/audio_keeper.log
    $BB sh -c 'as=$1
        owner() { dumpsys --pid media.audio_policy 2>/dev/null | tr -dc 0-9; }
        handover() {
            kill -9 $as 2>/dev/null; rm -f /data/guest_audio.flag
            setprop ctl.start audioserver
            echo "$(date +%T) $1; handed over to the host audioserver"
        }
        # The guest audioserver registers 1 to 3 s after the guest system_server
        # publishes its services (SetSystemProcess: the "activity" service). A flat
        # 60 s was too short on the slow MediaTek Galaxy A (0.4.74 reports, ColorOS
        # 17: A16 4G 96e8e88c registered at 48, 54 and 56 s, then four sessions and
        # the A15 336e9373 missed it by 1 to 3 s). The hand-over then killed a
        # healthy audioserver and started the One UI one, which waited for its
        # vendor extension for good; AudioService blocked in its constructor and
        # the watchdog killed system_server ("The other system stopped").
        # So: 60 s as before, and never less than 20 s after the guest framework
        # is there (a = seconds since "activity" was first found); 600 s at most
        # while there is no framework at all (nothing needs sound until then).
        # 0.5.12: a guest audioserver that dies before it registers is started again,
        # 3 times at most, before any hand-over. The audio HAL restarted 1 s after the
        # guest one started (HIDL: "HAL server crashed, audio server is restarting",
        # it exits by design), the old loop took that for a failure and handed over
        # at 2 s, and Samsung audioserver killed the Pixel framework (Invalid usage
        # 1005; S23 Ultra Pixel 2f5a8be9, "the other system stopped" at 60 s).
        t=0; a=-1; d=0
        # 0.5.59 (A15 PixelOS 302c6065, mic dead): an audioserver of this system that registered while the one
        # started here was taken for dead is adopted, and the extra one stopped. There the first one (16166)
        # registered, a second (16471) was started next to it and never could, and the hand-over then put One UI s
        # audioserver beside the guest one: every recording failed (getOutputForAttr -19, listAudioPorts failed).
        alive() { grep -q audioserver /proc/$1/cmdline 2>/dev/null; }
        ours() { alive $1 && [ "$(readlink /proc/$1/ns/mnt 2>/dev/null)" = "$(readlink /proc/self/ns/mnt 2>/dev/null)" ]; }
        while [ "$(owner)" != "$as" ]; do
            # 0.5.74 (S24 Ultra Pixel 18 R3173): One UI s audioserver, started again by init (the QTI audio HAL s
            # "onrestart restart audioserver"), opened the speaker beside the guest one in the same second; the HAL
            # crashed in StreamOut::updateSourceMetadata, took both with it, and the guest had no sound for 58 s.
            case "$(getprop init.svc.audioserver)" in running|restarting)
                setprop ctl.stop audioserver
                echo "$(date +%T) One UI s audioserver was started by init before the guest one registered (${t}s): stopped" ;;
            esac
            o=$(owner)
            if [ -n "$o" ] && [ "$o" != "$as" ] && ours $o; then
                alive $as && kill -9 $as 2>/dev/null
                echo "$(date +%T) guest audioserver $o registered, not $as: $o kept (${t}s)"
                as=$o
                break
            fi
            if ! alive $as; then
                [ $d -lt 3 ] || break
                d=$((d + 1)); sleep 2; t=$((t + 2))
                (as_rtprio; exec /system/bin/audioserver) > /dev/null 2>&1 & as=$!
                echo "$(date +%T) guest audioserver died before it registered (${t}s); started again as $as ($d of 3)"
                continue
            fi
            if [ $a -lt 0 ]; then
                case "$(service check activity 2>/dev/null)" in *": found"*) a=0 ;; esac
            fi
            if [ $a -lt 0 ]; then [ $t -lt 600 ] || break
            else [ $t -lt 60 ] || [ $a -lt 20 ] || break; fi
            sleep 2; t=$((t + 2)); [ $a -lt 0 ] || a=$((a + 2))
        done
        if [ "$(owner)" != "$as" ]; then
            if [ $d -ge 3 ] && ! alive $as; then handover "guest audioserver died 4 times before it registered (${t}s)"
            elif [ $a -lt 0 ]; then handover "guest audioserver did not register in ${t}s (no guest framework in that time)"
            else handover "guest audioserver did not register in ${t}s (${a}s after the guest framework came up)"; fi
            exit 0
        fi
        echo "$(date +%T) guest audioserver $as registered after ${t}s"
        if [ "$(getprop ro.soc.manufacturer)" != QTI ] && [ -n "$(getprop init.svc.audio_parameter_parser_service)" ]; then
            vx_pid=$(dumpsys --pid android.media.audio.IHalAdapterVendorExtension/default 2>/dev/null | head -n 1 | tr -dc 0-9)
            if [ "$vx_pid" = "$as" ]; then
                setprop ctl.restart audio_parameter_parser_service
                echo "$(date +%T) reclaimed IHalAdapterVendorExtension/default from guest audioserver $as via audio_parameter_parser_service"
            fi
        fi
        # 0.5.56: the audio HAL pid once more now that this audioserver owns it.
        rechal() { hp=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | head -n 1 | tr -dc 0-9); [ -z "$hp" ] || echo "$hp" > /data/oneos_audio_hal.pid; }
        rechal
        # 0.5.13, Samsung SoC (Exynos): A2dpSuspended=false before any earbuds connect.
        # Samsung s audio HAL opens its A2DP stream only at the connect, and only when A2DP
        # is not suspended then; One UI s Bluetooth app clears it first, the guest never
        # does. Sent at the hint of the HAL (0.5.12) it arrived after the connect and the
        # stream stayed shut (S26 02e9ebd1: a2dp-suspend 0, still not ready). Again after
        # each restart of this audioserver (a new HAL starts suspended).
        unsusp() {
            [ "$(getprop ro.soc.manufacturer)" = Samsung ] || return 0
            r=$({ /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "A2dpSuspended=false" || service call media.audio_flinger 18 i32 0 s16 "A2dpSuspended=false"; } 2>&1 | tr -s " \n" " " | head -c 60)
            echo "$(date +%T) A2dpSuspended=false to the HAL before Bluetooth connects (Samsung SoC): $r"
        }
        unsusp
        # Keep it the one servicemanager hands out (host init can bring
        # Samsung audioserver back through the HAL onrestart). Log why it
        # restarts. No apostrophes anywhere in this script: it is one
        # single-quoted sh -c argument, and the two this comment had (runs
        # 31-33) cut it here, so as was the word through, kill -0 failed,
        # every session handed over at 0s and dropped guest_audio.flag
        # while the guest audioserver went on serving (run 33: 15587 owned
        # media.audio_policy from 14:41:42 next to Samsung 15619).
        # The 5 restarts before the hand-over count within 2 minutes: deaths far
        # apart start again from 0 (0.4.38 S23 report 161be9f1: two deaths each at
        # 7, 23 and 27 minutes, the fifth handed over to Samsung audioserver, whose
        # product strategies carry Samsung usage 1005; a Pixel AudioService throws
        # Invalid usage 1005 and system_server died).
        # 0.5.50 (S22 Ultra Exynos 0158cc4a, 0.5.49): the app ops rule and a force-stop were not enough. The system
        # binds the Google app again as the voice assistant, it loaded its Hey Google model again within seconds,
        # the Exynos 2200 voice trigger DSP (VTS) died three more times and then hung the bus: the debug watchdog
        # reset the phone mid setup (reset BUS CHUBVTS, WDGC debug-wdt). So the Google app also loses the
        # assistant role (no voice interaction service, no keyphrase model) and Samsung Bixby wake-up is turned
        # off; on the Exynos 2200 (s5e9925) this is done before the first model load, at the start.
        # ONEOS_GUEST_HOTWORD_KEEP=1 keeps all of it.
        hotword_off() {
            g=com.google.android.googlequicksearchbox
            o=$(/system/bin/sh /data/oneos_genv.sh /system/bin/cmd appops set $g RECORD_AUDIO_HOTWORD ignore 2>&1 | tr -s " \n" " " | head -c 80)
            # Not in ColorOS (coloros22test10, Exynos S22 Homak 2a7d158b): there the removal makes the role controller
            # grant the fallback assistant, whose AssistantRoleBehavior.grantAsUser calls
            # VoiceInteractionManager.clearReadScreenContextRequestDeniedCount() on a null manager, and system_server
            # died 70 s in (FATAL EXCEPTION IN SYSTEM PROCESS: RoleControllerService). The app op, the empty voice
            # interaction service and Bixby wake-up off still apply there.
            # 0.5.58 (S23 HyperOS 4 683c420d): the same crash 9 s into system_server when the removal landed before
            # VoiceInteractionManagerService was published; so only once that service is up (the 30 s re-check
            # removes it later).
            [ -e /system/framework/oplus-services.jar ] ||
                ! /system/bin/sh /data/oneos_genv.sh /system/bin/service check voiceinteraction 2>/dev/null | grep -q ": found" ||
                /system/bin/sh /data/oneos_genv.sh /system/bin/cmd role remove-role-holder --user 0 android.app.role.ASSISTANT $g >/dev/null 2>&1
            /system/bin/sh /data/oneos_genv.sh /system/bin/settings put secure voice_interaction_service "" >/dev/null 2>&1
            /system/bin/sh /data/oneos_genv.sh /system/bin/pm disable-user --user 0 com.samsung.android.bixby.wakeup >/dev/null 2>&1
            /system/bin/sh /data/oneos_genv.sh /system/bin/am force-stop $g >/dev/null 2>&1
        }
        # 0.5.51 (S22 Ultra Exynos 3c03380f, 0.5.50): at every start, not only while /data/oneos_hotword_off.log is
        # missing. That file was left in the guest data by a 0.5.49 session (its rule was the app op alone), so the
        # 0.5.50 guard never ran there: the assistant role and Bixby wake-up stayed, a model was loaded 90 s in, the
        # VTS DSP died in vts_load_sound_model and took system_server with it. Each step is idempotent.
        if [ "${ONEOS_GUEST_HOTWORD_KEEP:-0}" != 1 ] &&
           { getprop ro.soc.model; getprop ro.hardware; getprop ro.board.platform; } 2>/dev/null | grep -qi "s5e9925"; then
            hotword_off
            KALAMA_HW=1
            echo "$(date +%T) Exynos 2200 (s5e9925): voice wake-up off before the first model load (assistant role, Hey Google hotword, Bixby wake-up; the VTS DSP reset the phone on 0.5.49)" | tee -a /data/oneos_hotword_off.log
        fi
        # 0.5.56 (S23+ Snapdragon SM8550 Filiposek09 91e84f57 / 1c61af25, One UI 9.5): at screen off the sound trigger
        # restored its voice wake-up recognition on the low-power mic (PAL StreamSoundTrigger ST_STATE_SSR -> start,
        # SINGLE_MIC_16KHZ_16BIT_RAW_LPI); 1.3 s later the ADSP audio domain went down (sscrpcd/audioadsprpcd
        # "Connection reset by peer"), the screen stayed black, and this kernel panics on it ("Kernel panic - not
        # syncing: PDR: Indication notifier msm/adsp/audio_pd"). The guard below reacts after the crash, too late
        # for a panic: on kalama it runs at the start.
        if [ "${ONEOS_GUEST_HOTWORD_KEEP:-0}" != 1 ] &&
           { getprop ro.soc.model; getprop ro.hardware; getprop ro.board.platform; } 2>/dev/null | grep -qiE "kalama|SM8550"; then
            hotword_off
            KALAMA_HW=1
            echo "$(date +%T) Snapdragon 8 Gen 2 (kalama): voice wake-up off before the first model load (the ADSP audio domain went down at screen off and the kernel panicked)" | tee -a /data/oneos_hotword_off.log
        fi
        # 0.5.63 (A34 MediaTek Pixel 18 a4c78f34, 0.5.62: "system UI keeps crashing", sound delayed): the off file
        # from the model-load death of the first session kept the check below from running in the next one. The Android 18
        # role controller gave the Google app the assistant role back at boot (GsaVoiceInteractionService bound
        # 09:34:40), it loaded its Hey Google model again (LOAD_PHRASE_MODEL -> ServiceSpecificException, mtk_load_sound_model
        # VOW_SET_SPEAKER_MODEL ERR) and the HAL died with audioserver 12 times in 10 minutes. During the back-off
        # pauses (up to 60 s without media.audio_flinger) the audio calls of system_server waited ("Waited one second for
        # media.audio_flinger") and the SystemUI NotificationShade stopped answering (ANR 09:40:59, SystemUI restarted).
        # The first session had the same 17 deaths after its hotword_off: the role came back and nothing re-checked.
        # So once a model load has killed the HAL on this phone (the off file says so), voice wake-up goes off at every
        # start and the 30 s re-check runs as on kalama. Only that line arms it: Qualcomm phones that never had the
        # MediaTek / Exynos VTS death (A36) are unchanged.
        if [ "${ONEOS_GUEST_HOTWORD_KEEP:-0}" != 1 ] && [ "${KALAMA_HW:-0}" != 1 ] &&
           grep -q "audio HAL died loading a voice wake-up model" /data/oneos_hotword_off.log 2>/dev/null; then
            hotword_off
            KALAMA_HW=1
            echo "$(date +%T) a voice wake-up model load killed the audio HAL in an earlier session: voice wake-up off at the start, re-checked every 30 s" | tee -a /data/oneos_hotword_off.log
        fi
        # 0.5.65 (owner, 12-10: voice wake-up off by default in guests): after the S22 Ultra Snapdragon (taro) in One UI 9.5
        # (R2480) and Pixel 18 (R2523), where a Hey Google recognition start took the audio DSP down ~70 times and left the
        # sound card offline for the rest of the session, a path none of the checks above catch in time, voice wake-up
        # goes off at the start in every guest, re-checked every 30 s. ONEOS_GUEST_HOTWORD_KEEP=1 keeps it.
        if [ "${ONEOS_GUEST_HOTWORD_KEEP:-0}" != 1 ] && [ "${KALAMA_HW:-0}" != 1 ]; then
            hotword_off
            KALAMA_HW=1
            echo "$(date +%T) voice wake-up off by default in the guest (Hey Google DSP hotword, assistant role, Bixby wake-up), re-checked every 30 s" | tee -a /data/oneos_hotword_off.log
        fi
        miss=0; r=0; last=0; qc=0
        while [ -f /data/guest_audio.flag ]; do
            sleep 3
            # 0.5.51 (S24 Ultra Snapdragon, PixelOS, 9bc0eb07, 0.5.48: no sound): on Qualcomm the Hey Google model
            # goes to the ADSP, and starting recognition crashed its audio domain (COSR ar_osal_pd_notifier_cb
            # state(0) service(avs/audio) right after PAL SoundTriggerEngineGsl StartRecognition). audioserver stayed
            # up, so the rule below never ran: the sound card went offline, came back and went down again with each
            # new recognition, every 0.7 s (23 starts), and every stream failed (Sound card offline/standby). Every
            # 30 s, until the off file exists: once that order is in the log, the same hotword_off.
            qc=$((qc + 1))
            # 0.5.56 (S23+ s23test1 40f4c0d2, Filiposek09: crashed while updating apps from Google Play): an update of
            # the Google app can set the voice assistant up again, and the off file written above keeps the check
            # below from ever running. On kalama the state set at the start is checked every 30 s and restored when it drifted.
            if [ "${KALAMA_HW:-0}" = 1 ] && [ $((qc % 10)) -eq 5 ]; then
                vis=$(/system/bin/sh /data/oneos_genv.sh /system/bin/settings get secure voice_interaction_service 2>/dev/null)
                hop=$(/system/bin/sh /data/oneos_genv.sh /system/bin/cmd appops get com.google.android.googlequicksearchbox RECORD_AUDIO_HOTWORD 2>/dev/null)
                # 0.5.59: the assistant role too. hotword_off leaves it until the voice interaction service is published
                # (S23 HyperOS 683c420d), so a start that came before it is finished here (also on the Exynos 2200).
                ast=$(/system/bin/sh /data/oneos_genv.sh /system/bin/cmd role get-role-holders --user 0 android.app.role.ASSISTANT 2>/dev/null)
                # 0.5.66 (owner, A36 Pixel 18 12-10, 0.5.65 on every guest: the Google app force-stopped every 31 s, 90 times
                # in one session, heat and jank): the Pixel role controller gives the assistant role straight back to the
                # Google app after each removal, so a drift in the role alone ran hotword_off every 30 s. With the voice
                # interaction service empty and the hotword app op ignored nothing can listen; the role alone is tried
                # once per session, never again.
                rdrift=0
                [ ! -e /system/framework/oplus-services.jar ] && echo "$ast" | grep -q googlequicksearchbox && [ "${HW_ROLE_TRIED:-0}" = 0 ] && rdrift=1
                if { [ -n "$vis" ] && [ "$vis" != null ]; } || ! echo "$hop" | grep -q ignore || [ $rdrift = 1 ]; then
                    [ $rdrift = 1 ] && HW_ROLE_TRIED=1
                    hotword_off
                    echo "$(date +%T) voice wake-up was set up again (voice_interaction_service [$vis], assistant [$ast], $(echo "$hop" | head -c 60)): off again" | tee -a /data/oneos_hotword_off.log
                fi
            fi
            if [ $((qc % 10)) -eq 0 ] && [ ! -f /data/oneos_hotword_off.log ] && [ "${ONEOS_GUEST_HOTWORD_KEEP:-0}" != 1 ] &&
               logcat -d -b main -s COSR:I 2>/dev/null | grep -q "state(0) service(avs/audio)" &&
               logcat -d -b main -s PAL:I COSR:I 2>/dev/null | grep -E "SoundTriggerEngineGsl: StartRecognition|state\(0\) service\(avs/audio\)" |
                   grep -A1 "StartRecognition" | grep -q "state(0) service(avs/audio)"; then
                hotword_off
                echo "$(date +%T) Qualcomm ADSP audio domain went down right after a voice wake-up recognition start: Hey Google DSP hotword off" | tee /data/oneos_hotword_off.log
            fi
            # 0.5.59 (A34 HyperOS 7ed8f4f8: no sound all session): an audioserver that came up while the audio HAL was
            # still restarting registered without an audio policy manager (dumpsys: AudioPolicyManager: 0x0, no output
            # thread) and nothing restarted it. Checked every 30 s, twice a session at most: then the same restart.
            nopol=0
            if [ $((qc % 10)) -eq 7 ] && [ "${npr:-0}" -lt 2 ] && alive $as &&
               dumpsys media.audio_policy 2>/dev/null | grep -q "^AudioPolicyManager: 0x0"; then
                sleep 10
                dumpsys media.audio_policy 2>/dev/null | grep -q "^AudioPolicyManager: 0x0" && nopol=1
            fi
            if ! alive $as; then why="died"
            elif [ "$(owner)" != "$as" ]; then why="media.audio_policy taken"
            elif [ $nopol = 1 ]; then why="up without an audio policy manager (no outputs)"; npr=$((${npr:-0} + 1)); miss=1
            else miss=0; continue; fi
            miss=$((miss + 1)); [ $miss -lt 2 ] && continue
            # 0.5.63 (A36 ColorOS pr456test5): the QTI audio HAL service has "onrestart restart audioserver". A HAL
            # that ended by itself (a crash, a restart) made init start the One UI audioserver in the session; it took
            # media.audio_policy, ours was killed and restarted with the HAL, and the next round did the same: 16
            # rounds in 4 minutes, and on the return the One UI audioserver never registered (failsafe reboot). So
            # the running HAL services are stopped first (init runs no onrestart for a stopped service), then ours
            # is killed and the One UI one stopped; the HAL comes back below, before the new guest audioserver.
            hs=$(getprop | sed -n "s/^\[init\.svc\.\(vendor\.audio-hal[^]]*\)\]: \[running\]\$/\1/p" | tr "\n" " ")
            for s in $hs; do setprop ctl.stop $s; done
            kill -9 $as 2>/dev/null
            ho=$(getprop init.svc.audioserver)
            case "$ho" in running|restarting)
                setprop ctl.stop audioserver
                echo "$(date +%T) One UI s audioserver was $ho in the session (init started it for the audio HAL): stopped" ;;
            esac
            now=$(date +%s); [ $((now - last)) -gt 120 ] && r=0; last=$now
            # 0.5.45 (S23 FE One UI 8.5 8a093c12, d6be5a01): the Google app voice match model (110628 bytes) is
            # larger than the VTS buffer of the Exynos sound trigger HAL (0x16800), which then died in
            # vts_load_sound_model at every start of recognition, the audio HAL with it, every 75 s (17 deaths,
            # no sound for most of the session). Once that is in the crash log: no DSP hotword for the Google app
            # in this guest (RECORD_AUDIO_HOTWORD ignore, kept in its app ops; SoundTriggerHelper then starts no
            # recognition) and the app stopped so it attaches again under that rule.
            # 0.5.47 (Galaxy A17 MediaTek dcea6a06, 0.5.46): the same on MediaTek. The Google model (115700 bytes)
            # failed in mtk_load_sound_model (IOCTL VOW_SET_SPEAKER_MODEL ERR) and the audio HAL died right after,
            # about every minute (22 audioserver deaths; Telegram stopped responding waiting for audio, then the
            # guest system died). Its HAL leaves no tombstone, so the error line in the main log is the sign.
            hw=""
            if [ ! -f /data/oneos_hotword_off.log ]; then
                if logcat -d -b crash 2>/dev/null | grep -q "(vts_load_sound_model+"; then hw=vts_load_sound_model
                elif logcat -d -b main -s sound_trigger_hw_default:E 2>/dev/null | grep -q "VOW_SET_SPEAKER_MODEL ERR"; then hw=mtk_load_sound_model
                fi
            fi
            if [ -n "$hw" ]; then
                hotword_off "$hw"
                # 0.5.63 (A34 MediaTek Pixel 18 a4c78f34): and from now on the 30 s re-check, which puts it off again
                # when the assistant role or the voice interaction service comes back (17 more deaths there without it).
                KALAMA_HW=1
                echo "$(date +%T) audio HAL died loading a voice wake-up model ($hw): Hey Google DSP hotword off for $g ($o)" | tee /data/oneos_hotword_off.log
            fi
            # 0.4.60: no hand-over after registration. Every guest framework is not
            # Samsung, and Samsung audioserver killed it (Invalid usage 1005; 0.4.59
            # Pixel reports 2c9c6419, 630e5625, 7fe453b5: a sound model Samsung sound
            # trigger HAL refused made the guest reboot that HAL five times, the
            # hand-over followed and system_server died, back to One UI after 60 s).
            # From the fifth death within 2 minutes, a pause before each restart.
            if [ $r -ge 4 ]; then
                d=$(( (r - 3) * 10 )); [ $d -gt 60 ] && d=60
                echo "$(date +%T) guest audioserver $why $((r + 1)) times within 2 minutes; restart in ${d}s (no hand-over)"
                sleep $d
                now=$(date +%s); last=$now
            fi
            # 0.5.07: the vendor audio HAL fresh first, as at the switch. The QTI AIDL
            # HAL kept the dead audioserver streams open ("port config id 39 already
            # has a stream opened on it"), so the new one got no output and the rest
            # of the session had no sound at all (S25 Ultra Pixel a18ecab9; A34
            # HyperOS c16c8f15: sound broke after a soft restart).
            # (hs: the HAL services that were running, stopped above before the kill)
            if [ -n "$hs" ]; then
                for s in $hs; do setprop ctl.stop $s; done
                sleep 1
                for s in $hs; do setprop ctl.start $s; done
                sleep 1
                echo "$(date +%T) audio HAL services restarted for the new audioserver: $hs"
            fi
            (as_rtprio; exec /system/bin/audioserver) > /dev/null 2>&1 & as=$!; miss=0; r=$((r + 1))
            echo "$(date +%T) guest audioserver $why, restarted as $as"
            ( n=0; while [ $n -lt 30 ] && [ "$(owner)" != "$as" ]; do sleep 2; n=$((n + 1)); done; unsusp; rechal ) &
        done' sh "$AS_PID" </dev/null >> /data/audio_keeper.log 2>&1 &
fi

# Voice calls (run 32): a call on SIM 2 connected with no audio either way
# while media played. all.log 13:16:53: GsmCdmaCallTracker [1] OFFHOOK, and
# AHAL_Telephony_QTI "switchAudioMode: new call state is ACTIVE for vsid
# VSID_1", voice graph "..._VSID_VSID_DEFAULT". Samsung's HAL starts the voice
# session on the VSID that g_call_sim_slot last chose (Telephony::
# updateSecVSID: 0x01 -> VSID_1 0x11C05000, 0x02 -> VSID_2 0x11DC5000; VSID_1
# until told), and One UI's audioserver sends it right before every
# setMode(IN_CALL) (run 29: "CallStateManager: getCallSetParamByGuard:
# g_call_sim_slot=0x01"). ColorOS's audioserver never does, so the ADSP ran
# SIM 1's voice session while the modem had the call on SIM 2. Tell the HAL
# through the guest AudioFlinger's setParameters (IAudioFlingerService
# transaction 18 in this image's audioflinger-aidl-cpp.so). While idle: the
# ringing SIM, else the SIM of the last call (kept in /data/oneos_call_slot).
# An outgoing call reaches the HAL (Telecom's setMode) before the phone
# reports OFFHOOK, and the HAL skips a plain 0x01/0x02 while a call runs in
# IN_CALL mode, so a call already on the wrong VSID gets 0x10, the HAL's own
# swap (stop and restart the voice session on the other VSID). The HAL's own
# log (its current pid only) says which VSID it is on; call_audio.log keeps
# the decisions. ONEOS_GUEST_CALL_SIM=0 leaves the HAL alone.
# Run 33: call_audio.log stayed empty and all five calls ran on VSID_1 (SIM 1
# fine; SIM 2 silent, not even ringback; all.log 14:53:32, 14:53:59, 14:55:47)
# because the keeper above had dropped guest_audio.flag at 14:41:31 (see
# there), so this loop skipped every turn. From hal.so: updateSecVSID only
# stores 0x01/0x02 in mCurVSID while idle, and switchAudioMode copies that
# into the call at setMode(IN_CALL); during a call in IN_CALL mode it logs
# "skip to change vsid to VSID_n during call" and does nothing; 0x10
# (SIM_FORCE_UPDATE) needs a running call and restarts it on the OTHER VSID.
# Telecom setMode reached the HAL 16-20 ms either side of OFFHOOK, so an
# outgoing call on the other SIM always starts wrong: it gets 0x10 at once,
# and only once (a second one would swap back).
# OneOS: only with a vendor audio HAL that has both g_call_sim_slot and
# updateSecVSID (read from the F8U HAL only), looked up first in the vendor
# audio libraries the way oneos_switch.sh greps the sysinput HAL; without
# them the loop logs that and stops. ONEOS_GUEST_CALL_SIM=2 skips the look.
# Run 43 (Pixel): every SIM 2 call in runs 41-43 ran on VSID_1 and was silent
# both ways. AudioFlinger returned OK, but the HAL never logged "configured
# g_call_sim_slot": Pixel's libaudiohal@aidl hands unknown keys to
# IModule.setVendorParameters only through an IHalAdapterVendorExtension, and
# with ro.audio.ihaladaptervendorextension_enabled=false (guest_props.sh, run
# 38) it has none and drops them without a log line. One UI's and ColorOS's
# QTI audioservers load that extension (libaudiohalvendorextn.so) in-process,
# which is why ColorOS's keys arrived (run 34). So unless the property is true
# the keeper sends the key straight to the shared HAL (IModule/default
# transaction 34) with the parcel that extension builds, and checks every send
# against the HAL's own log. The path is checked as soon as the HAL is known
# (af: once the guest audioserver has registered; nothing goes out on a path
# that is not ready), before any call; when it is not delivered the keeper
# switches path once, and only on an idle 0x01/0x02 (never a 0x10), after a
# second look for a late HAL line. ONEOS_GUEST_CALL_SIM_VIA=af|hal
# forces the first path (af: through the guest AudioFlinger).
# call_audio.log grows across sessions and its lines carry the time only (run
# 44's capture still had a session of 09:07 before run 44's): a dated line
# first.
if [ -f /data/guest_audio.flag ] && [ "${ONEOS_GUEST_CALL_SIM:-1}" != 0 ]; then
    echo "=== $(date '+%F %T') session" >> /data/call_audio.log
    $BB sh -c 'bb=$1
        if [ "$2" != 2 ]; then
            # 0.5.07: the search reads every vendor audio library and took a whole
            # core for about three minutes at each start (F8U, 11-14); its answer
            # changes only with the vendor, so it is kept per vendor build.
            fp=$(getprop ro.vendor.build.fingerprint); cache=/data/oneos_call_audio.cache
            lib=""; cached=0
            if [ -n "$fp" ] && [ -f "$cache" ] && [ "$(sed -n 1p "$cache")" = "$fp" ]; then
                lib=$(sed -n 2p "$cache"); cached=1
                [ -z "$lib" ] || [ -f "$lib" ] || { lib=""; cached=0; }
            fi
            if [ $cached = 0 ]; then
                for f in $(grep -l -s -F g_call_sim_slot /vendor/lib64/*audio*.so /vendor/lib64/hw/*audio*.so /vendor/bin/hw/*audio* 2>/dev/null); do
                    grep -q -s -F updateSecVSID "$f" && { lib=$f; break; }
                done
                [ -z "$fp" ] || printf "%s\n%s\n" "$fp" "$lib" > "$cache"
            else
                echo "$(date +%T) vendor audio library search: cached for this vendor build"
            fi
            if [ -z "$lib" ]; then
                # 0.5.40, the Galaxy S24 Ultra (the newer Qualcomm audio HAL, "AHAL: AudioVoice"; ColorOS
                # e9377958: a call on SIM 2 started on VSID_1 0x11C05000 and was silent): that HAL takes
                # the Qualcomm voice keys, "vsid=<session>;call_state=<1 inactive, 2 active>", read
                # together (AudioVoice::VoiceSetParameters). During a call on SIM slot 2 the session
                # moves to VSID_2 0x11DC5000 (started first, then VSID_1 stopped); the HAL ends both
                # when the mode goes back to normal. Through the guest AudioSystem (OneOSAudioParam).
                q=$(grep -l -s -F VoiceSetParameters /vendor/lib64/*audio*.so /vendor/lib64/hw/*audio*.so /vendor/bin/hw/*audio* 2>/dev/null | head -n 1)
                if [ -z "$q" ] || ! grep -q -s -F call_state "$q" || ! grep -q -s -F vsid "$q"; then
                    echo "$(date +%T) no vendor audio library has g_call_sim_slot and updateSecVSID: SIM slot loop off"
                    exit 0
                fi
                echo "$(date +%T) Qualcomm voice keys (vsid, call_state) in $q: SIM slot 2 calls moved to VSID_2"
                qset() { /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "$1" 2>&1 | tr -s " \n" " " | head -c 100; }
                moved=""
                while true; do
                    sleep 1
                    [ -f /data/guest_audio.flag ] || continue
                    st=$(dumpsys telephony.registry 2>/dev/null | $bb awk -F= "/^ *Phone Id=/ { p = \$2 } /^ *mCallState=/ { print p \":\" \$2 }")
                    off=""
                    for e in $st; do [ "${e#*:}" = 2 ] && off=${e%:*}; done
                    if [ -z "$off" ]; then
                        [ -z "$moved" ] || echo "$(date +%T) call ended (VSID_2 session closes with the normal mode)"
                        moved=""; continue
                    fi
                    [ "$off" = 1 ] && [ -z "$moved" ] || continue
                    moved=1
                    echo "$(date +%T) call on SIM slot 1 (SIM 2): vsid=299651072;call_state=2 -> $(qset "vsid=299651072;call_state=2"); vsid=297816064;call_state=1 -> $(qset "vsid=297816064;call_state=1")"
                    sleep 1
                    logcat -d -t 200 -s AHAL 2>/dev/null | $bb grep -E "UpdateCalls|VoiceSetParameters" | tail -n 3
                done
            fi
            echo "$(date +%T) audio HAL keys found in $lib"
        fi
        # How g_call_sim_slot reaches the HAL (run 43): af through the guest
        # AudioFlinger, whose libaudiohal forwards vendor keys only through
        # the QTI vendor extension (property true: ColorOS, run 34), or hal
        # straight to IModule/default. $3 is ONEOS_GUEST_CALL_SIM_VIA.
        ve=$(getprop ro.audio.ihaladaptervendorextension_enabled)
        case $3 in
            af|hal) via=$3; why="ONEOS_GUEST_CALL_SIM_VIA" ;;
            *) if [ "$ve" = true ]; then via=af; else via=hal; fi; why="ro.audio.ihaladaptervendorextension_enabled=${ve:-unset}" ;;
        esac
        first=$via; tried=""; probed=""
        # Which library gives the HAL qti.audio.core.VString (the ext type
        # below), and whether the HAL could check the caller uid (the keeper
        # is root, an audioserver 1041). Audio libraries only: boot is busy.
        vt=$(grep -l -s -F qti.audio.core.VString /vendor/lib64/*audio*.so /vendor/lib64/hw/*audio*.so 2>/dev/null | head -n 2 | tr "\n" " "); vt=${vt% }
        uc=$([ -n "$lib" ] && grep -c -s -F AIBinder_getCallingUid "$lib")
        echo "$(date +%T) g_call_sim_slot path $via first ($why; extension service:$(service check android.media.audio.IHalAdapterVendorExtension/default 2>&1 | cut -d: -f2))"
        # Run 44: true (the image value) kept SCO closed; guest_props.sh now
        # leaves it out for Pixel guests, so unset is what a call needs.
        sm=$(getprop bluetooth.sco.managed_by_audio)
        echo "$(date +%T) VString in: ${vt:-none}; AIBinder_getCallingUid in the HAL: ${uc:-?}; bluetooth.sco.managed_by_audio=${sm:-unset}"
        # IModule.setVendorParameters is transaction 34 (BpModule in the
        # image android.hardware.audio.core-V4-ndk.so). The parcel is the one
        # the QTI extension builds, the layout ColorOS sent in run 34:
        # count 1, non-null 1, VendorParameter {size, String16 id, non-null 1,
        # holder stability 1 (VINTF, the only one the HAL reads), holder size,
        # String16 qti.audio.core.VString, VString {size, String16 value}},
        # then async false. Each size counts its own 4 bytes; s16 is the size
        # of a String16 (length, UTF-16 with a NUL, padded to 4). For 0x10 the
        # data after the interface token is 136 bytes, sizes 124, 72 and 20.
        s16() { echo $((4 + (${#1} * 2 + 5) / 4 * 4)); }
        send() {
            if [ "$1" = hal ]; then
                vs=$((4 + $(s16 "$2"))); hs=$(($(s16 qti.audio.core.VString) + vs)); ps=$((4 + $(s16 g_call_sim_slot) + 12 + hs))
                service call android.hardware.audio.core.IModule/default 34 i32 1 i32 1 i32 $ps s16 g_call_sim_slot i32 1 i32 1 i32 $hs s16 qti.audio.core.VString i32 $vs s16 "$2" i32 0 2>&1
            else
                { /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "g_call_sim_slot=$2" || service call media.audio_flinger 18 i32 0 s16 "g_call_sim_slot=$2"; } 2>&1
            fi | tr -s " \n" " " | head -c 100 | $bb sed "s/ *\$//"
        }
        # Delivered when the last "configured g_call_sim_slot" line of the
        # HAL (its current pid) changed: its timestamp makes it unique, while
        # a count can stay the same as the log buffer rotates (all.log runs at
        # about 700 lines a second). A line can reach logd late, so a send is
        # called lost only after a second look 1 s later: a late line taken
        # for the other path would switch to a path that drops the key.
        seen() { logcat -d --pid="$hp" -s AHAL_SecModulePrimary 2>/dev/null | $bb grep -F "configured g_call_sim_slot" | tail -n 1; }
        got() { a=$(seen); [ -n "$a" ] && [ "$a" != "$b" ]; }
        dlv() { sleep 0.5; got || { sleep 1; got; }; }
        # af needs the guest audioserver, which registers late (run 30).
        ready() { [ "$1" = hal ] || service check media.audio_policy 2>/dev/null | $bb grep -q ": found"; }
        other() { if [ "$1" = hal ]; then echo af; else echo hal; fi; }
        # Returns 1 when nothing was sent (no flag, no HAL pid, path not
        # ready yet), so the caller tries again on a later turn.
        setp() {
            [ -f /data/guest_audio.flag ] && [ -n "$hp" ] && ready $via || return 1
            b=$(seen); r=$(send $via "$1")
            if dlv; then ok="HAL got it"; else ok="HAL NEVER got it"; fi
            w=$(hal); echo "$(date +%T) g_call_sim_slot=$1 via $via ($2): $r; $ok; HAL state ${w:-none}"
            # Switch path once, and only on an idle 0x01 or 0x02, which set
            # the same VSID however often they come. Never resend a 0x10
            # swap: a late first copy plus a second one would swap back.
            [ "$ok" = "HAL got it" ] || [ "$1" = 0x10 ] || [ -n "$tried" ] || ! ready "$(other $via)" || {
                tried=1; via=$(other $via)
                b=$a; r=$(send $via "$1")
                if dlv; then w=$(hal); echo "$(date +%T) g_call_sim_slot=$1 again via $via: $r; HAL got it, path $via from now on; HAL state ${w:-none}"; return 0; fi
                echo "$(date +%T) g_call_sim_slot=$1 again via $via: $r; HAL NEVER got it on either path, staying on $first"
                via=$first
                logcat -d --pid="$hp" -t 400 2>/dev/null | $bb grep -i -E "vendor|parcel|g_call" | tail -n 4
            }
            return 0
        }
        # What the HAL log (its current pid) said last: A1/A2 a call runs on
        # VSID_1/2 (a 0x10 swap counts at once, its updateCalls lines can
        # come later), I1/I2 idle and the next call starts on VSID_1/2,
        # empty if nothing yet. mCurVSID is logged only when it changes.
        hal() {
            [ -n "$hp" ] || return
            logcat -d --pid="$hp" -s AHAL_Telephony_QTI 2>/dev/null | $bb grep -o -E "INACTIVE -> ACTIVE vsid:VSID_[12]|ACTIVE -> INACTIVE vsid:VSID_[12]|change vsid to VSID_[12] by|mCurVSID to VSID_[12]" | tail -n 1 | $bb sed -e "s/^INACTIVE.*_\([12]\)\$/A\1/" -e "s/^change.*_\([12]\) by\$/A\1/" -e "s/^[Am].*_\([12]\)\$/I\1/"
        }
        cur=""; last=$(cat /data/oneos_call_slot 2>/dev/null); call=""; n=0; hp=""; on=""
        echo "$(date +%T) started, last call on SIM slot ${last:-none}"
        while true; do
            sleep 2
            if [ -f /data/guest_audio.flag ]; then f=1; else f=0; fi
            [ "$f" = "$on" ] || { on=$f; echo "$(date +%T) guest_audio.flag $([ $f = 1 ] && echo present, watching calls || echo gone, idle)"; }
            [ $f = 1 ] || continue
            # A restarted HAL starts over on VSID_1.
            h=$(dumpsys --pid android.hardware.audio.core.IModule/default 2>/dev/null | tr -dc 0-9)
            [ "$h" = "$hp" ] || { echo "$(date +%T) audio HAL pid ${h:-none}"; hp=$h; cur=""; }
            # The path check (run 43), once, as soon as the HAL is known and
            # before any call: the SIM of the last call (the idle send below
            # would come first anyway), else 0x01, which a restarted HAL is on.
            [ -n "$probed" ] || [ -z "$hp" ] || ! ready $via || {
                probed=1
                if [ -n "$last" ]; then setp 0x0$((last + 1)) "path check, last call was on SIM slot $last" && cur=$last
                else setp 0x01 "path check, VSID_1 as the HAL starts"; fi
            }
            st=$(dumpsys telephony.registry 2>/dev/null | $bb awk -F= "/^ *Phone Id=/ { p = \$2 } /^ *mCallState=/ { print p \":\" \$2 }")
            [ -n "$st" ] || continue
            ring=""; off=""
            for e in $st; do
                case ${e#*:} in 1) ring=${e%:*} ;; 2) off=${e%:*} ;; esac
            done
            if [ -z "$off" ]; then
                call=""; n=0; t=${ring:-$last}
                if [ -n "$t" ] && [ "$t" != "$cur" ]; then
                    if [ -n "$ring" ]; then setp 0x0$((t + 1)) "SIM slot $t ringing"; else setp 0x0$((t + 1)) "last call was on SIM slot $t"; fi && cur=$t
                fi
                continue
            fi
            [ "$call" = "$off" ] || { call=$off; n=0; }
            [ $n -ge 3 ] && continue
            n=$((n + 1)); want=$((off + 1)); s=$(hal)
            case $s in
                ?$want) ;;
                A?) setp 0x10 "call on SIM slot $off runs on VSID_${s#A}" && n=3; sleep 0.5; s=$(hal) ;;
                *) setp 0x0$want "call on SIM slot $off, HAL ${s:-silent}"; sleep 0.5; s=$(hal) ;;
            esac
            echo "$(date +%T) call on SIM slot $off: HAL ${s:-?}"
            [ "${s#?}" = "$want" ] && n=3
            [ $n -ge 3 ] || continue
            last=$off; echo "$off" > /data/oneos_call_slot
            if [ "${s#?}" = "$want" ]; then cur=$off; else cur=""; fi
        done' sh "$BB" "${ONEOS_GUEST_CALL_SIM:-1}" "${ONEOS_GUEST_CALL_SIM_VIA:-}" </dev/null >> /data/call_audio.log 2>&1 &
fi

# MediaTek Bluetooth audio HALs close the whole A2DP session when AudioFlinger
# closes its short format-probe output.  The real output opens a few
# milliseconds later, but its port is already DISABLED and every start fails
# until Bluetooth is restarted.  This is visible as an active A2DP device
# together with AHAL_BluetoothAudioPort's "state=DISABLED failure" — a
# MediaTek-only log tag, so a Qualcomm or Exynos phone can never fire this
# watchdog.  The Galaxy A15/A16 4G (Helio G99 / MT6789) are the
# device-confirmed cases and the same HAL generation ships on the other
# MediaTek Galaxy phones, so arm the whole MediaTek family and let the exact
# signature below decide.  Match the family across the four SoC properties,
# not ro.soc.model alone: builds leave it empty or suffix it (MT6789V/CD),
# Samsung reports it uppercase while the platform and hardware names are
# lowercase, and boards like the A25/A33 put universalNNNN/s5eNNNN on
# ro.board.platform/ro.hardware instead.  Restart Bluetooth after that exact
# first-boot failure and retry once if the replacement session is also
# consumed by the probe.  Do not touch deliberate disconnects or a session
# which started normally.  ONEOS_GUEST_BT_RECOVER=0 disables it.
bt_soc="$(getprop ro.board.platform)$(getprop ro.hardware)$(getprop ro.soc.manufacturer)$(getprop ro.soc.model)"
case "$bt_soc" in
    *mt[0-9]*|*MT[0-9]*|*[Mm]edia[Tt]ek*) bt_mtk=1 ;;
    *) bt_mtk= ;;
esac
if [ "$bt_mtk" = 1 ] && [ "${ONEOS_GUEST_BT_RECOVER:-1}" = 1 ]; then
    cat > /data/oneos_bt_recover.sh <<'BTRECOVEREOF'
#!/system/bin/sh
LOG=/data/oneos_bt_recover.log
start=$(date +%s)
echo "=== $(date '+%F %T') MediaTek A2DP first-session recovery" >> "$LOG"
i=0
while [ $i -lt 300 ]; do
    sleep 1
    bad=$(logcat -d -v epoch -T "$start.000" -s 'AHAL_BluetoothAudioPort:*' '*:S' 2>/dev/null |
        grep -F 'session_type=A2DP_SOFTWARE_ENCODING_DATAPATH' |
        grep -F 'state=DISABLED failure' | tail -n 1)
    if [ -n "$bad" ] && dumpsys bluetooth_manager 2>/dev/null | grep -q '<- ACTIVE'; then
        echo "$(date +%T) active A2DP session disabled by the probe output" >> "$LOG"
        attempt=1
        while [ $attempt -le 2 ]; do
            attempt_start=$(date +%s)
            echo "$(date +%T) Bluetooth recovery attempt $attempt/2" >> "$LOG"
            cmd bluetooth_manager disable >> "$LOG" 2>&1
            # The stack boots slowly on some ROMs (HyperOS's wait-for-state timed
            # out before it reached OFF or ON, and the earbuds' auto-reconnect
            # then bound to the half-initialized stack, whose A2DP session never
            # came up: Galaxy A15 HyperOS, sound dead after every recovery; a
            # slow manual restart with long pauses brought it back). Poll each
            # state over long timeouts and settle after ON, so the earbuds'
            # auto-reconnect binds to a fully initialized stack.
            btoff=1; n=0
            while [ $n -lt 30 ]; do
                sleep 1
                if dumpsys bluetooth_manager 2>/dev/null | grep -q '^  State:  *OFF$'; then btoff=0; break; fi
                n=$((n + 1))
            done
            echo "$(date +%T) stack OFF after ${n}s (reached $((1 - btoff)))" >> "$LOG"
            cmd bluetooth_manager enable >> "$LOG" 2>&1
            bton=1; n=0
            while [ $n -lt 45 ]; do
                sleep 1
                if dumpsys bluetooth_manager 2>/dev/null | grep -q '^  State:  *ON$'; then bton=0; break; fi
                n=$((n + 1))
            done
            sleep 8
            echo "$(date +%T) stack ON after ${n}s (reached $((1 - bton))); settled 8s for the earbuds' auto-reconnect" >> "$LOG"
            waited=0
            while [ $waited -lt 25 ]; do
                sleep 1
                if logcat -d -v epoch -T "$attempt_start.000" -s 'AHAL_BluetoothAudioPort:*' '*:S' 2>/dev/null |
                   grep -F 'session_type=A2DP_SOFTWARE_ENCODING_DATAPATH' | grep -q 'state=STARTED'; then
                    echo "$(date +%T) replacement A2DP session STARTED on attempt $attempt (stack reached: OFF=$((1 - btoff)) ON=$((1 - bton)))" >> "$LOG"
                    exit 0
                fi
                waited=$((waited + 1))
            done
            echo "$(date +%T) replacement A2DP session not STARTED after attempt $attempt (stack reached: OFF=$((1 - btoff)) ON=$((1 - bton)))" >> "$LOG"
            attempt=$((attempt + 1))
        done
        echo "$(date +%T) A2DP recovery exhausted after 2 attempts" >> "$LOG"
        exit 0
    fi
    i=$((i + 1))
done
echo "$(date +%T) no disabled active A2DP session in 300 s" >> "$LOG"

case "${ONEOS_PROFILE:-}" in gta9|gta9wifi|gta11wifi) ;; *) exit 0 ;; esac
# Second watch: APM error=1 path (gta9/gta9wifi MT8781).
# AudioPolicyManager logs "APM failed to make available A2DP device error=1"
# and active_a2dp_devices stays empty even though A2DP is CONNECTED.
# Send A2dpSuspended=false to AudioFlinger at every connect to wake the port.
af_suspend_false() {
    service call media.audio_flinger 18 i32 0 s16 "A2dpSuspended=false" 2>&1 | \
        tr -s " \n" " " | head -c 60
}
# Watch AudioService BluetoothActiveDeviceChanged (fires after APM setDeviceConnectionState).
# The HAL-level "connected BT A2DP Out Device" fires too early -- the port is
# still DISABLED when we send A2dpSuspended=false. AudioService's
# BluetoothActiveDeviceChanged fires after setDeviceConnectionState, which is
# exactly when the port needs to be re-enabled. Wait 600ms then send.
start2=$(date +%s)
while [ $(( $(date +%s) - start2 )) -lt 600 ]; do
    sleep 1
    conn=$(logcat -d -v epoch -T "$start2.000" -s AudioSvc.DevInventory:I 2>/dev/null |         grep "setBluetoothActiveDevice" | grep "state=2" | tail -n 1)
    if [ -n "$conn" ]; then
        sleep 1
        r=$(af_suspend_false)
        echo "$(date +%T) A2DP active device (state=2): sent A2dpSuspended=false -> $r" >> "$LOG"
        start2=$(date +%s)
    fi
done
echo "$(date +%T) A2DP connect watch ended (600 s)" >> "$LOG"
BTRECOVEREOF
    /system/bin/sh /data/oneos_bt_recover.sh < /dev/null > /dev/null 2>&1 &
    echo "[Pivoted Root] MediaTek A2DP first-session recovery armed (/data/oneos_bt_recover.log)"
else
    rm -f /data/oneos_bt_recover.sh
fi

# ColorOS system daemons that its init would start on demand ("interface aidl"
# in cotad.rc / defrag.rc). The host's init refuses ctl.interface_start for
# services it does not know, and oplus-services waits for them.
for d in "/system_ext/bin/cotad" "/system_ext/bin/oplus_defrag"; do
    [ -x "$d" ] || continue
    "$d" > /dev/null 2>&1 &
    echo "[Pivoted Root] $(basename "$d") PID: $!"
done
# One UI 9.5's image tag database (Samsung's "kumiho", imgtagdbserver.rc: "interface aidl imgtagdbserver",
# disabled, user system_kumiho_tag). The phones' One UI 9 has no such service, so its init refused every
# ctl.interface_start, and Google Messages waited for it in a loop: once a second for the whole session,
# three refused starts a second (A36 beta 3, 12-17: 1422 in the log buffer). Started here as the image's
# init would. ONEOS_GUEST_IMGTAGDB=0 leaves it.
if [ "${ONEOS_GUEST_IMGTAGDB:-1}" = 1 ] && [ -x /system/bin/imgtagdbserver ] && [ -f /system/etc/init/imgtagdbserver.rc ] &&
   [ -z "$(getprop init.svc.imgtagdbserver)" ] && [ -n "$BB" ] && [ -x "$BB" ] &&
   grep -q '^system_kumiho_tag:' /system/etc/passwd 2>/dev/null; then
    mkdir -p /data/system/kumiho_imgtagdb && chown system_kumiho_tag:system_kumiho_tag /data/system/kumiho_imgtagdb &&
        chmod 700 /data/system/kumiho_imgtagdb
    $BB setsid $BB setuidgid system_kumiho_tag /system/bin/imgtagdbserver > /dev/null 2>&1 < /dev/null &
    echo "[Pivoted Root] imgtagdbserver PID: $! (One UI's init has no such service)"
fi

# Overlay idmaps. idmap2 refuses the GSI's product overlays because framework-res
# does not declare the targeted resources as overlayable, so OMS ends up with no
# idmap at all and silently ignores every overlay: gesture navigation never
# applies (navbar stays 3-button) and the SystemUI accent overlays do nothing.
# Build the nav-bar idmap ourselves, before zygote can cache the empty overlay.
NAV_IDMAP="/data/resource-cache/system@product@overlay@NavigationBarModeGestural@NavigationBarModeGesturalOverlay.apk@idmap"
NAV_OV="/system/product/overlay/NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk"
mkdir -p /data/resource-cache
if [ ! -s "$NAV_IDMAP" ] && [ -f "$NAV_OV" ]; then
    echo "[Pivoted Root] Generating gesture-nav overlay idmap..."
    /system/bin/idmap2 create --target-apk-path /system/framework/framework-res.apk \
        --overlay-apk-path "$NAV_OV" --idmap-path "$NAV_IDMAP" --ignore-overlayable \
        > /data/idmap.log 2>&1 \
        && chmod 644 "$NAV_IDMAP" && chown system:system "$NAV_IDMAP" \
        && echo "[Pivoted Root] idmap OK ($(wc -c < "$NAV_IDMAP") bytes)" \
        || echo "[Pivoted Root] idmap FAILED: $(head -n1 /data/idmap.log 2>/dev/null)"
fi

# Newly installed apps have no data directories (the guest has no installd), and
# zygote kills their first launch with "Failed to mount /data_mirror/...". This
# sweep creates them while the guest runs, so Play Store/Aurora installs become
# launchable within ~15 s.
if [ -x /system/bin/setsid ]; then
    setsid /system/bin/sh /data/local/tmp/app_storage_loop.sh < /dev/null > /dev/null 2>&1 &
else
    /system/bin/sh /data/local/tmp/app_storage_loop.sh < /dev/null > /dev/null 2>&1 &
fi
echo "[Pivoted Root] App storage sweeper started..."


# Fresh netd for the guest. The DNS resolver lives in the host's netd and
# hands IDnsResolver.getUnstableInterface() to AID_SYSTEM only once; One UI's
# system_server took it at boot, so the guest's ConnectivityService died with
# "Already called by AID_SYSTEM". netd's rc has "onrestart restart zygote":
# oneos_switch.sh's loop stops the host zygote again, and the stale
# zygote sockets are removed just below, before the guest's launcher binds
# its own. Wifi is already down while the guest boots.
echo "[Pivoted Root] Restarting the host netd for a fresh DNS resolver..."
# 0.5.79 test 11 (S22 Ultra on kernel 5.10, abhera d74dc369): guest_prepare.sh bound a copy of the tethering module's
# libnetd_updatable.so with its 5.15 rule read as 5.10, yet netd still aborted on that rule, from a library with
# another BuildId than the one patched. netd is started by One UI's init (pid 1): what it and this script see, and
# which file netd maps, are logged here (kernels 5.10 to 5.14 only).
case "$(uname -r)" in 5.1[0-4].*) NKC=1 ;; *) NKC=0 ;; esac
if [ $NKC = 1 ]; then
    for f in /apex/com.android.tethering/lib64/libnetd_updatable.so /apex/com.android.tethering@*/lib64/libnetd_updatable.so; do
        [ -f "$f" ] || continue
        echo "[Pivoted Root] netd kernel check: here $f $($BB stat -L -c '%d:%i %s' "$f" 2>/dev/null) md5 $($BB md5sum "$f" 2>/dev/null | cut -c1-12); init $($BB stat -L -c '%d:%i %s' "/proc/1/root$f" 2>/dev/null) md5 $($BB md5sum "/proc/1/root$f" 2>/dev/null | cut -c1-12)"
    done
    echo "[Pivoted Root] netd kernel check: init's root $($BB readlink /proc/1/root), namespaces here $($BB readlink /proc/self/ns/mnt) init $($BB readlink /proc/1/ns/mnt)"
    ( k=0; seen=""
      while [ $k -lt 300 ]; do
          for np in $(pidof netd); do
              m=$($BB grep -m 1 netd_updatable /proc/$np/maps 2>/dev/null)
              [ -n "$m" ] || continue
              case " $seen " in *" $np "*) continue ;; esac
              seen="$seen $np"
              echo "[Pivoted Root] netd kernel check: netd $np maps: $m; ns $($BB readlink /proc/$np/ns/mnt)"
          done
          [ $(echo $seen | wc -w) -ge 2 ] && break
          k=$((k + 1)); sleep 0.05
      done ) &
fi
setprop ctl.restart netd
n=0
while [ $n -lt 50 ]; do
    case "$(getprop init.svc.zygote)" in running|restarting) setprop ctl.stop zygote 2>/dev/null || true ;; esac
    [ "$(getprop init.svc.netd)" = running ] && service check dnsresolver 2>/dev/null | grep -q ": found" && break
    n=$((n + 1)); sleep 0.2
done
echo "[Pivoted Root] netd: $(getprop init.svc.netd), dnsresolver: $(service check dnsresolver 2>/dev/null | cut -d: -f2) after $((n / 5))s"
setprop ctl.stop zygote 2>/dev/null || true
[ -n "$(getprop init.svc.zygote_secondary)" ] && setprop ctl.stop zygote_secondary 2>/dev/null || true
setprop ctl.stop bootanim 2>/dev/null || true
sleep 1


# Fresh GNSS HAL for the guest. The One UI app com.qualcomm.location holds the
# HAL A-GPS callback (vendor.qti.gnss ILocAidlAGnss.setCallbackExt), and libgnss
# keeps the callback with the higher priority (GnssAdapter::initAgpsCommand,
# cbPriority), so the IAGnss callback the guest sets at boot was ignored. That
# app died with One UI (run 34 16:28:34.332 IAGnssCallback died) and the guest
# image has none (IZatManager: IzatService not installed), so every SUPL data
# request went nowhere: 16:34:19.116 requestATL, Peer has gone, 15 s later
# LocSvc_Agps timeout. GPS ran without assistance and Weather gave up after
# 57 s four times. A restarted HAL has no callbacks until the guest sets its
# own. gnss_service has no onrestart actions and the return reboots anyway.
# ONEOS_GUEST_GNSS_RESTART=0 leaves the HAL alone.
if [ "${ONEOS_GUEST_GNSS_RESTART:-1}" != 0 ] && [ -n "$(getprop init.svc.gnss_service)" ]; then
    echo "[Pivoted Root] Restarting the vendor GNSS HAL (A-GPS callback for the guest)..."
    setprop ctl.restart gnss_service
    n=0
    while [ $n -lt 25 ]; do
        sleep 0.2; n=$((n + 1))
        [ "$(getprop init.svc.gnss_service)" = running ] && service check android.hardware.gnss.IGnss/default 2>/dev/null | grep -q ": found" && break
    done
    echo "[Pivoted Root] gnss_service: $(getprop init.svc.gnss_service), pid $(getprop init.svc_debug_pid.gnss_service) after $((n / 5))s"
else
    # Exynos phones (S.LSI: gpsd and an AIDL HAL, Galaxy Z Flip7 report 16e735f2)
    # have no gnss_service, so nothing above ran and the takeover log said
    # nothing: name the GNSS services that do run (property reads only).
    gnss_svcs=$(getprop | grep -iE '^\[init\.svc\.[^]]*(gnss|gps)' | sed 's/^\[init\.svc\.\([^]]*\)\]: \[\([^]]*\)\]$/\1=\2/' | tr '\n' ' ')
    echo "[Pivoted Root] GNSS HAL not restarted (no gnss_service, or ONEOS_GUEST_GNSS_RESTART=0); GNSS services: ${gnss_svcs:-none}"
fi

# OneOS: the guest's own idmap2d for the whole session (its overlay manager no
# longer asks host init to start One UI's, which cannot see the guest's
# partitions; switcher/patches/guest_own_idmap.py).
# idmap2d is lazy like artd (below): it exits when idle, and the next overlay request then had servicemanager
# ask One UI's init, which started One UI's idmap2d in One UI's namespace and /data. Android 18 preview on the A36
# (12-05): "service 'idmap' died", then the guest's own idmaps unreadable ("failed to parse idmap header"), no
# themes, and the face HAL camera overlay never applied (Settings opened the camera itself, face enrolment broke).
# So it runs again 0.2 s after every exit, for the whole session, as artd does. The idmaps a One UI daemon may
# have left in the guest's resource cache go first; the overlay manager makes them again at boot (the overlays,
# .frro files included, stay). ONEOS_GUEST_IDMAP_KEEP=0: the single start of before.
rm -f /data/oneos_idmap_stop
find /data/resource-cache -maxdepth 1 -name '*@idmap' -delete 2>/dev/null
if [ "${ONEOS_GUEST_IDMAP_KEEP:-1}" = 1 ]; then
    $BB sh -c '
        while [ ! -f /data/oneos_idmap_stop ]; do
            /system/bin/idmap2d
            sleep 0.2
        done' </dev/null >> /data/idmap2d.log 2>&1 &
else
    /system/bin/idmap2d > /data/idmap2d.log 2>&1 &
fi
n=0
while [ $n -lt 25 ] && [ -z "$(dumpsys --pid idmap 2>/dev/null | tr -dc 0-9)" ]; do
    n=$((n + 1)); sleep 0.2
done
IDMAP_PID=$(dumpsys --pid idmap 2>/dev/null | tr -dc 0-9)
echo "[Pivoted Root] idmap2d: the guest's, kept running (servicemanager's idmap: ${IDMAP_PID:-none yet}, $(readlink /proc/${IDMAP_PID:-0}/exe 2>/dev/null || echo 'exe unknown'))"
# The guest's own artd (guest_prepare.sh: whenever the guest's ART payload is mounted).
# artd is lazy: it exits when nothing holds it, so it runs again 0.2 s later,
# before servicemanager would ask init for One UI's. The loop ends with the guest
# (return_to_oneui.sh kills this namespace) or at /data/oneos_artd_stop.
if [ -f /data/oneos_guest_artd ] && [ -x /apex/com.android.art/bin/artd ]; then
    rm -f /data/oneos_artd_stop
    $BB sh -c '
        while [ ! -f /data/oneos_artd_stop ]; do
            /apex/com.android.art/bin/artd
            sleep 0.2
        done' </dev/null >> /data/artd.log 2>&1 &
    n=0
    while [ $n -lt 25 ] && [ -z "$(dumpsys --pid artd 2>/dev/null | tr -dc 0-9)" ]; do
        n=$((n + 1)); sleep 0.2
    done
    ARTD_PID=$(dumpsys --pid artd 2>/dev/null | tr -dc 0-9)
    echo "[Pivoted Root] artd: the guest's (servicemanager's artd: ${ARTD_PID:-none yet}, $(readlink /proc/${ARTD_PID:-0}/exe 2>/dev/null || echo 'exe unknown'))"
else
    echo "[Pivoted Root] artd: One UI's (guest_prepare.sh chose it: no guest ART payload, or ONEOS_GUEST_ARTD=0)"
fi
if [ -f /data/guest_media.flag ]; then
    echo "[Pivoted Root] media.player: $(service check media.player 2>/dev/null | cut -d: -f2), media.resource_manager: $(service check media.resource_manager 2>/dev/null | cut -d: -f2)"
fi

# The guest vold names, last before the guest framework starts (see above).
if [ "$VOLD_NAME" = gvld ]; then
    why=$(host_vold_lost)
    [ "$(svc_pid gvld)" = "$VOLD_PID" ] || why="servicemanager's gvld is pid '$(svc_pid gvld)', not the guest vold's $VOLD_PID"
    if [ -n "$why" ]; then
        echo "[Pivoted Root] FATAL: $why. Not starting the guest."
        exit 1
    fi
    echo "[Pivoted Root] Before zygote: gvld is the guest vold's ($VOLD_PID); vold One UI's ($HOST_VOLD), android.system.vold.IVold/default $(vdef)"
fi

# Forced JIT zygote (run 44). OneLineage's zygote_exec always passed
# -Xforcejitzygote, and so did ours: ART then ignores the image's own AOT boot
# image (/system/framework/arm64/boot*.art/.oat/.vdex, built with the image
# for its ART module and framework jars), compiles the boot class path in
# memory at every zygote start (run 44: dex2oat64 --compiler-filter=verify
# --oat-location=/nonx/arm64/boot.oat, 1.4 s, 3.4 s CPU) and runs framework
# code JIT-compiled only, in every guest process. zygote_exec (zygote_launcher.c)
# passes the flag only with ONEOS_GUEST_JIT_ZYGOTE=1. Up to 0.4.75 that was
# the default for ColorOS guests (oplus-services.jar). 0.4.76: 0 for every
# guest. The owner's Fold in ColorOS 17 (11-10, "too hot on any OS"): no
# process had one .oat/.odex/.art mapped, the switch took the skin from 40 to
# 57.7 C in a minute (system_server 200% CPU, SystemUI 97%), and a trial
# odrefresh in the running guest built its boot image in 10 s; a guest tool
# then started on 0.05 s of CPU instead of 0.26 s. The odrefresh step below
# builds that boot image; without one ART compiles the boot class path in
# memory, as with the flag.
case "${ONEOS_GUEST_JIT_ZYGOTE:-}" in
    0|1) JIT_WHY="ONEOS_GUEST_JIT_ZYGOTE=$ONEOS_GUEST_JIT_ZYGOTE" ;;
    *)
        [ -n "${ONEOS_GUEST_JIT_ZYGOTE:-}" ] && echo "[Pivoted Root] ONEOS_GUEST_JIT_ZYGOTE=$ONEOS_GUEST_JIT_ZYGOTE is not 0 or 1: the default"
        ONEOS_GUEST_JIT_ZYGOTE=0; JIT_WHY="default" ;;
esac
export ONEOS_GUEST_JIT_ZYGOTE
if [ "$ONEOS_GUEST_JIT_ZYGOTE" = 1 ]; then
    echo "[Pivoted Root] zygote: -Xforcejitzygote ($JIT_WHY): boot class path compiled in memory, framework JIT only"
else
    # Whether ART can take that image: besides the jars' checksums (the image's
    # own jars, art_payload.img and i18n_payload.img from the image's APEXes)
    # it checks the boot oat's apex-versions (the image's build: "/" for each
    # factory module) against the versions /apex/apex-info-list.xml gives the
    # boot class path's modules. guest_prepare.sh copies One UI's list there
    # when the set has no clean_apex_info_list.xml, and an updated One UI ART
    # module makes ART reject the image (run 44's guest app_process tools:
    # "ValidateApexVersions found APEX versions mismatch ... Oat file:
    # '//////', Runtime: '/1792624397/..."). The zygote then compiles the boot
    # class path in memory, as with the flag. Read only.
    UPD=$(awk 'BEGIN { RS = "<" } /^apex-info[[:space:]]/ && /moduleName="com\.android\.(art|i18n)"/ && /isActive="true"/ && /isFactory="false"/ {
        m = $0; sub(/.*moduleName="/, "", m); sub(/".*/, "", m); printf "%s ", m }' /apex/apex-info-list.xml 2>/dev/null)
    BOOT_OATS=$(ls /system/framework/arm64/boot*.oat 2>/dev/null | wc -l)
    if [ -n "$UPD" ]; then
        echo "[Pivoted Root] zygote: the image's boot image ($JIT_WHY, $BOOT_OATS oat files), but /apex/apex-info-list.xml has ${UPD}as updated: ART will reject it (APEX versions) and compile the boot class path in memory"
    else
        echo "[Pivoted Root] zygote: the image's boot image ($JIT_WHY): $BOOT_OATS oat files in /system/framework/arm64, no updated ART or i18n module in /apex/apex-info-list.xml"
    fi
fi

case "$(getprop init.svc.zygote)" in running|restarting) setprop ctl.stop zygote 2>/dev/null || true; sleep 0.3 ;; esac
echo "[Pivoted Root] Cleaning stale sockets..."
rm -f /dev/socket/zygote /dev/socket/usap_pool_primary 2>/dev/null || true

# HyperOS starts its "rust" packages (the launcher with Recents, Weather; their
# code is a Flutter library, the APK has no dex) through hyos_spawner, a
# zygote-like server its own init starts with "socket hyos_spawner stream 0660
# root system" once zygote runs and rust.runtime_active=1. One UI's init has
# no such service: with the rust path off (0.4.16) zygote started the launcher
# with no code, and it died 1008 times in 4 minutes (sixth HyperOS run). Start
# it here with its socket (socket_exec, the HyperOS set's), as root with the
# socket for group system like the image's rc. guest_props.sh set the two
# properties HyperOS's init would (rust.runtime_version, rust.runtime_active=1),
# and the return sweeps the spawner with the other guest processes.
if [ -x /system_ext/bin/hyos_spawner ] && [ -x /data/socket_exec ]; then
    rm -f /dev/socket/hyos_spawner
    # RUST_BACKTRACE: S26 Ultra HyperOS 6a6f1a40, the launcher died at each start (GLOBAL_RUNTIME not set) after the
    # spawner's "panicked at src/app.rs:163:35 ... unwrap() on a None value"; the backtrace names what was missing.
    RUST_BACKTRACE=1 /data/socket_exec hyos_spawner /system_ext/bin/hyos_spawner /system_ext/bin --spawner --start-spawner-server \
        </dev/null >/data/hyos_spawner.log 2>&1 &
    echo "[Pivoted Root] hyos_spawner PID: $! (socket /dev/socket/hyos_spawner)"
fi

# Samsung Camera's working folder /data/sec/camera for the camera's uid
# (guest_prepare.sh makes it when the app's data folder is already there). On a
# stage where the camera never ran, the guest's package manager makes that
# folder during boot: the folder is made then, before anyone opens the camera.
# Without it the camera's post-processing fails ("can't create secureDirectory")
# and the picture is lost (0.4.58 report f794c15d). Five minutes at most.
if [ -f /data/oneos_samcam ] && [ ! -L /data/sec ]; then
    ONEOS_BB="$BB" $BB sh -c '
        i=0
        while [ $i -lt 300 ]; do
            for d in /data/user/0/com.sec.android.app.camera /data/user_de/0/com.sec.android.app.camera; do
                [ -d "$d" ] && [ ! -L "$d" ] || continue
                u=$(stat -c %u "$d" 2>/dev/null)
                [ -n "$u" ] && [ "$u" -ge 10000 ] || continue
                if [ "$(stat -c %u /data/sec/camera 2>/dev/null)" = "$u" ]; then echo "$(date +%T) /data/sec/camera is already the camera uid $u"; exit 0; fi
                [ -L /data/sec/camera ] && { echo "/data/sec/camera is a link: left alone"; exit 1; }
                mkdir -p /data/sec/camera && chown 0:0 /data/sec && chmod 771 /data/sec &&
                    chown "$u:$u" /data/sec/camera && chmod 2770 /data/sec/camera &&
                    "$ONEOS_BB" chcon -R u:object_r:app_data_file:s0 /data/sec 2>/dev/null
                echo "$(date +%T) /data/sec/camera made for the camera (uid $u, from $d)"
                exit 0
            done
            i=$((i + 1)); sleep 1
        done
        echo "$(date +%T) no Samsung Camera data folder after 300 s: /data/sec/camera not made"
    ' </dev/null >> /data/sec_camera.log 2>&1 &
fi
# Grant Gallery Bridge (OneOSGalleryStub, com.sec.android.gallery3d) READ_MEDIA_* permissions
# after boot completes so existing /data partitions receive them even without fresh XML setup.
if [ -f /data/oneos_samcam ]; then
    $BB sh -c '
        i=0
        while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
        sleep 2
        if timeout 10 pm path com.sec.android.gallery3d 2>/dev/null | grep -q OneOSGalleryStub; then
            timeout 10 pm grant com.sec.android.gallery3d android.permission.READ_MEDIA_IMAGES 2>/dev/null || true
            timeout 10 pm grant com.sec.android.gallery3d android.permission.READ_MEDIA_VIDEO 2>/dev/null || true
            echo "$(date +%T) granted READ_MEDIA_IMAGES/VIDEO to OneOSGalleryStub (com.sec.android.gallery3d)" >> /data/sec_camera.log
        fi
    ' </dev/null >/dev/null 2>&1 &
fi
# The guest's settings provider can appear before the UI Activator. Read and
# write these settings only after confirming the provider is in this namespace.
FOLD_CONTINUE=0
FOLD8_TASKBAR=0
FOLD8_RESTORE_DEX_HOME=0
if [ "$(cat /data/oneos_fold_mode 2>/dev/null)" = layout ] && [ "${ONEOS_GUEST_FOLD_CONTINUE:-1}" = 1 ]; then
    FOLD_CONTINUE=1
fi
if { [ "${ONEOS_PROFILE:-}" = f8 ] && [ "$(getprop ro.product.model)" = SM-F971B ] || [ "${ONEOS_PROFILE:-}" = f8u ] ||
     case "${ONEOS_PROFILE:-}:$(getprop ro.product.model)" in tab-*:*|*:SM-X510|*:SM-X516*) true ;; *) false ;; esac; } &&
   grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' /system/build.prop &&
   [ ! -e /data/.oneui95-fold8-taskbar ] && [ ! -L /data/.oneui95-fold8-taskbar ]; then
    FOLD8_TASKBAR=1
fi
# Restore the narrow live launcher recovery once the running services JAR
# prevents the inactive internal display from starting SecondaryLauncher.
if case "${ONEOS_PROFILE:-}" in f8|f8u) true ;; *) false ;; esac && [ -f /data/.oneui95-fold8-secondary-home-temporary ] &&
   [ ! -L /data/.oneui95-fold8-secondary-home-temporary ] &&
   [ "$($BB sha256sum /system/framework/services.jar | cut -d' ' -f1)" = "7f68fa1c2f4c384c2a79ceeedd76f0aebb70eff5447979b878d9fe42cbb64159" ]; then
    FOLD8_RESTORE_DEX_HOME=1
fi
if [ "$FOLD_CONTINUE" = 1 ] || [ "$FOLD8_TASKBAR" = 1 ] || [ "$FOLD8_RESTORE_DEX_HOME" = 1 ]; then
    if [ -e /system/framework/oplus-services.jar ]; then
        FOLDN=continue_using_apps_when_folded
        FOLDV=1
    else
        FOLDN=fold_lock_behavior_setting
        FOLDV=stay_awake_on_fold_key
    fi
    $BB sh -c '
        fold_continue=$1
        fold_setting=$2
        fold_value=$3
        fold8_taskbar=$4
        restore_dex_home=$5
        self=$(readlink /proc/self/ns/mnt)
        i=0
        while [ "$i" -lt 2000 ]; do
            provider=$(timeout 2 dumpsys --pid settings 2>/dev/null | tr -dc 0-9)
            if [ -n "$self" ] && [ -n "$provider" ] && [ "$(readlink /proc/$provider/ns/mnt 2>/dev/null)" = "$self" ]; then
                if [ "$restore_dex_home" = 1 ]; then
                    package_manager=$(timeout 2 dumpsys --pid package 2>/dev/null | tr -dc 0-9)
                    if [ "$package_manager" = "$provider" ] &&
                       timeout 5 pm default-state --user 0 com.sec.android.app.launcher/com.honeyspace.dexservice.SecondaryLauncher; then
                        rm -f /data/.oneui95-fold8-secondary-home-temporary
                    else
                        i=$((i + 1))
                        sleep 0.3
                        continue
                    fi
                fi
                if [ "$fold_continue" = 1 ]; then
                    cur=$(timeout 5 settings get system "$fold_setting" 2>/dev/null)
                    case "$fold_setting:$cur" in
                        continue_using_apps_when_folded:1|continue_using_apps_when_folded:2|fold_lock_behavior_setting:stay_awake_on_fold_key|fold_lock_behavior_setting:sleep_on_fold_key|fold_lock_behavior_setting:selective_stay_awake_key) ;;
                        *) timeout 5 settings put system "$fold_setting" "$fold_value" 2>/dev/null ;;
                    esac
                    echo "$(date +%T) $fold_setting: $cur -> $(timeout 5 settings get system "$fold_setting" 2>/dev/null) (guest provider $provider)"
                fi
                # Samsung reports availability by display and posture itself.
                # Set the user preference once; subsequent choices are kept.
                if [ "$fold8_taskbar" = 1 ] && timeout 5 settings put global task_bar 1 &&
                   [ "$(timeout 5 settings get global task_bar 2>/dev/null)" = 1 ]; then
                    : > /data/.oneui95-fold8-taskbar
                    echo "$(date +%T) Fold8 taskbar enabled for this stage"
                fi
                exit 0
            fi
            i=$((i + 1))
            sleep 0.3
        done
        echo "$(date +%T) the guest settings provider did not answer"
    ' oneos-fold-settings "$FOLD_CONTINUE" "$FOLDN" "$FOLDV" "$FOLD8_TASKBAR" "$FOLD8_RESTORE_DEX_HOME" </dev/null >> /data/fold_setting.log 2>&1 &
    echo "[Pivoted Root] Fold preferences will be applied when the guest settings provider answers (/data/fold_setting.log)"
fi
# Samsung's Live Notifications developer setting belongs to the guest user.
# 0.5.57 (owner: "enable the hidden features in the beta like the nowbar"): every One UI 9.5 guest, not only the
# Fold8/F8U and the Tabs. ONEOS_GUEST_NOWBAR=0 leaves it.
if [ "${ONEOS_GUEST_NOWBAR:-1}" = 1 ] &&
   grep -qxE 'ro.build.version.oneui=905[0-9][0-9]' /system/build.prop 2>/dev/null; then
    $BB sh -c '
        key=enable_notification_nowbar_test
        self=$(readlink /proc/self/ns/mnt)
        i=0
        while [ "$i" -lt 120 ]; do
            pid=$(timeout 2 dumpsys --pid settings 2>/dev/null | tr -dc 0-9)
            if [ -n "$self" ] && [ -n "$pid" ] &&
               [ "$(readlink "/proc/$pid/ns/mnt" 2>/dev/null)" = "$self" ] &&
               { [ "$(timeout 5 settings --user 0 get secure "$key" 2>/dev/null)" = 1 ] ||
                 timeout 5 settings --user 0 put secure "$key" 1 2>/dev/null; } &&
               [ "$(timeout 5 settings --user 0 get secure "$key" 2>/dev/null)" = 1 ]; then
                echo "[Pivoted Root] Now Bar notification test mode enabled for guest user 0"
                exit 0
            fi
            i=$((i + 1))
            sleep 1
        done
        echo "[Pivoted Root] Could not enable Now Bar test mode in the guest Settings provider"
    ' </dev/null &
fi
# vivo OriginOS's glass (real-time blur): SystemUI's material SDK
# (com.spacesystem.materialsdk.Material.resolveGlassSetting) and its plugins
# draw glass only when system setting realtime_blur_state is 1, reading 0 when
# it is unset; vivo's first boot sets it, the guest's never did (tenth run:
# "isGlassEffectEnabled realtimeBlurState=0", no blur anywhere). Set once, only
# while unset (a 0 the user chose in Settings stays); the SDK watches the
# setting. ONEOS_GUEST_VIVO_BLUR=0 leaves it alone.
if [ -e /system/framework/vivo-services.jar ] && [ "${ONEOS_GUEST_VIVO_BLUR:-1}" = 1 ]; then
    # Asked straight: during the session the only settings service is the guest's
    # (One UI's system_server is stopped); a call before it is up fails and is
    # retried. (Matching its pid through dumpsys --pid never succeeded on vivo's
    # build, runs 12 and 13: the setting stayed unset.)
    $BB sh -c "
        i=0
        while [ \$i -lt 600 ]; do
            cur=\$(timeout 5 settings get system realtime_blur_state 2>/dev/null)
            case \"\$cur\" in
                null) timeout 5 settings put system realtime_blur_state 1 2>/dev/null
                      echo \"\$(date +%T) realtime_blur_state: unset -> \$(timeout 5 settings get system realtime_blur_state 2>/dev/null)\"; exit 0 ;;
                0|1) echo \"\$(date +%T) realtime_blur_state: \$cur (set already, left)\"; exit 0 ;;
            esac
            i=\$((i + 1)); sleep 1
        done
        echo \"\$(date +%T) realtime_blur_state: the guest's settings service did not answer in 10 minutes\"
    " </dev/null >> /data/vivo_blur.log 2>&1 &
    echo "[Pivoted Root] vivo glass: realtime_blur_state=1 if unset, once the guest's settings provider answers (/data/vivo_blur.log)"
fi
# vivo's transition animation server (vivonrtservice, "vivo_nrt_service"): vivo's
# launcher runs its app open and close animations in it (com.bbk.launcher2's
# AnimationServer). vivo's init starts it (class core, user system) once
# persist.vivo.nrtservice is true; the guest has no init of its own, so it never ran:
# "AnimationServer: Service.INSTANCE is null", and every launch from or return to
# home waited about 2 s for an animation that never played (tenth CN run). Started
# here as system, again if it exits, until the namespace ends (the return) or
# /data/oneos_nrt_stop. It talks to SurfaceFlinger only (libgui), and its one vivo
# node (/sys/rsc/rsc_svp) is missing on a Samsung kernel. ONEOS_GUEST_VIVO_NRT=0
# leaves it off.
if [ -x /system/bin/vivonrtservice ] && [ "${ONEOS_GUEST_VIVO_NRT:-1}" = 1 ]; then
    rm -f /data/oneos_nrt_stop
    ONEOS_BB="$BB" $BB sh -c '
        n=0
        while [ ! -f /data/oneos_nrt_stop ] && [ $n -lt 30 ]; do
            $ONEOS_BB setuidgid system /system/bin/vivonrtservice
            echo "$(date +%T) vivonrtservice exited ($?)"
            n=$((n + 1)); sleep 1
        done' </dev/null >> /data/vivo_nrt.log 2>&1 &
    echo "[Pivoted Root] vivo transition animations: vivonrtservice started as system (/data/vivo_nrt.log)"
fi
# vivo's setup skipped (guest_prepare.sh hides vivo's setup wizard, ONEOS_GUEST_VIVO_SETUP
# unset): guest_prepare.sh seeds the provisioned keys only into settings files that
# exist, and a fresh /data has none before its first boot. Without them the guest
# stays "not provisioned" (no notifications or quick settings) with no wizard to
# finish it. Set once the guest's settings service answers, only where not 1.
if [ -e /system/framework/vivo-services.jar ] && [ "${ONEOS_GUEST_VIVO_SETUP:-0}" != 1 ]; then
    $BB sh -c "
        i=0
        while [ \$i -lt 600 ]; do
            cur=\$(timeout 5 settings get global device_provisioned 2>/dev/null)
            case \"\$cur\" in
                1|0|null)
                    for kv in 'global device_provisioned' 'secure user_setup_complete' 'secure setup_wizard_has_run'; do
                        set -- \$kv
                        [ \"\$(timeout 5 settings get \$1 \$2 2>/dev/null)\" = 1 ] && continue
                        timeout 5 settings put \$1 \$2 1 2>/dev/null
                        echo \"\$(date +%T) \$1 \$2 -> \$(timeout 5 settings get \$1 \$2 2>/dev/null)\"
                    done
                    exit 0 ;;
            esac
            i=\$((i + 1)); sleep 1
        done
        echo \"\$(date +%T) the guest's settings service did not answer in 10 minutes\"
    " </dev/null >> /data/vivo_setup.log 2>&1 &
    echo "[Pivoted Root] vivo setup: device_provisioned, user_setup_complete, setup_wizard_has_run = 1 where not, once the guest's settings provider answers (/data/vivo_setup.log)"
fi
# 0.5.48 (Z Fold8 F971U 7ec32f30, One UI 9.5 on 0.5.46): on a US carrier phone Samsung's setup wizard goes on
# from its terms page to the US activation flow, a script in com.sec.android.app.setupwizard, which the image
# (S948B, global) does not have: Google's WizardManager logged "Cannot find file: android.resource://
# com.sec.android.app.setupwizard/raw/wizard_script_usa_activation_flow", crashed (NPE in its script loader)
# seven times and the setup never went on ("Settings has stopped"). When that line shows while the guest is
# not set up yet, setup is marked done, both wizards are turned off for this system and HOME is started;
# Google and Samsung accounts are added later in Settings. ONEOS_GUEST_SUW_KEEP=1 leaves it as it is.
if grep -q '^ro.build.version.oneui=' /system/build.prop 2>/dev/null && [ "${ONEOS_GUEST_SUW_KEEP:-0}" != 1 ]; then
    $BB sh -c "
        i=0
        while [ \$i -lt 240 ]; do
            sleep 5; i=\$((i + 1))
            p=\$(timeout 5 settings get global device_provisioned 2>/dev/null); u=\$(timeout 5 settings get secure user_setup_complete 2>/dev/null)
            [ \"\$p:\$u\" = 1:1 ] && exit 0
            logcat -d -b main -s WizardManager:E 2>/dev/null | grep -q 'Cannot find file: android.resource://com.sec.android.app.setupwizard/' || continue
            for kv in 'global device_provisioned' 'secure user_setup_complete' 'secure setup_wizard_has_run'; do
                set -- \$kv
                timeout 5 settings put \$1 \$2 1 2>/dev/null
            done
            for pk in com.google.android.setupwizard com.sec.android.app.SecSetupWizard; do
                timeout 10 pm disable-user --user 0 \$pk >/dev/null 2>&1 && echo \"\$(date +%T) \$pk turned off\"
            done
            timeout 10 am start -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1
            echo \"\$(date +%T) US activation flow missing from this image: setup marked done (device_provisioned=\$(timeout 5 settings get global device_provisioned 2>/dev/null)), home started\"
            exit 0
        done
    " </dev/null >> /data/oneos_suw.log 2>&1 &
    echo "[Pivoted Root] One UI setup watch: a missing US activation flow ends the setup at home (/data/oneos_suw.log)"
fi
# 0.5.74 (A16 4G R3221, A34 47ff7743): ColorOS's location service on a MediaTek Galaxy crash-looped all session
# (every 20-40 s; 17861 crashes in one A34 day: CPU, heat, battery, launcher lag after start). OplusLocationService
# takes the MediaTek geofence path when Build.HARDWARE matches mt[0-9]* (its ConfigUtil), and MtkGeofenceManager
# binds AolExtraService, whose AolExtraJni loads libaol_jni.oplus.so: an OPPO MediaTek library no Snapdragon ColorOS
# image ships ("dlopen failed ... not found" on its NetlinkThread). 0.5.70's ro.vendor.mtk_geofence_support=0 only
# changes the fence type mask, not that bind. With the service off, bindService returns false and the rest of the
# geofence keeps running. Off once the package manager answers; ONEOS_GUEST_MTK_AOL=1 leaves it on.
if [ -e /system/framework/oplus-services.jar ] && [ "${ONEOS_GUEST_MTK_AOL:-0}" != 1 ] &&
   getprop ro.hardware | grep -q '^mt[0-9]*$' &&
   ! ls /system/system_ext/lib64/libaol_jni.oplus.so /system/lib64/libaol_jni.oplus.so >/dev/null 2>&1; then
    $BB sh -c "
        c=com.oplus.location/com.oplus.location.geofence.mtk.aol.AolExtraService
        i=0
        while [ \$i -lt 120 ]; do
            sleep 2; i=\$((i + 1))
            timeout 10 pm path com.oplus.location >/dev/null 2>&1 || continue
            if timeout 10 pm disable \$c >/dev/null 2>&1; then
                echo \"\$(date +%T) \$c turned off (MediaTek AOL geofence; libaol_jni.oplus.so not in this image)\"
            else
                echo \"\$(date +%T) \$c could not be turned off\"
            fi
            exit 0
        done
        echo \"\$(date +%T) the guest's package manager did not answer in 4 minutes\"
    " </dev/null >> /data/oneos_aol.log 2>&1 &
    echo "[Pivoted Root] ColorOS on MediaTek: AolExtraService off once the package manager answers (/data/oneos_aol.log)"
fi
# Test build 8 had an event-driven keeper (inotifyd on the guest's opens and
# closes, the touchscreens held all session): the guest never showed a close
# there, so it armed late or not at all and double tap stopped working (owner,
# 11-06 18:40). This is build 6's keeper, which worked, polling every 0.1 s
# (was 0.25 s) to arm sooner after the screen goes dark.
# Double tap to wake (Pixel on the Z Fold8 Ultra, 0.4.59 test: none). On a
# Galaxy the touch IC sees the double tap itself, in its low-power mode, and
# reports it as KEY_WAKEUP on the touchscreen's own input device. One UI puts it
# there (its logcat and kernel log in One UI, 11-06): its input manager keeps
# the touchscreen open and, through Samsung's sysinput HAL, writes the panel's
# display state to /sys/class/sec/tspN/enabled, "1,0" then "1,1" as the panel
# goes off (the IC enters low-power mode on the first) and "2,0" then "2,1" as
# it comes on (it leaves it on the second), and set_fold_state,0|1 to
# tspN/cmd on every fold. A guest does neither: its InputReader closes the
# touchscreen while the panel is off, so the tap goes to nobody. This keeper
# does One UI's part for the panel in use: when it goes off, it holds that
# touchscreen open, writes "1,0" and "1,1", and on KEY_WAKEUP wakes the guest
# (cmd input keyevent WAKEUP; not during a call, when the screen is off for the
# proximity sensor); when the panel comes on, it writes "2,0" and "2,1" and
# lets go. It writes "on" only to a touchscreen it put in low-power mode
# (/data/oneos_dt2w_armed.<tsp>; the return does the same for one left so).
# A panel is off when its DSI connector says dpms Off and its backlight is 0
# (an AOD panel counts as on: no double tap on AOD yet); the fold state
# follows the lit panel. From the end of the boot animation; ends with the
# guest. ONEOS_GUEST_DT2W=0 turns it off, =1 on for every guest.
# ColorOS was left alone up to build 105 ("double tap works there"). It does
# not (owner, 11-10, Z Fold8 Ultra): its gesture needs OPPO's touch HAL; on a
# Galaxy nobody writes the IC's enabled node when ColorOS sleeps (kernel log of
# that session: not one enabled_store while it slept, the cover IC went on
# reporting plain touches), so the IC never reports KEY_WAKEUP. Build 106 kept
# only the IC of a panel that is off by its dpms. ColorOS shows its clock for
# about 7 s after every sleep with the panel still on (display state
# DOZE_SUSPEND, dpms On), so the double tap came 8 s late (dt2w.log against
# power_screen_state of that session: asleep 11:44:11, armed 11:44:19) and
# never with the clock set to always. Now every Oplus guest is kept, on every
# phone (owner: the ColorOS builds on the S25 and S26 series behave the same),
# and every guest sleep arms the IC in use, panel lit or not, as on a vivo
# image. On a fold a panel is off by its dpms alone, and the lid switch tells
# which panel is in use after a fold made with the screen off.
# 0.5.62: One UI's Dolby choice for OneOSSoundFx on every phone, not only those with Samsung's amplifier node (the
# block below needs it; S25 EvoX davide 128107 on 0.5.61: still Auto and pumping). Auto becomes Music; One UI's off
# stays off. The OneOS app's Sound page (its own file) and a hand-written /data/oneos_dolby.conf win.
# Without a recorded One UI choice (oneos_host_dolby not written): on, Music, never Auto.
if [ "${ONEOS_GUEST_SAMSUNG_AUDIO:-1}" = 1 ]; then
    he=$(sed -n 's/.*dolby_enable=\([0-9]*\).*/\1/p' /data/oneos_host_dolby 2>/dev/null | head -n 1)
    hp=$(sed -n 's/.*dolby_profile=\([0-9]*\).*/\1/p' /data/oneos_host_dolby 2>/dev/null | head -n 1)
    { [ -z "$hp" ] || [ "$hp" = 0 ]; } && hp=2
    [ "$he" = 0 ] || he=1
    case "${ONEOS_PROFILE:-}" in gta9|gta9wifi|gta11wifi) he=0; hp=5 ;; esac
    if [ ! -f /data/user/0/com.fahadali.oneos.guest/files/oneos_sound.conf ] &&
       { [ ! -f /data/oneos_dolby.conf ] || grep -q "^# OneOS: One UI" /data/oneos_dolby.conf; }; then
        printf '# OneOS: One UI s Dolby (Auto as Music)\nenable=%s\nprofile=%s\n' "$he" "$hp" > /data/oneos_dolby.conf
        chmod 644 /data/oneos_dolby.conf
        echo "[Pivoted Root] Dolby for OneOSSoundFx: enable=$he profile=$hp (One UI's choice, Auto as Music)"
    else
        echo "[Pivoted Root] Dolby: the OneOS app's Sound page or a hand-written file decides, left as it is"
    fi
fi
# Samsung's audio settings that One UI's sound service sends and no other system knows (0.5.21; A36
# ColorOS 11-18: the speaker "70 % of One UI" with them, quieter and duller without): Samsung's Dolby
# on with the Auto profile and its volume leveler (g_effect_dolby_*, as One UI sends them), and the
# speaker amplifier's temperature every 10 s (g_hw_speaker_amp_temp_spk/_rcv; One UI sends 28-37 C
# from the phone's temperature: without it the amplifier's protection never got a reading, sysfs
# audio/amp ready -1). The battery temperature stands in for it. Only where the amplifier node
# exists (a Samsung smart amp); ONEOS_GUEST_SAMSUNG_AUDIO=0 leaves it out. Log: /data/oneos_sec_audio.log.
if [ "${ONEOS_GUEST_SAMSUNG_AUDIO:-1}" = 1 ] && [ -d /sys/devices/virtual/audio/amp ] && [ -f /data/oneos_edm_stub.dex ]; then
    ONEOS_BB="$BB" $BB sh -c '
        BB=$ONEOS_BB
        log() { echo "$(date +%T) $*" >> /data/oneos_sec_audio.log; }
        param() { /system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam "$1" 2>&1 | tail -n 1; }
        i=0
        while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
        sleep 10
        if [ -f /data/oneos_audio_rt ] && grep -q "^ro.build.version.oneui=" /system/build.prop 2>/dev/null; then
            log "One UI guest: leaving Dolby and volume leveler to SoundAlive"
        else
            # 0.5.59 + local hybrid: follow One UI Dolby on/off & profile, keeping volume_leveler=-1.
            he=$(sed -n "s/.*dolby_enable=\([0-9]*\).*/\1/p" /data/oneos_host_dolby 2>/dev/null | head -n 1)
            hp=$(sed -n "s/.*dolby_profile=\([0-9]*\).*/\1/p" /data/oneos_host_dolby 2>/dev/null | head -n 1)
            # 0.5.61 (S25 EvoX davide R1860: volume swells and dips with Dolby Auto, fine with Music; S24U short videos):
            # Auto becomes Music. And the same choice goes to OneOSSoundFx, which applies its own config after this
            # (default Auto): /data/oneos_dolby.conf, unless the user set Dolby on the OneOS app s Sound page (its own
            # file wins there) or wrote that file by hand (no OneOS mark in it).
            [ -z "$hp" ] || [ "$hp" = 0 ] && hp=2
            if [ "$he" = 0 ]; then
                for kv in g_effect_dolby_enable=0 g_effect_dolby_profile=5; do log "$(param $kv) (One UI has Dolby off)"; done
            else
                he=1
                for kv in g_effect_dolby_enable=1 g_effect_dolby_profile=$hp g_effect_dolby_volume_leveler=-1; do log "$(param $kv)"; done
            fi
            uc=/data/user/0/com.fahadali.oneos.guest/files/oneos_sound.conf
            if [ ! -f "$uc" ] && { [ ! -f /data/oneos_dolby.conf ] || grep -q "^# OneOS: One UI" /data/oneos_dolby.conf; }; then
                printf "# OneOS: One UI s Dolby (Auto as Music)\nenable=%s\nprofile=%s\n" "$he" "$hp" > /data/oneos_dolby.conf
                chmod 644 /data/oneos_dolby.conf
                log "OneOSSoundFx config: enable=$he profile=$hp (from One UI)"
            fi
        fi
        last=""
        while :; do
            t=$(cat /sys/class/power_supply/battery/temp 2>/dev/null)
            case "$t" in ""|*[!0-9-]*) t=300 ;; esac
            t=$((t / 10))
            [ $t -ge 10 ] && [ $t -le 70 ] || t=30
            if [ -z "$last" ] || [ $((t - last)) -ge 2 ] || [ $((last - t)) -ge 2 ]; then
                r1=$(param g_hw_speaker_amp_temp_spk=$t); param g_hw_speaker_amp_temp_rcv=$t >/dev/null
                [ -n "$last" ] || log "amp temperature: $r1"
                last=$t
            fi
            sleep 30
        done
    ' </dev/null >/dev/null 2>&1 &
fi
# Stereo speakers (0.5.33; S24 FE ColorOS 0.5.32, tester: "sound is not stereo"): on Galaxy phones whose second
# speaker is the earpiece, One UI's own audioserver powers that speaker's amplifier for media
# (libaudioflinger's AudioFlinger::DualSpkControl::setAmpPower -> the stream key
# l_dual_speaker_amp_left_power_enable=true/false on the speaker output; it starts at false). A guest's
# audioserver has no DualSpkControl, so the earpiece amplifier stayed off and media played from the bottom
# speaker only (the output itself is 2-channel). Sent here to every guest output on the speaker once the
# guest's audio is up, and again whenever the HAL opens a speaker output or someone turns the amplifier off;
# never during a call (One UI's own rule takes the earpiece speaker out by the proximity sensor then). Only
# where the vendor audio libraries know the key (the S24 FE's Exynos HAL does; the A36's does not).
# ONEOS_GUEST_DUAL_SPK=0 leaves it out. Log: /data/oneos_sec_audio.log.
if [ "${ONEOS_GUEST_DUAL_SPK:-1}" = 1 ] && [ -f /data/oneos_edm_stub.dex ]; then
    ONEOS_BB="$BB" $BB sh -c '
        BB=$ONEOS_BB
        log() { echo "$(date +%T) stereo: $*" >> /data/oneos_sec_audio.log; }
        K=l_dual_speaker_amp_left_power_enable
        lib=$($BB grep -l -s "$K" /vendor/lib64/hw/*.so /vendor/lib64/*.so /apex/com.android.hardware.audio*/lib64/*.so /apex/com.android.hardware.audio*/lib64/hw/*.so 2>/dev/null | head -n 1)
        [ -n "$lib" ] || { log "the vendor audio libraries have no $K: not needed"; exit 0; }
        i=0
        while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
        send() {
            cs=$(dumpsys telephony.registry 2>/dev/null | $BB grep -m1 -o "mCallState=[0-9]*" | $BB grep -o "[0-9]*$")
            [ "${cs:-0}" = 0 ] || { log "$1: in a call, left alone"; return 0; }
            ios=$(dumpsys media.audio_flinger 2>/dev/null | $BB awk "
                /^Output thread / { io = \"\"; if (match(\$0, /name AudioOut_[0-9A-Fa-f]+/)) io = substr(\$0, RSTART + 14, RLENGTH - 14); next }
                /^ *Output devices:/ && io != \"\" { if (\$0 ~ /SPEAKER/) print io; io = \"\" }" | while read -r h; do echo $((0x$h)); done | $BB sort -un | $BB head -n 16 | $BB tr "\n" "," )
            ios=${ios%,}
            [ -n "$ios" ] || { log "$1: no speaker output yet"; return 1; }
            r=$(/system/bin/sh /data/oneos_genv.sh /system/bin/env CLASSPATH=/data/oneos_edm_stub.dex /system/bin/app_process /system/bin OneOSAudioParam --io "$ios" "$K=true" 2>&1 | tail -n 1)
            log "$(echo "$1: $r" | cut -c1-280)"
        }
        log "earpiece speaker amplifier key in ${lib##*/}"
        n=0
        i=0
        until send start; do sleep 3; i=$((i + 1)); [ $i -lt 40 ] || break; done
        last=0
        # 0.5.34: also at every start of playback on the speaker. DualSpkControl in One UI sends the key to every
        # speaker output each time sound starts (true) and stops (false) (S24 FE report 8d036182, One UI at
        # 16:52:10 and 16:52:21); sent once at the start, stereo came and went with the state the HAL kept
        # (tester: "sometimes stereo works"). The HAL logs the speaker route as the stream starts.
        ahal_pid() {
            pids=$(ps -A -o PID,ARGS 2>/dev/null | $BB awk "\$2 ~ /android\\.hardware\\.audio\\.service|vendor\\.samsung\\.hardware\\.audio|vendor\\.qti\\.hardware\\.audio/ && \$2 !~ /effect/ { print \$1 }" || true)
            set -- $pids
            if [ $# -eq 1 ]; then echo "$1"; fi
        }
        run_stereo_watch() {
            parg=""
            [ -n "$1" ] && parg="--pid=$1"
            logcat -v brief -T 1 $parg -s audio_hw_primary:D audio_hw_playback:D audio_hw_route:I sec_audio_hw:V AHAL:D audio_hw_a2dp_proxy:I AHAL_PrimaryBluetooth:D 2>/dev/null | while IFS= read -r l; do
                pause=1
                case "$l" in
                    *"unroutes to device"*) continue ;;
                    *"$K=false"*) why="amplifier turned off" ;;
                    *open_output_stream*"devices(0x2)"*) why="speaker output opened" ;;
                    *"routes to device(speaker"*) why="playback on the speaker"; pause=0 ;;
                    *A2dpSuspended=true*|*"param_type : 6"*|*a2dp*stop*|*disconnect*0x80*) why="bluetooth a2dp stopped" ;;
                    *) continue ;;
                esac
                now=$($BB date +%s)
                [ $((now - last)) -ge 2 ] || continue
                last=$now
                [ $pause = 0 ] || sleep 1
                if [ "$why" = "playback on the speaker" ]; then send "$why" >/dev/null; n=$((n + 1)); [ $((n % 50)) = 1 ] && log "playback on the speaker: sent $n times so far"; else send "$why"; fi
            done
        }
        while :; do
            hp=$(ahal_pid)
            if [ -n "$hp" ]; then
                ( while kill -0 "$hp" 2>/dev/null; do sleep 15; done; pkill -f "logcat -v brief -T 1 --pid=$hp -s audio_hw_primary" 2>/dev/null || true ) </dev/null >/dev/null 2>&1 &
                wp=$!
                run_stereo_watch "$hp"
                kill "$wp" 2>/dev/null || true
                wait "$wp" 2>/dev/null || true
                kill -0 "$hp" 2>/dev/null && break
                sleep 2
            else
                run_stereo_watch ""
                break
            fi
        done
    ' </dev/null >/dev/null 2>&1 &
fi
# ColorOS Charging Settings bridge (Reverse Wireless PowerShare + Bypass Charging + Wireless Quiet Charging):
# - guest_prepare.sh declares oplus.power.onwirelesscharger.support and oplus.power.wirelesschgwhenwired.support;
# - this daemon registers AppFeatureProvider flags on boot (com.oplus.fullscene_plc_charge.support,
#   os.charge.settings.wirelesscharge.support, os.charge.settings.wirelesschargingcoil.position,
#   oplus.power.onwirelesscharger.support, oplus.power.wirelesschgwhenwired.support) ONLY for nodes present on
#   this Galaxy, and mirrors ColorOS UI switches -> Samsung sec_battery sysfs nodes via SettingsProvider logcat:
#   * wireless_reverse_charging_state + wireless_reverse_battery_level_threshold -> wc_tx_en + wc_tx_stop_capacity
#   * bypass_charge_state + bypass_charge_value -> pass_through (when wired & capacity >= threshold)
#   * low_power_charging_state + slient_mode_type_state (0=Bedtime,1=Always,2=Custom) + Setting_SetTime* -> batt_hv_wireless_pad_ctrl (1=quiet,2=fast)
# ONEOS_GUEST_REVERSE_WIRELESS=0 disables reverse wireless; ONEOS_GUEST_CHARGING_BRIDGE=0 disables bypass/quiet.
# Log: /data/oneos_reverse_wireless.log.
WLS_HW=0
if [ -r /data/oneos_host_wireless ]; then
    [ "$(cat /data/oneos_host_wireless 2>/dev/null)" = 1 ] && WLS_HW=1
else
    for _ps in mfc-charger mfc_charger wpc otg-wpc wireless_charger; do
        [ -d "/sys/class/power_supply/$_ps" ] && { WLS_HW=1; break; }
    done
    if [ "$WLS_HW" = 0 ]; then
        for _dt in /proc/device-tree/battery/battery,wireless_charger_name \
                   /proc/device-tree/*/battery,wireless_charger_name \
                   /proc/device-tree/*/*/battery,wireless_charger_name; do
            [ -r "$_dt" ] || continue
            _wn=$(tr -d '\0\r\n' < "$_dt" 2>/dev/null)
            [ -n "$_wn" ] && [ -d "/sys/class/power_supply/$_wn" ] && { WLS_HW=1; break; }
        done
    fi
    if [ "$WLS_HW" = 0 ]; then
        for _id in /sys/class/power_supply/battery/wc_ic_chip_id /sys/class/power_supply/battery/mfc_fw_ver; do
            [ -r "$_id" ] || continue
            _v=$(tr -d ' \t\r\n' < "$_id" 2>/dev/null)
            _v=${_v#0x}; _v=${_v#0X}
            case "$_v" in ''|*[!0-9A-Fa-f]*) continue ;; esac
            case "$_v" in *[!0]*) WLS_HW=1; break ;; esac
        done
    fi
    if [ "$WLS_HW" = 0 ]; then
        grep -Eq '<SEC_FLOATING_FEATURE_BATTERY_SUPPORT_WIRELESS(_TX|_HV|_WPC|_NIGHT_MODE)?>[Tt][Rr][Uu][Ee]</' \
            /system/etc/floating_feature.xml /vendor/etc/floating_feature.xml 2>/dev/null && WLS_HW=1
    fi
fi
if { [ "${ONEOS_GUEST_REVERSE_WIRELESS:-1}" = 1 ] || [ "${ONEOS_GUEST_CHARGING_BRIDGE:-1}" = 1 ]; } &&
   { [ "$WLS_HW" = 1 ] || [ -w /sys/class/power_supply/battery/pass_through ] || [ -w /sys/class/power_supply/battery/wc_tx_en ] || [ -w /sys/class/power_supply/battery/batt_hv_wireless_pad_ctrl ] || [ -f /data/oneos_battery_soh ]; } &&
   { [ -e /system/framework/oplus-services.jar ] || [ -L /system/framework/oplus-services.jar ]; }; then
    # One UI's own values first, for return_to_oneui.sh to put back exactly (only once per session).
    if [ ! -f /data/oneos_charge_orig ]; then
        _snap_nodes="pass_through"
        [ "$WLS_HW" = 1 ] && _snap_nodes="wc_tx_en wc_tx_stop_capacity pass_through batt_hv_wireless_pad_ctrl"
        for n in $_snap_nodes; do
            v=$(cat /sys/class/power_supply/battery/$n 2>/dev/null)
            case "$v" in ''|*[!0-9]*) ;; *) echo "/sys/class/power_supply/battery/$n $v" ;; esac
        done > /data/oneos_charge_orig
    fi
    cat > /data/oneos_charging_bridge.sh <<'CHGBR'
#!/system/bin/sh
BB=$ONEOS_BB
[ -n "$BB" ] || BB=$(which busybox 2>/dev/null)
RW_EN=${ONEOS_RW_EN:-1}
CB_EN=${ONEOS_CB_EN:-1}
WLS_HW=${ONEOS_WLS_HW:-0}

TX=/sys/class/power_supply/battery/wc_tx_en
STOP=/sys/class/power_supply/battery/wc_tx_stop_capacity
TXID=/sys/class/power_supply/battery/wc_tx_id
TXEV=/sys/class/power_supply/battery/batt_tx_event
IOUT=/sys/class/power_supply/battery/wc_tx_mfc_iout
PT=/sys/class/power_supply/battery/pass_through
WCTRL=/sys/class/power_supply/battery/batt_hv_wireless_pad_ctrl
WC_EN=/sys/class/power_supply/battery/wc_enable
CAP=/sys/class/power_supply/battery/capacity
TEMP=/sys/class/power_supply/battery/temp
STAT=/sys/class/power_supply/battery/status
ONL=/sys/class/power_supply/battery/online

MON_PID=/data/oneos_rtx_mon.pid
MON_BP_PID=/data/oneos_bp_mon.pid
MON_QC_PID=/data/oneos_qc_mon.pid
QC_LAST=/data/oneos_qc_last
AF_URI=content://com.oplus.customize.coreapp.configmanager.configprovider.AppFeatureProvider/app_feature

log() { echo "$(date +%T) $*" >> /data/oneos_reverse_wireless.log; }

kill_pidfile() {
    pf=$1
    if [ -f "$pf" ]; then
        mp=$(cat "$pf" 2>/dev/null)
        case "$mp" in ""|*[!0-9]*) ;; *) kill "$mp" 2>/dev/null ;; esac
        rm -f "$pf"
    fi
}

apply_thresh() {
    [ "$RW_EN" = 1 ] && [ "$WLS_HW" = 1 ] && [ -w "$STOP" ] || return 0
    th=$(timeout 5 settings get system wireless_reverse_battery_level_threshold 2>/dev/null)
    case "$th" in ""|*[!0-9]*) return 0 ;; esac
    [ "$th" -lt 30 ] && th=30
    [ "$th" -gt 90 ] && th=90
    cur_th=$(cat "$STOP" 2>/dev/null)
    [ "$cur_th" = "$th" ] || { echo "$th" > "$STOP" 2>/dev/null && log "stop_capacity -> $th"; }
}

stop_mon() { kill_pidfile "$MON_PID"; }

start_mon() {
    stop_mon
    (
        sec=0
        active_sent=0
        first=1
        while :; do
            if [ "$first" = 1 ]; then
                sleep 3
                sec=$((sec + 3))
                first=0
            else
                sleep 2
                sec=$((sec + 2))
            fi
            cur=$(cat "$TX" 2>/dev/null)
            if [ "$cur" != 1 ]; then
                txev=$(cat "$TXEV" 2>/dev/null); bs=$(cat "$STAT" 2>/dev/null)
                on=$(cat "$ONL" 2>/dev/null); tmp=$(cat "$TEMP" 2>/dev/null)
                cap=$(cat "$CAP" 2>/dev/null); sc=$(cat "$STOP" 2>/dev/null)
                log "hw wc_tx_en=${cur:-?} after ${sec}s (tx_event=${txev:-?} status=${bs:-?} online=${on:-?} temp=${tmp:-?} cap=${cap:-?} stop=${sc:-?}) -> syncing UI off"
                st=$(timeout 5 settings get system wireless_reverse_charging_state 2>/dev/null)
                [ "$st" = 1 ] && timeout 5 settings put system wireless_reverse_charging_state 0 2>/dev/null
                rm -f "$MON_PID"
                exit 0
            fi
            if [ "$active_sent" = 0 ]; then
                txid=$(cat "$TXID" 2>/dev/null); case "$txid" in ""|*[!0-9]*) txid=0 ;; esac
                iout=$(cat "$IOUT" 2>/dev/null); case "$iout" in ""|*[!0-9]*) iout=0 ;; esac
                if [ "$txid" -gt 0 ] || [ "$iout" -gt 0 ] || [ "$sec" -ge 80 ]; then
                    cap=$(cat "$CAP" 2>/dev/null); case "$cap" in ""|*[!0-9]*) cap=50 ;; esac
                    tmp=$(cat "$TEMP" 2>/dev/null); case "$tmp" in ""|*[!0-9-]*) tmp=300 ;; esac
                    timeout 5 am broadcast -p com.oplus.battery -a android.intent.action.ADDITIONAL_BATTERY_CHANGED \
                        --ei level "$cap" --ei temperature "$tmp" --ei status 3 --ei plugged 0 \
                        --ei chargeplugged 0 --ei chargertechnology 0 --ei wireless_reverse_chg_type 1 >/dev/null 2>&1
                    active_sent=1
                    log "peer active (tx_id=$txid iout=$iout sec=$sec) -> notified com.oplus.battery (cap=$cap temp=$tmp)"
                fi
            fi
        done
    ) </dev/null >/dev/null 2>&1 &
    echo $! > "$MON_PID"
}

is_wired_plugged() {
    [ "$(cat /sys/class/power_supply/usb/online 2>/dev/null)" = 1 ] && return 0
    [ "$(cat /sys/class/power_supply/ac/online 2>/dev/null)" = 1 ] && return 0
    wc=$(cat /sys/class/power_supply/battery/wc_status 2>/dev/null)
    src=$(cat /sys/class/power_supply/battery/batt_charging_source 2>/dev/null)
    case "$src" in ""|0|1|*[!0-9]*) return 1 ;; esac
    [ "${wc:-0}" = 0 ] && return 0
    return 1
}

apply_bypass_once() {
    [ "$CB_EN" = 1 ] && [ -w "$PT" ] || return 0
    bs=$(timeout 5 settings get system bypass_charge_state 2>/dev/null)
    bv=$(timeout 5 settings get system bypass_charge_value 2>/dev/null)
    case "$bv" in ""|*[!0-9]*) bv=20 ;; esac
    cap=$(cat "$CAP" 2>/dev/null)
    case "$cap" in ""|*[!0-9]*) cap=0 ;; esac
    want=0
    if [ "$bs" = 1 ] && is_wired_plugged && [ "$cap" -ge "$bv" ]; then
        want=1
    fi
    cur=$(cat "$PT" 2>/dev/null)
    if [ "$cur" != "$want" ]; then
        echo "$want" > "$PT" 2>/dev/null && log "bypass pass_through -> $want (state=${bs:-0} thresh=$bv cap=$cap)"
    fi
}

sync_bypass() {
    [ "$CB_EN" = 1 ] && [ -w "$PT" ] || return 0
    apply_bypass_once
    bs=$(timeout 5 settings get system bypass_charge_state 2>/dev/null)
    if [ "$bs" = 1 ]; then
        if [ ! -f "$MON_BP_PID" ]; then
            (
                while :; do
                    sleep 5
                    bs2=$(timeout 5 settings get system bypass_charge_state 2>/dev/null)
                    if [ "$bs2" != 1 ]; then
                        cur=$(cat "$PT" 2>/dev/null)
                        [ "$cur" != 0 ] && echo 0 > "$PT" 2>/dev/null && log "bypass pass_through -> 0 (state off)"
                        rm -f "$MON_BP_PID"
                        exit 0
                    fi
                    apply_bypass_once
                done
            ) </dev/null >/dev/null 2>&1 &
            echo $! > "$MON_BP_PID"
        fi
    else
        kill_pidfile "$MON_BP_PID"
    fi
}

apply_quiet_once() {
    [ "$CB_EN" = 1 ] && [ "$WLS_HW" = 1 ] && [ -w "$WCTRL" ] || return 0
    qs=$(timeout 5 settings get system low_power_charging_state 2>/dev/null)
    qm=0
    want=2
    need_sched=0
    if [ "$qs" = 1 ]; then
        qm=$(timeout 5 settings get system slient_mode_type_state 2>/dev/null)
        case "$qm" in ""|*[!0-9]*) qm=0 ;; esac
        if [ "$qm" = 1 ]; then
            want=1
        elif [ "$qm" = 0 ]; then
            need_sched=1
            now_m=$(date +%H:%M | awk -F: '{ print ($1 + 0) * 60 + ($2 + 0) }')
            [ "$now_m" -ge 1320 ] || [ "$now_m" -lt 420 ] && want=1
        else
            need_sched=1
            now_m=$(date +%H:%M | awk -F: '{ print ($1 + 0) * 60 + ($2 + 0) }')
            bh=$(timeout 5 settings get system Setting_SetTimeBeginHour 2>/dev/null); case "$bh" in ""|*[!0-9]*) bh=23 ;; esac
            bm=$(timeout 5 settings get system Setting_SetTimeBeginMin 2>/dev/null); case "$bm" in ""|*[!0-9]*) bm=0 ;; esac
            eh=$(timeout 5 settings get system Setting_SetTimeEndHour 2>/dev/null); case "$eh" in ""|*[!0-9]*) eh=7 ;; esac
            em=$(timeout 5 settings get system Setting_SetTimeEndMin 2>/dev/null); case "$em" in ""|*[!0-9]*) em=0 ;; esac
            in_win=$(awk -v n="$now_m" -v bh="$bh" -v bm="$bm" -v eh="$eh" -v em="$em" 'BEGIN {
                b = (bh + 0) * 60 + (bm + 0); e = (eh + 0) * 60 + (em + 0);
                if (b == e) print 1;
                else if (b < e) print (n >= b && n < e) ? 1 : 0;
                else print (n >= b || n < e) ? 1 : 0;
            }')
            [ "$in_win" = 1 ] && want=1
        fi
    fi
    last=$(cat "$QC_LAST" 2>/dev/null)
    if [ "$want" = 1 ] || [ "$last" = 1 ] || { [ -n "$last" ] && [ "$last" != "$want" ]; }; then
        if [ "$last" != "$want" ]; then
            echo "$want" > "$WCTRL" 2>/dev/null && { echo "$want" > "$QC_LAST"; log "quiet batt_hv_wireless_pad_ctrl -> $want (state=${qs:-0} mode=$qm)"; }
        fi
    fi
    return "$need_sched"
}

sync_quiet() {
    [ "$CB_EN" = 1 ] && [ "$WLS_HW" = 1 ] && [ -w "$WCTRL" ] || return 0
    apply_quiet_once
    need_sched=$?
    if [ "$need_sched" = 1 ]; then
        if [ ! -f "$MON_QC_PID" ]; then
            (
                while :; do
                    sleep 60
                    apply_quiet_once
                    if [ $? != 1 ]; then
                        rm -f "$MON_QC_PID"
                        exit 0
                    fi
                done
            ) </dev/null >/dev/null 2>&1 &
            echo $! > "$MON_QC_PID"
        fi
    else
        kill_pidfile "$MON_QC_PID"
    fi
}

ensure_af() {
    fname=$1; fparam=$2
    esc=$(printf '%s' "$fparam" | sed 's/:/\\:/g')
    k=0
    while [ $k -lt 5 ]; do
        q=$(timeout 5 content query --uri "$AF_URI" --where "featurename=\"$fname\"" 2>/dev/null)
        if printf '%s\n' "$q" | grep -q "parameters=$fparam"; then
            return 0
        fi
        timeout 5 content delete --uri "$AF_URI" --where "featurename=\"$fname\"" >/dev/null 2>&1 || true
        if timeout 5 content insert --uri "$AF_URI" --bind "featurename:s:$fname" --bind "parameters:s:$esc" >/dev/null 2>&1; then
            q=$(timeout 5 content query --uri "$AF_URI" --where "featurename=\"$fname\"" 2>/dev/null)
            if printf '%s\n' "$q" | grep -q "parameters=$fparam"; then
                af_changed=1
                log "app_feature set $fname=$fparam"
                return 0
            fi
        fi
        k=$((k + 1))
        sleep 2
    done
    log "app_feature failed $fname=$fparam"
}

remove_af() {
    fname=$1
    q=$(timeout 5 content query --uri "$AF_URI" --where "featurename=\"$fname\"" 2>/dev/null)
    printf '%s\n' "$q" | grep -Fq "featurename=$fname" || return 0
    if timeout 5 content delete --uri "$AF_URI" --where "featurename=\"$fname\"" >/dev/null 2>&1; then
        af_changed=1
        log "app_feature removed $fname (no host wireless hw)"
    fi
}

i=0
while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
sleep 5
rm -f "$MON_PID" "$MON_BP_PID" "$MON_QC_PID"

# Register AppFeatureProvider features needed by com.oplus.battery Charging settings.
j=0
while [ $j -lt 30 ]; do
    if timeout 5 content query --uri "$AF_URI" --where "featurename=\"com.oplus.fullscene_plc_charge.support\"" >/dev/null 2>&1; then
        break
    fi
    sleep 1
    j=$((j + 1))
done
af_changed=0
if [ "$CB_EN" = 1 ] && [ -w "$PT" ]; then
    ensure_af "com.oplus.fullscene_plc_charge.support" "boolean:true"
fi
if [ "$WLS_HW" = 1 ] && { [ "$RW_EN" = 1 ] || [ "$CB_EN" = 1 ]; } &&
   { [ -w "$TX" ] || [ -w "$WCTRL" ] || [ -e "$WC_EN" ]; }; then
    ensure_af "oplus.power.onwirelesscharger.support" "boolean:true"
    ensure_af "oplus.power.wirelesschgwhenwired.support" "boolean:true"
    ensure_af "os.charge.settings.wirelesscharge.support" "boolean:true"
    ensure_af "os.charge.settings.wirelesschargingcoil.position" "float:0.5"
else
    for _wf in \
        oplus.power.onwirelesscharger.support \
        oplus.power.wirelesschgwhenwired.support \
        os.charge.settings.wirelesscharge.support \
        os.charge.settings.wirelesscharging.power \
        os.charge.settings.wirelesschargingcoil.position; do
        remove_af "$_wf"
    done
fi
if [ "$af_changed" = 1 ]; then
    timeout 5 am force-stop com.oplus.battery >/dev/null 2>&1 || true
    log "restarted com.oplus.battery to load charging AppFeatures"
fi

if [ "$RW_EN" = 1 ] && [ "$WLS_HW" = 1 ] && [ -w "$TX" ]; then
    cur=$(cat "$TX" 2>/dev/null)
    if [ "$cur" != 1 ]; then
        st=$(timeout 5 settings get system wireless_reverse_charging_state 2>/dev/null)
        [ "$st" = 1 ] && timeout 5 settings put system wireless_reverse_charging_state 0 2>/dev/null
    fi
    apply_thresh
fi
sync_bypass
sync_quiet
if [ -f /data/oneos_battery_soh ] && [ ! -L /data/oneos_battery_soh ]; then
    bsoh=$(cat /data/oneos_battery_soh 2>/dev/null | tr -d ' \t\r\n')
    case "$bsoh" in ""|*[!0-9]*) bsoh=100 ;; esac
    timeout 5 settings put system battery_health_current_data "$bsoh" >/dev/null 2>&1
    timeout 5 settings put system battery_health_current_test_mode 1 >/dev/null 2>&1
    log "battery health seeded soh=${bsoh}%"
fi
log "bridge ready (wls_hw=$WLS_HW, wc_tx_en=$(cat "$TX" 2>/dev/null || echo ?), pass_through=$(cat "$PT" 2>/dev/null || echo ?), wctrl=$([ -w "$WCTRL" ] && echo rw || echo no))"
if [ "$WLS_HW" != 1 ] && { [ "$CB_EN" != 1 ] || [ ! -w "$PT" ]; }; then
    exit 0
fi

handle_line() {
    case "$1" in
        *wireless_reverse_battery_level_threshold*)
            [ "$WLS_HW" = 1 ] && apply_thresh ;;
        *wireless_reverse_charging_state*|*mReverseStateObserver*)
            [ "$RW_EN" = 1 ] && [ "$WLS_HW" = 1 ] && [ -w "$TX" ] || return 0
            st=$(timeout 5 settings get system wireless_reverse_charging_state 2>/dev/null)
            if [ "$st" = 1 ]; then
                now=$(date +%s 2>/dev/null); case "$now" in ""|*[!0-9]*) now=0 ;; esac
                if [ "$now" -gt 0 ] && [ "$((now - last_on_ts))" -lt 3 ]; then
                    [ -f "$MON_PID" ] || start_mon
                    return 0
                fi
                if [ "$(cat "$TX" 2>/dev/null)" != 1 ]; then
                    apply_thresh
                    cap=$(cat "$CAP" 2>/dev/null); tmp=$(cat "$TEMP" 2>/dev/null)
                    bs=$(cat "$STAT" 2>/dev/null); on=$(cat "$ONL" 2>/dev/null)
                    sc=$(cat "$STOP" 2>/dev/null)
                    if echo 1 > "$TX" 2>/dev/null; then
                        last_on_ts=$now
                        log "UI ON -> wc_tx_en=1 (cap=${cap:-?} temp=${tmp:-?} status=${bs:-?} online=${on:-?} stop=${sc:-?})"
                    else
                        log "UI ON -> wc_tx_en write failed (cap=${cap:-?} temp=${tmp:-?} status=${bs:-?} online=${on:-?}); reverting UI"
                        timeout 5 settings put system wireless_reverse_charging_state 0 2>/dev/null
                        return 0
                    fi
                else
                    last_on_ts=$now
                fi
                [ -f "$MON_PID" ] || start_mon
            elif [ "$st" = 0 ]; then
                last_on_ts=0
                stop_mon
                if [ "$(cat "$TX" 2>/dev/null)" != 0 ]; then
                    echo 0 > "$TX" 2>/dev/null && log "UI OFF -> wc_tx_en=0"
                fi
            fi ;;
        *bypass_charge_state*|*bypass_charge_value*|*BypassChargeController*)
            sync_bypass ;;
        *low_power_charging_state*|*slient_mode_type_state*|*Setting_SetTime*)
            sync_quiet ;;
    esac
}

EV_FIFO=/data/oneos_charge_events.fifo
CW_READY=/data/oneos_charge_watch.ready
first_cw_wait=1

while :; do
    last_on_ts=0
    [ -p "$EV_FIFO" ] || { rm -f "$EV_FIFO"; mkfifo "$EV_FIFO" 2>/dev/null && chmod 666 "$EV_FIFO" 2>/dev/null; }
    cwpid=""
    if [ "$first_cw_wait" = 1 ]; then
        first_cw_wait=0
        cw_i=0
        while [ $cw_i -lt 25 ]; do
            if [ -s "$CW_READY" ] && [ ! -L "$CW_READY" ]; then
                read -r cwpid < "$CW_READY" 2>/dev/null || cwpid=""
                case "$cwpid" in ""|*[!0-9]*) cwpid="" ;; esac
                [ -n "$cwpid" ] && kill -0 "$cwpid" 2>/dev/null && break
                cwpid=""
            fi
            sleep 1
            cw_i=$((cw_i + 1))
        done
    elif [ -s "$CW_READY" ] && [ ! -L "$CW_READY" ]; then
        read -r cwpid < "$CW_READY" 2>/dev/null || cwpid=""
        case "$cwpid" in ""|*[!0-9]*) cwpid="" ;; esac
        [ -n "$cwpid" ] && kill -0 "$cwpid" 2>/dev/null || cwpid=""
    fi
    if [ -p "$EV_FIFO" ] && [ -n "$cwpid" ]; then
        if exec 8<>"$EV_FIFO" 2>/dev/null; then
            echo "_oneos_probe" >&8
            evp=""
            if read -t 1 -r evp <&8 2>/dev/null; then
                log "using ContentObserver event channel (pid=$cwpid)"
                [ -n "$evp" ] && [ "$evp" != "_oneos_probe" ] && handle_line "$evp"
                while kill -0 "$cwpid" 2>/dev/null; do
                    if read -t 30 -r l <&8 2>/dev/null; then
                        [ -n "$l" ] && [ "$l" != "_oneos_probe" ] && handle_line "$l"
                    fi
                done
                exec 8<&- 2>/dev/null
                sleep 2
                continue
            fi
            exec 8<&- 2>/dev/null
        fi
    fi
    logcat -v brief -T 1 -e 'wireless_reverse_|mReverseStateObserver|bypass_charge_|BypassChargeController|low_power_charging_state|slient_mode_type_state|Setting_SetTime' -s SettingsProvider:D WirelessChargingController:D BypassChargeController:D BatteryChargePresenter:D Battery:D 2>/dev/null | while IFS= read -r l; do
        handle_line "$l"
    done
    sleep 2
done
CHGBR
    rm -f /data/oneos_charge_events.fifo /data/oneos_charge_watch.ready
    chmod 755 /data/oneos_charging_bridge.sh
    ONEOS_BB="$BB" ONEOS_RW_EN="${ONEOS_GUEST_REVERSE_WIRELESS:-1}" ONEOS_CB_EN="${ONEOS_GUEST_CHARGING_BRIDGE:-1}" \
        ONEOS_WLS_HW="$WLS_HW" $BB sh /data/oneos_charging_bridge.sh </dev/null >/dev/null 2>&1 &
fi
# Guest-namespace TCP adbd on port 5555 for scrcpy / app_process tools:
# Host adbd runs in init's mount namespace so its app_process loads Samsung One UI's framework.jar
# and hits Binder AIDL mismatches ("IDisplayManagerCallback", "TABLET_MODE") against ColorOS system_server.
# Launching a second adbd in guest's namespace (with guest BOOTCLASSPATH and an isolated tmpfs over
# /dev/usb-ffs/adb so host USB FFS is untouched) lets users run scrcpy over adb forward/Wi-Fi.
# Off unless ONEOS_GUEST_ADBD=1 (owner, 11-23: "adbd is not allowed, only for us": a network adbd with the
# root shell's label is a developer tool, never on for users). Log: /data/oneos_guest_adbd.log.
if [ "${ONEOS_GUEST_ADBD:-0}" = 1 ] && [ -f /data/oneos_host_adb ] && [ -x /apex/com.android.adbd/bin/adbd ]; then
    cat > /data/oneos_guest_adbd.sh <<'GADBD'
#!/system/bin/sh
export PATH=/system/bin:/system/xbin:/vendor/bin:/apex/com.android.adbd/bin:$PATH
BB=$ONEOS_BB
[ -n "$BB" ] || BB=$(which busybox 2>/dev/null)
LOG=/data/oneos_guest_adbd.log
PIDFILE=/data/oneos_guest_adbd.pid

i=0
while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
sleep 2

fix_adb_perms() {
    if [ -d /data/misc/adb ]; then
        "$BB" chown 1000:2000 /data/misc/adb 2>/dev/null || true
        "$BB" chmod 02755 /data/misc/adb 2>/dev/null || true
        "$BB" chcon u:object_r:adb_keys_file:s0 /data/misc/adb 2>/dev/null || true
    fi
    if [ -f /data/misc/adb/adb_keys ]; then
        "$BB" chown 1000:2000 /data/misc/adb/adb_keys 2>/dev/null || true
        "$BB" chmod 0644 /data/misc/adb/adb_keys 2>/dev/null || true
        "$BB" chcon u:object_r:adb_keys_file:s0 /data/misc/adb/adb_keys 2>/dev/null || true
    fi
    mkdir -p /data/local/tmp 2>/dev/null || true
    "$BB" chown 2000:2000 /data/local/tmp 2>/dev/null || true
    "$BB" chmod 771 /data/local/tmp 2>/dev/null || true
}
fix_adb_perms
echo "$(date +%T) adb_keys: $(ls -laZ /data/misc/adb/adb_keys 2>&1) lines=$(wc -l < /data/misc/adb/adb_keys 2>/dev/null || echo 0)" >> "$LOG"

if [ -f /data/system/environ/classpath ]; then
    while read -r kw name value; do
        [ "$kw" = "export" ] && [ -n "$name" ] && export "$name=$value"
    done < /data/system/environ/classpath
fi

start_adbd() {
    # Do NOT set service.adb.tcp.port here: host init listens on that property and restarts One UI's
    # adbd onto TCP 5555, hijacking 127.0.0.1:5555 from guest adbd. Mounting an empty tmpfs over
    # /dev/usb-ffs/adb hides ep0 so guest adbd's !is_usb path binds tcp:5555 automatically.
    ONEOS_BB="$BB" "$BB" unshare -m /system/bin/sh -c '
        [ -d /dev/usb-ffs/adb ] && "$ONEOS_BB" mount -t tmpfs -o size=64k,ro tmpfs /dev/usb-ffs/adb 2>/dev/null || true
        unset ANDROID_SOCKET_adbd
        export PATH=/system/bin:/system/xbin:/vendor/bin:/apex/com.android.adbd/bin
        export ANDROID_ROOT=/system ANDROID_DATA=/data TMPDIR=/data/local/tmp
        exec /apex/com.android.adbd/bin/adbd --root_seclabel=u:r:su:s0
    ' </dev/null >> "$LOG" 2>&1 &
    APID=$!
    echo "$APID" > "$PIDFILE"
    sleep 2

    alive=$(kill -0 "$APID" 2>/dev/null && echo yes || echo no)
    prop=$(getprop service.adb.tcp.port 2>/dev/null)
    if grep -qi ':15B3 ' /proc/net/tcp6 /proc/net/tcp 2>/dev/null; then
        echo "$(date +%T) guest adbd listening on tcp:5555 (pid=$APID, alive=$alive, tcp.port=${prop:-empty}, BOOTCLASSPATH=${BOOTCLASSPATH:+set})" >> "$LOG"
    else
        echo "$(date +%T) guest adbd started (pid=$APID, alive=$alive, tcp.port=${prop:-empty}) but tcp:5555 not yet seen in /proc/net/tcp*" >> "$LOG"
    fi
}

start_adbd
while sleep 5; do
    [ -f "$PIDFILE" ] || exit 0
    if ! kill -0 "$APID" 2>/dev/null; then
        echo "$(date +%T) guest adbd pid=$APID exited; restarting" >> "$LOG"
        fix_adb_perms
        start_adbd
    fi
done
GADBD
    chmod 755 /data/oneos_guest_adbd.sh
    ONEOS_BB="$BB" $BB sh /data/oneos_guest_adbd.sh </dev/null >/dev/null 2>&1 &
fi
# Charging speed (0.5.57; reports "charging is slower than One UI", owner A36 EvoX on a PPS charger, screen off):
# Samsung's battery driver takes the screen state from /sys/class/power_supply/battery/lcd, which One UI's framework
# writes at every screen on and off. A guest never wrote it, so the driver charged as if the screen were always on:
# the stricter LRP temperature steps (A36: limit from 38.0 C instead of 39.0 C) held input at 1.7 A and the battery
# at ~3.1 A, where lcd 0 gave 3.0 A and ~5.4 A on the same charger at the same temperature (A/B on the phone).
# The guest's Notifier logs power_screen_state [0,...] going to sleep (AOD included) and [1,...] waking; one blocked
# logcat writes the same 0/1. Back to 1 (screen on, the old state) when the reader ends. A One UI guest writes it
# itself. ONEOS_GUEST_LCD_STATE=0 leaves the node alone.
if [ "${ONEOS_GUEST_LCD_STATE:-1}" = 1 ] && [ -w /sys/class/power_supply/battery/lcd ] && ! grep -q '^ro.build.version.oneui=' /system/build.prop 2>/dev/null; then
    $BB sh -c '
        L=/sys/class/power_supply/battery/lcd
        echo 1 > $L
        n=0
        while [ $n -lt 20 ]; do
            logcat -b events -v raw -s power_screen_state -T "$(date +%s).000" 2>/dev/null |
                while read -r l; do
                    case "$l" in
                        "[0,"*) echo 0 > $L ;;
                        "[1,"*) echo 1 > $L ;;
                    esac
                done
            echo 1 > $L
            n=$((n + 1))
            echo "$(date +%T) screen state for the battery driver: reader ended ($n), lcd 1"
            sleep 5
        done
    ' </dev/null >> /data/oneos_lcd_state.log 2>&1 &
    echo "$(date +%T) screen state for the battery driver: guest screen on/off written to battery/lcd" >> /data/oneos_lcd_state.log
fi
DT2W=${ONEOS_GUEST_DT2W:-1}
# 0.5.32: not in a One UI image. Its own input service (SemInputDeviceManagerService) already writes the panel's
# display state through Samsung's sysinput HAL, as One UI does (S24+ One UI 9.5 report 34d6923c: enabled@1,0 and
# @1,1 from the guest at every screen off), so the keeper was a second writer to the same node: Galaxy A17 5G
# report cea77895, kernel panic "list_add corruption" in sec_input_enable_device from the keeper's busybox write,
# 17 min into a One UI 9.5 session. ONEOS_GUEST_DT2W=1 still forces it.
if [ "${ONEOS_GUEST_DT2W:-}" != 1 ] && grep -q '^ro.build.version.oneui=' /system/build.prop 2>/dev/null; then
    DT2W=0
    echo "$(date +%T) not started: a One UI image wakes on double tap itself (its input service drives the touch IC)" >> /data/dt2w.log
fi
if [ "$DT2W" = 1 ] && command -v getevent >/dev/null 2>&1 && { [ -w /sys/class/sec/tsp/enabled ] || [ -w /sys/class/sec/tsp1/enabled ]; }; then
    rm -f /data/oneos_dt2w_armed.* /data/oneos_dt2w_ed_paused.* /data/oneos_dt2w_*.fifo /data/oneos_dt2w_aod* /data/oneos_dt2w_lid* /data/oneos_himax_aot.*
    ONEOS_BB="$BB" $BB sh -c '
        BB=$ONEOS_BB
        log() { echo "$(date +%T) $*"; }
        i=0
        while [ "$(getprop service.bootanim.exit)" != 1 ] && [ $i -lt 600 ]; do sleep 1; i=$((i + 1)); done
        IDS=""
        for t in tsp tsp1 tsp2; do
            T=/sys/class/sec/$t
            [ -w $T/enabled ] || continue
            ev=""; I=$T/input
            for e in $I/event*; do [ -e "$e" ] && ev=${e##*/}; done
            # Some drivers have no input link under sec/tsp (S24 FE, 0.4.59 report 8e514969):
            # the touchscreen of the main panel by its name instead, as oneos_switch.sh finds it.
            if [ -z "$ev" ] && [ $t = tsp ]; then
                for e in /sys/class/input/event*; do
                    [ "$(cat $e/device/name 2>/dev/null)" = sec_touchscreen ] && { ev=${e##*/}; I=$e/device; break; }
                done
            fi
            [ -n "$ev" ] && [ -c /dev/input/$ev ] || { log "$t: no input device under $T/input"; continue; }
            # What enabled reads while the IC is on: 1 on the newer drivers (on or off: Z
            # Fold8 Ultra, S24, S25, the A series), 2 on the older ones, which show the power
            # state (2 on, 1 low-power mode, 0 off: S22 Ultra, S23 series). The older ones
            # were left out from 0.4.60 to build 115 for "no touch for the whole session"
            # (0.4.59 reports 9dbcda58, 7b972a82, 2c9c6419); that was this keeper, see
            # tsp_off below: it took the answer to 1,1 for a refusal after 1,0 had put the
            # IC in low-power mode, and at that time did not switch it back on.
            e0=$(cat $T/enabled 2>/dev/null)
            case "$e0" in 0|1) eon=1 ;; 2) eon=2 ;; *) log "$t ($ev): enabled reads ${e0:-nothing}, not a known protocol: double tap left to the guest"; continue ;; esac
            power=1
            # S23 STM requires both enum and input readback to confirm a transition.
            if [ "$(getprop ro.product.vendor.model)" = SM-S918B ] &&
               [ "$(readlink -f $I/device/driver)" = /sys/bus/spi/drivers/stm_ts_spi ]; then
                case "$e0:$(cat $I/enabled 2>/dev/null)" in
                    1:0|2:1) power=2; eon=2 ;;
                    *) log "$t: unmeasured STM power state; double tap left to the guest"; continue ;;
                esac
            fi
            # Himax in-cell TDDI (Galaxy Tab S9 FE SM-X510, himax_tp / HX83102J): with aot_enable=1
            # (One UI double-tap LPM), writing 1,0 on sleep makes himax_tp hold lcd_regulators and
            # lcd_reset_regulator (lcd_rst) HIGH. One UI releases lcd_rst with 2,0 *before*
            # SurfaceFlinger.setPowerMode(2), whereas a non-One-UI guest runs panel_reset_lp11 while
            # lcd_rst is still held HIGH, so the TDDI DDI never resets and the screen stays dead black.
            # Turning aot_enable off for the session puts 1,0 into clean HIMAX_STATE_POWER_OFF without
            # holding lcd_rst, while keeping 1,0/2,1 active so wake still reloads the zero-flash FW.
            if [ "$(readlink -f $I/device/driver 2>/dev/null)" = /sys/bus/spi/drivers/himax_tp ] && [ -w $T/cmd ]; then
                if echo aot_enable,0 > $T/cmd 2>/dev/null; then
                    : > /data/oneos_himax_aot.$t
                    log "$t: Himax TDDI (himax_tp): aot_enable,0 for the session (LPM holds lcd_rst high across panel_reset_lp11); keeper still runs 1,0/2,1 for zero-flash FW reload on wake"
                fi
            fi
            # KEY_WAKEUP (143) among its keys: bit 15 of the third word from the end.
            set -- $(cat $I/capabilities/key 2>/dev/null)
            w=""; [ $# -ge 3 ] && eval w=\${$(($# - 2))}
            w=0000$w; w=${w#${w%????}}
            if [ $(( 0x$w & 0x8000 )) = 0 ]; then log "$t ($ev): no KEY_WAKEUP among its keys"; continue; fi
            case $t in
                tsp2) C=/sys/class/drm/card0-DSI-2/dpms; B=/sys/class/backlight/panel1-backlight; [ -e $B/brightness ] || B=/sys/class/backlight/panel1 ;;
                *) C=/sys/class/drm/card0-DSI-1/dpms; B=/sys/class/backlight/panel0-backlight; [ -e $B/brightness ] || B=/sys/class/backlight/panel ;;
            esac
            [ -r $B/brightness ] || { log "$t ($ev): no backlight to follow ($B)"; continue; }
            eval "EV_$t=$ev C_$t=$C B_$t=$B/brightness ON_$t=1 L_$t=1 GP_$t= EON_$t=$eon POWER_$t=$power WR_$t=0"
            IDS="$IDS $t"
            log "$t: $ev ($(cat $I/name 2>/dev/null)), panel $C=$(cat $C 2>/dev/null), $B=$(cat $B/brightness 2>/dev/null), enabled=$(cat $T/enabled 2>/dev/null)"
        done
        [ -n "$IDS" ] || { log "no touchscreen to keep: double tap left to the guest"; exit 0; }
        FOLD=0; case "$IDS" in *tsp1*tsp2*) FOLD=1 ;; esac
        # The dpms-only reading is proven on vivo OriginOS (0.4.73); other systems keep both signals.
        VIVO_IMG=0; [ -e /system/framework/vivo-services.jar ] && VIVO_IMG=1
        # ColorOS on the same phone: the panel not in use reads backlight 0 (fold_test.log,
        # 11-10) and its clock (AOD) is dpms On, so dpms alone says "off" there too.
        OPLUS_IMG=0; [ -e /system/framework/oplus-services.jar ] && OPLUS_IMG=1
        # Two panels: the dpms of each panel only. The panel that is off keeps backlight 1,
        # not 0 (F8U run 13, OriginOS: inner panel0-backlight 1 with DSI-1 Off once
        # folded, cover panel1-backlight 1 with DSI-2 On in AOD), so "backlight not 0"
        # kept the inner panel lit: the fold was never seen, the cover never got
        # low-power mode, and a double tap on the cover AOD reached the guest as
        # plain touches while it slept. One panel keeps both signals.
        lit() {
            eval c=\$C_$1 b=\$B_$1
            d=Off; [ -r "$c" ] && read -r d < "$c"
            if [ $FOLD = 1 ] && { [ $VIVO_IMG = 1 ] || [ $OPLUS_IMG = 1 ]; } && [ -r "$c" ]; then [ "$d" != Off ]; return; fi
            l=0; read -r l < "$b"
            [ "$d" != Off ] || [ "$l" != 0 ]
        }
        F=""
        for t in $IDS; do if lit $t; then eval ON_$t=1 L_$t=1; else eval ON_$t=0 L_$t=0; fi; done
        [ $FOLD = 1 ] && { if [ $L_tsp1 = 1 ]; then F=0; elif [ $L_tsp2 = 1 ]; then F=1; fi; }
        log "keeping:$IDS (fold $FOLD, folded ${F:-unknown}); panels lit:$(for t in $IDS; do eval echo -n \" $t=\$ON_$t\"; done)"
        in_call() {
            timeout 3 dumpsys telephony.registry 2>/dev/null | grep -q "mCallState=[12]"
        }
        # AOD (test build 9, 11-06 22:51-22:55: no double tap on AOD). Pixel
        # SystemUI here has doze_display_state_supported=false (Pixel sets it in
        # its vendor overlay), so DozeService asks for STATE_ON ("UpdateDoze
        # mDozeScreenState=2"): the AOD panel stays dpms On at its lowest
        # backlight, like a dim home screen, and only the guest knows it sleeps.
        # Its Notifier logs power_screen_state [0,...] going to sleep and [1,...]
        # waking; one blocked logcat keeps /data/oneos_dt2w_aod at 1 while the
        # guest sleeps with AOD on (doze_always_on=1, read once per sleep), so a
        # lit panel then gets low-power mode like a dark one. With AOD off a lit
        # panel while asleep is a notification pulse and keeps its touch, as on a
        # Pixel. Anything but 1 is no AOD: before the first event, after the
        # reader ends, after a system_server start and after a double tap, so
        # touch is never taken from an awake guest. ONEOS_GUEST_DT2W_AOD=0: off.
        # vivo keeps the panel lit in its own AOD (keyguard_aod, not doze_always_on;
        # tenth CN run: the panel never read as off, nothing was armed): on a vivo
        # image every guest sleep counts as AOD here, panel lit or not.
        VAOD=0
        [ -e /system/framework/vivo-services.jar ] && VAOD=${ONEOS_GUEST_VIVO_AOD:-3}
        case "$VAOD" in ""|*[!0-9]*) VAOD=0 ;; esac
        [ "$VAOD" -le 20 ] || VAOD=20
        AF=/data/oneos_dt2w_aod
        WF=/data/oneos_dt2w_wake
        USE_WF=0
        rm -f "$WF"
        if $BB mkfifo "$WF" 2>/dev/null && chmod 666 "$WF" 2>/dev/null; then
            if exec 9<>"$WF" 2>/dev/null; then
                echo w >&9 2>/dev/null
                if read -t 1 _ <&9 2>/dev/null; then USE_WF=1; fi
            fi
        fi
        nudge_wake() { [ "$USE_WF" = 1 ] && echo w >&9 2>/dev/null || true; }
        setaod() { echo $1 > $AF.n && $BB mv -f $AF.n $AF; nudge_wake; }
        setaod 0
        # An Oplus guest keeps its clock on a lit panel (DOZE_SUSPEND, dpms On: about
        # 7 s after every sleep, or always) and does not read the taps there (owner,
        # 11-10, build 106): on an Oplus image every guest sleep counts as AOD too.
        AODR=${ONEOS_GUEST_DT2W_AOD:-1}
        # Lid switch (Oplus guest on a fold). The fold state above follows the lit
        # panel, which says nothing once the phone is folded or opened while it
        # sleeps: the IC of the panel now in use was never armed. One blocked
        # getevent on the "flip" switch keeps /data/oneos_dt2w_lid at 1 (folded),
        # 0 (open) or u (not known: before the first event, after the reader
        # ends); a lit panel still wins. No flip switch: lit panels only, as before.
        LIDF=0; LF=/data/oneos_dt2w_lid; LV=u; OLV=u
        if [ $FOLD = 1 ] && [ $OPLUS_IMG = 1 ]; then
            FL=""
            for e in /sys/class/input/event*; do
                [ "$(cat $e/device/name 2>/dev/null)" = flip ] && { FL=/dev/input/${e##*/}; break; }
            done
            setlid() { echo $1 > $LF.n && $BB mv -f $LF.n $LF; }
            if [ -n "$FL" ] && [ -c "$FL" ] && setlid u; then
                ( getevent -l $FL 2>/dev/null | while read -r a k v; do
                      [ "$k" = SW_LID ] || continue
                      case "$v" in 00000001) setlid 1 ;; 00000000) setlid 0 ;; esac
                  done
                  setlid u
                  log "lid: the reader of $FL ended: fold state from the lit panel only" ) &
                LIDF=1
                log "lid: $FL read for folds made while the screen is off"
            else
                log "lid: no flip switch to read: fold state from the lit panel only"
            fi
        fi
        if [ "$AODR" = 1 ]; then
            ( n=0
              while [ $n -lt 20 ]; do
                  logcat -b events -v raw -s power_screen_state boot_progress_system_run -T "$(date +%s).000" 2>/dev/null |
                      while read -r l; do
                          case "$l" in
                              "[0,"*) if [ $OPLUS_IMG = 1 ] && [ -f /data/system/oneos_fp_touch ] && [ -f /data/oneos_edm_stub.dex ] && [ "${ONEOS_GUEST_SCREEN_WATCH:-1}" = 1 ]; then :; elif [ -e /system/framework/vivo-services.jar ] || [ $OPLUS_IMG = 1 ] || [ "$(timeout 3 settings get secure doze_always_on 2>/dev/null)" = 1 ]; then [ "$(cat $AF 2>/dev/null)" = 2 ] || setaod 1; fi ;;
                              "[1,"*|[0-9]*) setaod 0 ;;
                          esac
                      done
                  setaod 0
                  n=$((n + 1))
                  log "AOD: the reader of the guest sleep and wake events ended ($n): no AOD assumed"
                  sleep 5
              done
              log "AOD: reader given up: no double tap on AOD this session" ) &
        fi
        # Only two of the four writes do anything in the driver: 1,0 (the IC goes to
        # low-power mode when a wake gesture is on in One UI, else off) and 2,1 (on).
        # 1,1 and 2,0 are the other half of what One UI writes. The drivers up to the
        # kernel 6.1 generation (S24 Exynos, S23 FE, A25, A34, A35; public sec_cmd
        # sources: enabled_store ends in "if (ret) return ret" with ret still the 2 of
        # its sscanf) answer those two with a short write; the shell writes the rest
        # and that fails with "Invalid argument". Up to build 115 that error, after a
        # 1,0 that had worked, was read as a refusal: the IC was switched back on and
        # double tap given up for the session, in every session on those phones
        # (reports of 0.4.83 to 0.4.85). Only the write that acts decides now; the
        # other is still sent, as One UI does, and its answer is not read.
        tsp_off() { echo 1,0 > $1/enabled || return 1; echo 1,1 > $1/enabled 2>/dev/null; return 0; }
        tsp_on() { echo 2,0 > $1/enabled 2>/dev/null; echo 2,1 > $1/enabled; }
        # enabled, and 2 once seen is what this IC reads while on (an older driver that
        # was off or asleep at the first read).
        tsp_read() {
            e=$(cat /sys/class/sec/$1/enabled 2>/dev/null)
            [ "$e" = 2 ] && eval EON_$1=2
            eval eon=\$EON_$1
        }
        power_tsp() {
            T=/sys/class/sec/$1
            eval p=\$POWER_$1
            if [ "$p" = 2 ]; then
                # Only 1,0 and 2,1 act on this STM driver.
                case "$2" in
                    1) echo 1,0 > $T/enabled || return 1 ;;
                    2) echo 2,1 > $T/enabled || return 1 ;;
                    *) return 1 ;;
                esac
                [ "$(cat $T/enabled)" = "$2" ] && [ "$(cat $T/input/enabled)" = "$(( $2 - 1 ))" ]
            else
                case "$2" in 1) tsp_off $T ;; 2) tsp_on $T ;; *) return 1 ;; esac
            fi
        }
        arm() {
            eval g=\$GP_$1 no=\$NO_$1
            [ -z "$g" ] && [ -z "$no" ] || return 0
            T=/sys/class/sec/$1; eval ev=\$EV_$1
            P=/data/oneos_dt2w_$1.fifo
            rm -f $P; $BB mkfifo $P || { log "$1: no fifo"; return; }
            getevent -l /dev/input/$ev > $P 2>/dev/null &
            g=$!
            eval GP_$1=$g
            ( while read -r a k v; do
                  [ "$k" = KEY_WAKEUP ] && [ "$v" = DOWN ] || continue
                  if [ $LIDF = 1 ]; then
                      # The panel not in use: inner while folded, cover while open.
                      lv=u; { read -r lv < $LF; } 2>/dev/null
                      case "$1$lv" in tsp11|tsp20) log "$1: double tap on the panel not in use (lid $lv): ignored"; continue ;; esac
                  fi
                  _swp=""
                  if [ -p /data/oneos_dt2w_trigger ] && [ -r /data/oneos_dt2w_trigger.pid ]; then
                      read -r _swp < /data/oneos_dt2w_trigger.pid 2>/dev/null
                  fi
                  if [ -n "$_swp" ] && [ -d "/proc/$_swp" ] && echo 1 > /data/oneos_dt2w_trigger 2>/dev/null; then
                      log "$1: double tap: fast wake via ScreenWatch"
                      continue
                  fi
                  if in_call; then log "$1: double tap during a call: ignored"; continue; fi
                  log "$1: double tap: waking the guest"
                  # Let the panel-on loop restore touch even while input waits for dispatch.
                  setaod 0
                  timeout 5 cmd input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || log "$1: cmd input keyevent failed"
                  # 0.5.15: a click, as One UI gives for its double tap (owner: "there should be haptic
                  # feedback for dt2w"). EFFECT_CLICK through the guest vibrator service; -f: also on silent.
                  timeout 3 cmd vibrator_manager synced -f -d oneos_dt2w prebaked 0 >/dev/null 2>&1 &
              done < $P ) &
            # 1,0 only counts once getevent holds the touchscreen: the driver closes only
            # a device somebody has open, and the guest lets go of it when its panel goes
            # off. Written before that open it does nothing, and the open then powers the
            # IC fully on: plain touches all night, no double tap. getevent opens it after
            # the reader above has opened the fifo, so a fixed wait can be too short.
            i=0
            while [ $i -lt 20 ]; do
                sleep 0.05
                ls -l /proc/$g/fd 2>/dev/null | grep -q "/dev/input/$ev\$" && break
                i=$((i + 1))
            done
            [ $i -lt 20 ] || log "$1: getevent has not opened $ev after 1 s"
            # The marker first: only a marked IC is ever put back on (here, by wake_tsp
            # and by the return).
            eval p=\$POWER_$1
            if [ -f /data/oneos_prox_ed_mode ] && [ -w "$T/cmd" ] && [ -r "$T/cmd_list" ] && grep -qxF ear_detect_enable "$T/cmd_list" 2>/dev/null; then
                printf "%s\n" "ear_detect_enable,0" > "$T/cmd" 2>/dev/null && : > /data/oneos_dt2w_ed_paused.$1
            fi
            echo "$p" > /data/oneos_dt2w_armed.$1
            if power_tsp $1 1; then
                tsp_read $1
                log "$1: $2: low-power mode (enabled=$e)"
            else
                log "$1: panel off, but $T/enabled refused 1,0: back on, double tap left to the guest"
                restored=0; power_tsp $1 2 && restored=1
                tsp_read $1
                if [ "$restored:$e" = "1:$eon" ]; then
                    rm -f /data/oneos_dt2w_armed.$1
                    disarm $1
                elif [ "$p" != 2 ]; then
                    disarm $1
                fi
                eval NO_$1=1
            fi
        }
        disarm() {
            eval g=\$GP_$1
            [ -n "$g" ] && kill $g 2>/dev/null
            eval GP_$1=
            rm -f /data/oneos_dt2w_$1.fifo
        }
        restore_tsp_opt() {
            [ -f /data/oneos_tsp_desired ] && [ ! -L /data/oneos_tsp_desired ] || return 0
            [ -w "$1/cmd" ] && [ -r "$1/cmd_list" ] || return 0
            while IFS= read -r _tc || [ -n "$_tc" ]; do
                [ -n "$_tc" ] || continue
                case "$_tc" in
                    low_sensitivity_mode_enable,*|glove_mode,*|refresh_rate_mode,*|set_game_mode,*|set_fast_response,*)
                        grep -qxF "${_tc%%,*}" "$1/cmd_list" 2>/dev/null && printf "%s\n" "$_tc" > "$1/cmd" 2>/dev/null || true ;;
                esac
            done < /data/oneos_tsp_desired
            return 0
        }
        wake_tsp() {
            T=/sys/class/sec/$1
            [ -f /data/oneos_dt2w_armed.$1 ] || { eval WR_$1=0; disarm $1; return; }
            restored=0; power_tsp $1 2 && restored=1
            tsp_read $1
            if [ "$restored:$e" != "1:$eon" ]; then
                sleep 0.2; restored=0; power_tsp $1 2 && restored=1; tsp_read $1
            fi
            if [ "$restored:$e" = "1:$eon" ]; then
                rm -f /data/oneos_dt2w_armed.$1
                eval WR_$1=0
            else
                eval p=\$POWER_$1
                if [ "$p" = 2 ]; then
                    log "$1: $2: restore not confirmed (enabled=$e), keeping reader and recovery marker"
                    return
                fi
            fi
            disarm $1
            if [ "$restored" = 1 ]; then
                restore_tsp_opt "$T"
                if [ -f /data/oneos_dt2w_ed_paused.$1 ]; then
                    rm -f /data/oneos_dt2w_ed_paused.$1
                    if [ -f /data/oneos_prox_ed_mode ] && [ -w "$T/cmd" ]; then
                        _edm=$(cat /data/oneos_prox_ed_mode 2>/dev/null)
                        case "$_edm" in
                            1|3) printf "%s\n" "ear_detect_enable,$_edm" > "$T/cmd" 2>/dev/null || true ;;
                        esac
                    fi
                fi
            fi
            log "$1: $2: enabled=$e"
        }
        # Lid path only. A fold made in the dark changes which IC is in use while
        # both panels stay off. The driver chooses between low-power mode and
        # power off at the moment it is disabled, by the fold state it has then,
        # and ignores 1,0 on an IC that is already disabled (the fold monitor
        # disables the cover IC at every unfold; an IC armed before the fold was
        # disabled under the other fold state). So bring it up under the new fold
        # state first (2,0 2,1), then low-power mode as usual.
        arm_fresh() {
            T=/sys/class/sec/$1
            eval g=\$GP_$1 no=\$NO_$1
            [ -z "$no" ] || return 0
            if [ -n "$g" ]; then
                tsp_on $T
                if tsp_off $T; then
                    tsp_read $1
                    log "$1: $2: low-power mode again under folded=$F (enabled=$e)"
                else
                    log "$1: $2: $T/enabled refused 1,0 under folded=$F: back on, double tap left to the guest"
                    tsp_on $T
                    tsp_read $1
                    [ "$e" = "$eon" ] && rm -f /data/oneos_dt2w_armed.$1
                    disarm $1
                    eval NO_$1=1
                fi
                return 0
            fi
            if [ "$(cat $T/enabled 2>/dev/null)" = 0 ]; then
                tsp_on $T
                tsp_read $1
                log "$1: off before arming (folded=$F): switched on first (enabled=$e)"
            fi
            arm $1 "$2"
        }
        while :; do
            D=; read -r D < $AF 2>/dev/null; case "$D" in 1|2) ;; *) D=0 ;; esac
            if [ $LIDF = 1 ]; then LV=u; { read -r LV < $LF; } 2>/dev/null; fi
            CH=""; LC=""
            for t in $IDS; do
                if lit $t; then l=1; else l=0; fi
                s=$l; [ "${D:-0}" = 1 ] && s=0; [ "${D:-0}" = 2 ] && s=1
                eval o=\$ON_$t ol=\$L_$t
                [ $l = $ol ] || { eval L_$t=$l; LC=1; }
                if [ $s = $o ]; then
                    eval retry=\$WR_$t
                    [ $s = 1 ] && [ "${retry:-0}" -gt 0 ] || continue
                    retry=$((retry - 1)); eval WR_$t=$retry
                    [ $((retry % 10)) = 0 ] || continue
                else
                    eval WR_$t=0 p=\$POWER_$t
                    # Five paced retries while the S23 panel stays on after a failed restore.
                    [ "$s:$p" != 1:2 ] || eval WR_$t=50
                fi
                eval ON_$t=$s
                CH="$CH $t"
            done
            if [ $FOLD = 1 ] && { [ -n "$LC" ] || [ "$LV" != "$OLV" ]; }; then
                OLV=$LV
                n=$F; by="lit panel"
                if [ $L_tsp1 = 1 ]; then n=0; elif [ $L_tsp2 = 1 ]; then n=1; else case "$LV" in 0|1) n=$LV; by="lid switch, both panels off" ;; esac; fi
                if [ "$n" != "$F" ]; then
                    F=$n
                    for t in tsp1 tsp2; do echo set_fold_state,$F > /sys/class/sec/$t/cmd 2>/dev/null; done
                    log "folded=$F: set_fold_state,$F ($by)"
                    # AOD moved to the other panel while asleep: arm the one now in use.
                    for t in tsp1 tsp2; do eval s=\$ON_$t; [ $s = 0 ] && case " $CH " in *" $t "*) ;; *) CH="$CH $t" ;; esac; done
                fi
            fi
            for t in $CH; do
                eval s=\$ON_$t l=\$L_$t
                if [ $s = 1 ]; then
                    eval PA_$t=0
                    wake_tsp $t "panel on"
                else
                    if [ $l = 1 ]; then w="AOD (guest asleep, panel lit)"; else w="panel off"; fi
                    a=1
                    [ $FOLD = 1 ] && { [ $t = tsp1 ] && [ "$F" != 0 ] && a=0; [ $t = tsp2 ] && [ "$F" != 1 ] && a=0; }
                    # Never drop TSP into LPWG (1,0) during a call: PROXIMITY_SCREEN_OFF turns
                    # the panel dark while active, and writing 1,0 resets TouchPocket (event 255)
                    # and flickers the screen while held to the ear.
                    if [ $a = 1 ] && in_call; then
                        eval ON_$t=1
                        a=0
                    fi
                    if [ $LIDF = 1 ]; then
                        # Armed eight passes (about 1 s) on, below: while a fold moves the picture to the
                        # other panel both are off for a moment, and the lid already
                        # names the one about to light. Three passes when the guest
                        # itself says it sleeps: no fold in progress to wait out.
                        if [ $a = 1 ]; then eval PA_$t=8; [ $D = 1 ] && eval PA_$t=3; else eval PA_$t=0; fi
                    elif [ $a = 1 ]; then
                        if [ $OPLUS_IMG = 1 ] && [ "${D:-0}" = 0 ] && [ $l = 0 ] && [ -f /data/system/oneos_fp_touch ] && [ -f /data/oneos_edm_stub.dex ] && [ "${ONEOS_GUEST_SCREEN_WATCH:-1}" = 1 ]; then
                            _wi=0
                            while [ $_wi -lt 7 ]; do
                                sleep 0.1
                                _d2=; read -r _d2 < $AF 2>/dev/null
                                case "$_d2" in 1|2) D=$_d2; break ;; esac
                                _wi=$((_wi + 1))
                            done
                            if [ "$D" = 2 ]; then
                                eval ON_$t=1
                                continue
                            fi
                        fi
                        arm $t "$w"
                    fi
                fi
            done
            if [ $LIDF = 1 ]; then
                for t in tsp1 tsp2; do
                    eval p=\$PA_$t s=\$ON_$t
                    [ "${p:-0}" -gt 0 ] || continue
                    if [ $s = 1 ]; then eval PA_$t=0; continue; fi
                    [ $D = 1 ] && [ $p -gt 3 ] && p=3
                    p=$((p - 1)); eval PA_$t=$p
                    [ $p = 0 ] || continue
                    a=1; [ $t = tsp1 ] && [ "$F" != 0 ] && a=0; [ $t = tsp2 ] && [ "$F" != 1 ] && a=0
                    eval l=\$L_$t
                    if [ $l = 1 ]; then w="AOD (guest asleep, panel lit)"; else w="panel off"; fi
                    [ $a = 1 ] && arm_fresh $t "$w"
                done
            fi
            # 0.5.13: a touch IC found off under a lit panel while the guest is awake is
            # switched on again. Only the fold layout had this (oneos_switch.sh inner_tsp_on);
            # on a bar phone an IC something else powered down stayed off for the whole
            # session (S24+ LineageOS a3516486: "touch worked for a sec and stopped",
            # enabled 0 under a lit panel at the keeper start, never written again).
            # Not while armed (the keeper itself put it in low-power mode); checked about
            # every 2 s, and logged once per off spell.
            busy=0; any_on=0
            { [ -n "$CH" ] || [ $FOLD = 1 ] || [ $LIDF = 1 ]; } && busy=1
            for t in $IDS; do
                eval s=\$ON_$t retry=\$WR_$t pa=\$PA_$t
                [ "$s" = 1 ] && any_on=1
                { [ "${retry:-0}" -gt 0 ] || [ "${pa:-0}" -gt 0 ]; } && busy=1
            done
            if [ $busy = 1 ]; then
                slp=0.1; hc_inc=1
            elif [ $any_on = 1 ]; then
                slp=1; hc_inc=1
            elif [ $USE_WF = 1 ]; then
                if [ $VAOD -gt 0 ]; then
                    slp=2; hc_inc=15
                else
                    slp=10; hc_inc=15
                fi
            else
                slp=0.5; hc_inc=8
            fi
            [ -n "$CH" ] && [ $any_on = 1 ] && [ ${HC:-0} -lt 13 ] && HC=13
            HC=$(( ${HC:-0} + ${hc_inc:-1} ))
            if [ $HC -ge 15 ]; then
                HC=0
                for t in $IDS; do
                    eval s=\$ON_$t
                    [ "$s" = 1 ] && [ ! -f /data/oneos_dt2w_armed.$t ] || continue
                    [ "$(cat /sys/class/sec/$t/enabled 2>/dev/null)" = 0 ] || { eval HO_$t=; continue; }
                    tsp_on /sys/class/sec/$t
                    tsp_read $t
                    eval ho=\$HO_$t
                    [ -n "$ho" ] || log "$t: touch IC off under a lit panel, guest awake: switched on (enabled=$e)"
                    eval HO_$t=1
                done
            fi
            # vivo AOD brightness (F8U run 13, OriginOS: AOD "very weak, unseeable"). The
            # vivo AOD asks for doze brightness 0.0 (DreamManager override) and maps it
            # through vivo panel tables that a Galaxy panel does not have, so the lit AOD
            # panel sat at backlight 1 of 13510. While the guest sleeps with AOD, a lit
            # panel at 0 or 1 gets ONEOS_GUEST_VIVO_AOD percent of its range (default 3;
            # 0 leaves it). The guest sets its own level again when it wakes.
            if [ $VAOD -gt 0 ] && [ $D = 1 ]; then
                for t in $IDS; do
                    eval c=\$C_$t b=\$B_$t
                    d=Off; [ -r "$c" ] && read -r d < "$c"
                    [ "$d" != Off ] || continue
                    l=0; read -r l < "$b"
                    case "$l" in 0|1) ;; *) continue ;; esac
                    m=0; read -r m < "${b%/brightness}/max_brightness"
                    case "$m" in ""|*[!0-9]*) continue ;; esac
                    v=$((m * VAOD / 100)); [ $v -gt 1 ] || continue
                    echo $v > "$b" && log "$t: vivo AOD at backlight $l: set to $v ($VAOD% of $m)"
                done
            fi
            if [ $USE_WF = 1 ] && [ $busy = 0 ]; then
                read -t $slp _ <&9 2>/dev/null || true
            else
                sleep $slp
            fi
        done
    ' </dev/null >> /data/dt2w.log 2>&1 &
    echo "[Pivoted Root] Double tap to wake: kept from the end of the boot animation (/data/dt2w.log)"
else
    echo "[Pivoted Root] Double tap to wake: left to the guest (ONEOS_GUEST_DT2W=$DT2W, getevent $(command -v getevent >/dev/null 2>&1 && echo yes || echo no))"
fi
# Android 17's WallpaperDataParser calls next() once for <description>. Its
# indented serializer writes whitespace there, so next() returns TEXT and the
# saved component is skipped. WallpaperManagerService then has no static
# imagery and clears the record, so a live or video wallpaper comes back as
# ImageWallpaper after a boot. Remove only whitespace between XML elements,
# preserving every component, crop, colour, content value and wallpaper file.
# Pixel 17 guests (pull request #1 found it on the Fold8) and ColorOS 17 guests
# both ship this code; ColorOS logs ComponentInfo{/} then
# "Unable to regenerate crop; resetting" and clearWallpaperLocked.
if [ -f /data/system/users/0/wallpaper_info.xml ]; then
    WREL=system/users/0/wallpaper_info.xml
    WFILE="/data/$WREL"
    if [ ! -L /data/system ] && [ ! -L /data/system/users ] && [ ! -L /data/system/users/0 ] &&
            [ ! -L "$WFILE.oneos-normalized" ] && [ ! -L "$WFILE.oneos-spacing-backup" ] && [ -f "$WFILE" ] && [ ! -L "$WFILE" ] && [ "$(head -c 5 "$WFILE")" = '<?xml' ]; then
        if cp -p "$WFILE" "$WFILE.oneos-normalized" &&
                "$BB" sed ':a
N
$!ba
s/>[[:space:]]*</></g' "$WFILE" > "$WFILE.oneos-normalized" &&
                [ -s "$WFILE.oneos-normalized" ]; then
            if ! cmp -s "$WFILE" "$WFILE.oneos-normalized"; then
                if cp -p "$WFILE" "$WFILE.oneos-spacing-backup"; then
                    mv -f "$WFILE.oneos-normalized" "$WFILE"
                    echo "Wallpaper: normalized description spacing; saved selection retained"
                else
                    rm -f "$WFILE.oneos-normalized"
                    echo "WARNING: wallpaper backup failed; original retained"
                fi
            else
                rm -f "$WFILE.oneos-normalized"
            fi
        else
            rm -f "$WFILE.oneos-normalized"
            echo "WARNING: wallpaper normalization failed; original retained"
        fi
    fi
fi

# Properties are shared: One UI left boot_completed=1. Clear it before any
# guest framework or module boot-service waiter starts, on cold and soft boots.
# Otherwise a package-manager service can appear before AMS accepts broadcasts,
# and an early module APK verification crashes system_server.
if [ -f /data/oneos_root/enabled ]; then
    setprop sys.boot_completed 0
    setprop dev.bootcomplete 0
fi
# The guest's own compiled framework for the jars OneOS binds over its own
# (0.4.60). The image's boot image (/system/framework/arm64/boot*.oat) and
# system_server odex files are built for the image's framework.jar,
# services.jar...; framework_patched.jar, services_patched.jar and the others
# have other dex checksums, so ART refused them and the zygote ran "JIT
# Zygote", the framework JIT-compiled in every process (eleventh OriginOS run:
# "boot-framework.oat ... dex file checksum", seconds to open or close an app).
# The image's own odrefresh (its ART module) does what Android does after an
# update: it checks those artifacts and compiles what no longer matches into
# /data/misc/apexdata/com.android.art, the stage's own /data, kept between
# sessions, so later sessions find them current in seconds. ART takes them as
# odsign verified (One UI's odsign.verification.success, shared). A collector
# change (ro.dalvik.vm.enable_uffd_gc, guest_props.sh) drops them first: they
# are built for one. Not with -Xforcejitzygote. Bounded: the boot animation runs
# meanwhile, and the zygote starts after 300 s whatever odrefresh did.
# ONEOS_GUEST_ODREFRESH=1 on, 0 off. On for vivo OriginOS since 0.4.73 and for
# every guest since 0.4.76: OneOS's framework and services jars replace the
# image's in every guest, so none could use its image's boot image (ColorOS 17
# on the owner's Fold, 11-10: "boot-framework.oat ... dex file checksum ...
# does not match", "Attempting to fall back to imageless running").
ODR=/apex/com.android.art/bin/odrefresh
case "${ONEOS_GUEST_ODREFRESH:-}" in
    0|1) ;;
    *) ONEOS_GUEST_ODREFRESH=1 ;;
esac
if [ "$ONEOS_GUEST_ODREFRESH" = 1 ] && [ "$ONEOS_GUEST_JIT_ZYGOTE" != 1 ] && [ -x "$ODR" ]; then
    ADC=/data/misc/apexdata/com.android.art
    GCNOW="enable_uffd_gc=$(getprop ro.dalvik.vm.enable_uffd_gc)"
    # The collector the zygote will run (ART's SysPropSaysUffdGc on a uffd kernel):
    # CMC, without read barriers, only with ro.dalvik.vm.enable_uffd_gc true and the
    # force_disable flag off; CC otherwise. A boot image is usable only when its oat
    # header's "concurrent-copying" says the same. The twelfth CN run's zygote ran CC
    # and refused the guest's boot image ("read barrier state mismatch (oat file:
    # false, runtime: true)"): artifacts made under One UI's CMC had stayed, because
    # odrefresh --compile checks the jars, not the collector, and oneos_gc was
    # written whatever odrefresh did. The header is read now, before and after.
    if [ "$(getprop ro.dalvik.vm.enable_uffd_gc)" = true ] &&
       [ "$(getprop persist.device_config.runtime_native_boot.force_disable_uffd_gc)" != true ]; then
        CCWANT=false
    else
        CCWANT=true
    fi
    boot_cc() { # the boot image's concurrent-copying value, or nothing
        [ -f "$ADC/dalvik-cache/arm64/boot.oat" ] &&
            head -c 4194304 "$ADC/dalvik-cache/arm64/boot.oat" 2>/dev/null | tr '\0' '\n' | grep -A 1 -x concurrent-copying | sed -n 2p
    }
    mkdir -p "$ADC" /data/misc/odrefresh
    CCHAVE=$(boot_cc)
    if [ -d "$ADC/dalvik-cache" ] && { [ "$(cat "$ADC/oneos_gc" 2>/dev/null)" != "$GCNOW" ] || { [ -n "$CCHAVE" ] && [ "$CCHAVE" != "$CCWANT" ]; }; }; then
        rm -rf "$ADC/dalvik-cache" "$ADC/cache-info.xml" "$ADC/oneos_gc"
        echo "[Pivoted Root] odrefresh: artifacts made for another collector removed ($GCNOW now; their concurrent-copying ${CCHAVE:-unknown}, the zygote's $CCWANT)"
    fi
    # 0.5.80 (owner, A36 One UI 9.5 beta 3, after the audio fix: "still jittery and laggy", the phone warm): the boot
    # image compiled with a profile for jars OneOS replaced. odrefresh builds the boot image speed-profile from the
    # image's /system/etc/boot-image.prof, which names each jar's dex checksum; framework_patched.jar has others, so
    # dex2oat dropped every framework.jar entry (profman: 31,810 of them resolve against the image's framework.jar,
    # none against OneOS's) and compiled none of the framework: boot.oat 5.5 MB for the whole boot class path (One UI
    # 9.0 on the phone: 14 MB for its ART jars alone + 9 MB for framework.jar), every ViewRootImpl method without
    # code, View/layout/drawing interpreted in every app, system_server's young collections every 3-5 s. The same
    # profile, rebuilt for OneOS's jars: profman reads it against the image's own jars (OneOS's binds peeled off in a
    # private mount namespace) and writes it again for the bound ones; bound over the image's for odrefresh. A36 live
    # (12-16): boot.oat 14.5 MB, system_server 1 young collection in 2 minutes of use instead of ~24, CPUs 52 C
    # instead of 66-70, "Much better". Every guest (owner: "same stuff for old or low/mid range devices", F55 ColorOS
    # "laggy again" 12-12): OneOS binds its framework.jar in all of them. ONEOS_GUEST_BOOT_PROFILE=0 keeps the image's.
    BPKEY=""
    case "${ONEOS_GUEST_BOOT_PROFILE:-}" in
        0|1) ;;
        *) ONEOS_GUEST_BOOT_PROFILE=1 ;;
    esac
    PM=/apex/com.android.art/bin/profman
    BPI=/system/etc/boot-image.prof
    if [ "$ONEOS_GUEST_BOOT_PROFILE" = 1 ] && [ -f "$BPI" ] && [ -x "$PM" ]; then
        BCPJ=$(printf '%s' "${BOOTCLASSPATH:-}" | tr ':' ' ')
        # The boot class path jars OneOS binds over the image's.
        BOUND=$(for j in $BCPJ; do awk -v j="$j" '$5 == j { print j; exit }' /proc/self/mountinfo; done)
        # Deduplicate by basename (keep first in BOOTCLASSPATH, matching DEX2OATBOOTCLASSPATH):
        # Android 17 / ColorOS 17 lists both /system/framework/framework-nfc.jar and
        # /apex/com.android.nfcservices/javalib/framework-nfc.jar; duplicate basenames make
        # profman --create-profile-from exit 255 with a 0-byte profile, leaving boot.oat
        # without compiled framework.jar / oplus-framework.jar methods.
        PA=""
        _bp_seen=":"
        for j in $BCPJ; do
            [ -f "$j" ] || continue
            _bp_bn=${j##*/}
            case "$_bp_seen" in *":$_bp_bn:"*) continue ;; esac
            _bp_seen="$_bp_seen$_bp_bn:"
            PA="$PA --apk=$j --dex-location=$j"
        done
        if [ -n "$BOUND" ]; then
            rm -f /data/oneos_boot-image.txt
            # The image's own jars and profile, in a mount namespace of its own (gone with it).
            BB=$BB BOUND="$BOUND" BPI=$BPI PM=$PM PA="$PA" "$BB" unshare -m /system/bin/sh -c '
                "$BB" mount --make-rprivate / 2>/dev/null || exit 1
                for m in $BOUND "$BPI"; do
                    n=0
                    while [ $n -lt 4 ] && awk -v m="$m" '"'"'$5 == m { f = 1 } END { exit !f }'"'"' /proc/self/mountinfo; do
                        "$BB" umount -l "$m" 2>/dev/null || break
                        n=$((n + 1))
                    done
                done
                exec "$PM" --dump-classes-and-methods --profile-file="$BPI" $PA > /data/oneos_boot-image.txt 2>/dev/null' 2>/dev/null
            bpn=$(wc -l < /data/oneos_boot-image.txt 2>/dev/null)
            bpk=$( { cat /data/oneos_boot-image.txt; for j in $BOUND; do ls -lnL "$j" 2>/dev/null | awk '{ print $5, $6, $7, $NF }'; done; } 2>/dev/null | cksum | awk '{ print $1 "-" $2 }')
            if [ "${bpn:-0}" -gt 0 ]; then
                if [ "$(cat /data/oneos_boot-image.key 2>/dev/null)" != "$bpk" ] || [ ! -s /data/oneos_boot-image.prof ]; then
                    rm -f /data/oneos_boot-image.prof /data/oneos_boot-image.key
                    "$PM" --create-profile-from=/data/oneos_boot-image.txt $PA --reference-profile-file=/data/oneos_boot-image.prof \
                        --output-profile-type=boot >/dev/null 2>&1 && echo "$bpk" > /data/oneos_boot-image.key
                fi
                bpr=$("$PM" --dump-classes-and-methods --profile-file=/data/oneos_boot-image.prof $PA 2>/dev/null | wc -l)
                bpo=$("$PM" --dump-classes-and-methods --profile-file="$BPI" $PA 2>/dev/null | wc -l)
                _bp_min=$((bpn * 95 / 100))
                if { [ "${bpr:-0}" -eq "$bpn" ] || { [ "${bpr:-0}" -ge "$_bp_min" ] && [ "${bpr:-0}" -gt "${bpo:-0}" ]; }; } && chmod 644 /data/oneos_boot-image.prof &&
                   { chcon u:object_r:system_file:s0 /data/oneos_boot-image.prof 2>/dev/null; true; } &&
                   "$BB" mount --bind /data/oneos_boot-image.prof "$BPI"; then
                    BPKEY=$bpk
                    echo "[Pivoted Root] boot profile: rebuilt for OneOS's $(echo $BOUND | tr ' ' '\n' | sed 's|.*/||' | tr '\n' ' ')($bpr entries resolve, the image's $bpo)"
                else
                    rm -f /data/oneos_boot-image.key
                    echo "[Pivoted Root] boot profile: !!! not rebuilt ($bpn entries read, ${bpr:-0} resolve in the new one); the image's kept"
                fi
            else
                echo "[Pivoted Root] boot profile: !!! the image's could not be read against its own jars; kept"
            fi
            rm -f /data/oneos_boot-image.txt
        fi
    fi
    # The jars the artifacts are made from (the boot class path's and the system
    # server's: size, time and path). Only for the case below where odrefresh
    # itself cannot say whether its artifacts are current.
    JARS=$(for j in $(printf '%s:%s:%s' "${BOOTCLASSPATH:-}" "${SYSTEMSERVERCLASSPATH:-}" "${STANDALONE_SYSTEMSERVER_JARS:-}" | tr ':' ' '); do
               ls -lnL "$j" 2>/dev/null | awk '{ print $5, $6, $7, $NF }'
           done | cksum 2>/dev/null | awk '{ print $1 "-" $2 }')
    t0=$(date +%s)
    # What was there before this start (A26 R3179: boot.oat gone at a later start, the cause not in the report).
    echo "--- before: boot.art $([ -f "$ADC/dalvik-cache/arm64/boot.art" ] && echo present || echo absent), $(ls "$ADC/dalvik-cache/arm64" 2>/dev/null | wc -l) arm64 files, cache-info.xml $([ -f "$ADC/cache-info.xml" ] && echo present || echo absent), oneos_gc '$(cat "$ADC/oneos_gc" 2>/dev/null)'" > /data/odrefresh.log
    if [ -f "$ADC/dalvik-cache/arm64/boot.art" ]; then
        # odrefresh --compile checks the jars against its cache-info.xml, not the profile, and took artifacts made from
        # other jars as current (A36 12-16: "current in 0 s" after services.jar changed, the old odex mapped). A new
        # profile, or jars other than the ones the artifacts were made from: all of it. Marked first, so a compile the
        # timeout cuts is finished by --compile at the next start instead of started again.
        why=""
        if [ -n "$BPKEY" ] && [ "$(cat "$ADC/oneos_bootprof" 2>/dev/null)" != "$BPKEY" ]; then
            why="the boot profile is new or changed"
        elif [ -n "$JARS" ] && [ -f "$ADC/oneos_jars" ] && [ "$(cat "$ADC/oneos_jars" 2>/dev/null)" != "$JARS" ]; then
            why="the jars are not the ones the artifacts were made from"
        fi
        if [ -n "$why" ]; then
            echo "--- $why: --force-compile" >> /data/odrefresh.log
            [ -n "$BPKEY" ] && echo "$BPKEY" > "$ADC/oneos_bootprof"
            [ -n "$JARS" ] && echo "$JARS" > "$ADC/oneos_jars"
            nice -n 10 timeout 300 "$ODR" --force-compile >> /data/odrefresh.log 2>&1; rc=$?
        else
            nice -n 10 timeout 300 "$ODR" --compile >> /data/odrefresh.log 2>&1; rc=$?
        fi
    else
        # No boot image of the guest's own: --compile would build only part of it and the step below would compile all
        # of it again (R3179: 69 s, the first pass wasted).
        rc=none
    fi
    # odrefresh takes the image's own primary boot image as usable and compiles only
    # the mainline extension on top of it, which dex2oat cannot load (OneOS's
    # framework.jar), and aborts in no time (thirteenth run: 0 files). Without a boot
    # image of the guest's own yet: all of it, once.
    if [ ! -f "$ADC/dalvik-cache/arm64/boot.art" ]; then
        echo "--- no boot image of the guest's own after --compile (exit $rc): --force-compile" >> /data/odrefresh.log
        nice -n 10 timeout 300 "$ODR" --force-compile >> /data/odrefresh.log 2>&1; rc=$?
    else
        # odrefresh died instead of answering (ColorOS 17 trial, 11-10: exit 134,
        # "assertion hasLastUpdateMillis() failed" on a module list entry;
        # guest_prepare.sh gives every entry one now): its artifacts were not
        # checked. Kept while the jars are the ones they were made from (ART
        # checks the checksums itself and would only fall back to compiling in
        # memory); other jars, after an update of the stage: all of it, once.
        case "$rc" in
            0|79|80|81|82|124) ;;
            *) if [ -n "$JARS" ] && [ "$(cat "$ADC/oneos_jars" 2>/dev/null)" != "$JARS" ]; then
                   echo "--- --compile ended with exit $rc and the jars are not the ones the artifacts were made from: --force-compile" >> /data/odrefresh.log
                   nice -n 10 timeout 300 "$ODR" --force-compile >> /data/odrefresh.log 2>&1; rc=$?
               else
                   echo "--- --compile ended with exit $rc; the jars are the ones the artifacts were made from: kept" >> /data/odrefresh.log
               fi ;;
        esac
    fi
    case "$rc" in
        0|80) [ -n "$JARS" ] && [ -f "$ADC/dalvik-cache/arm64/boot.art" ] && echo "$JARS" > "$ADC/oneos_jars" ;;
    esac
    # The profile the boot image was made with (none: the image's).
    case "$rc" in
        80) if [ -n "$BPKEY" ] && [ -f "$ADC/dalvik-cache/arm64/boot.art" ]; then echo "$BPKEY" > "$ADC/oneos_bootprof"; else rm -f "$ADC/oneos_bootprof"; fi ;;
    esac
    CCHAVE=$(boot_cc)
    # Once more only while the whole step stays near the 300 s the zygote waits for.
    if [ -n "$CCHAVE" ] && [ "$CCHAVE" != "$CCWANT" ] && [ $(( $(date +%s) - t0 )) -lt 120 ]; then
        echo "--- boot image concurrent-copying $CCHAVE, the zygote's $CCWANT: removed, --force-compile once more" >> /data/odrefresh.log
        rm -rf "$ADC/dalvik-cache" "$ADC/cache-info.xml"
        nice -n 10 timeout 240 "$ODR" --force-compile >> /data/odrefresh.log 2>&1; rc=$?
        CCHAVE=$(boot_cc)
    fi
    if [ -n "$CCHAVE" ] && [ "$CCHAVE" != "$CCWANT" ]; then
        # Never leave the zygote a boot image it refuses (it then builds one in memory
        # in every start): without one it takes the image's, as before odrefresh.
        rm -rf "$ADC/dalvik-cache" "$ADC/cache-info.xml" "$ADC/oneos_gc"
        echo "[Pivoted Root] odrefresh: !!! its boot image is for the other collector (concurrent-copying $CCHAVE, the zygote's $CCWANT) after a second compile; removed"
    elif [ -n "$CCHAVE" ]; then
        echo "$GCNOW" > "$ADC/oneos_gc"
    fi
    # ART's odrefresh exit codes (exit_code.h): 0 okay, 79 compilation required,
    # 80 compiled, 81 compilation failed, 82 cleanup failed.
    case "$rc" in 0) w="current" ;; 79) w="compilation needed" ;; 80) w="compiled" ;; 81) w="compilation failed" ;; 82) w="cleanup failed" ;; 124) w="timed out" ;; *) w="exit $rc" ;; esac
    echo "[Pivoted Root] odrefresh: $w in $(( $(date +%s) - t0 )) s ($(ls "$ADC/dalvik-cache/arm64" 2>/dev/null | wc -l) files in $ADC/dalvik-cache/arm64, concurrent-copying ${CCHAVE:-none}, the zygote's $CCWANT; /data/odrefresh.log)"
else
    echo "[Pivoted Root] odrefresh: not run (ONEOS_GUEST_ODREFRESH=$ONEOS_GUEST_ODREFRESH, JIT zygote $ONEOS_GUEST_JIT_ZYGOTE)"
fi
# Bring apps (0.4.75): the owner chose user apps on One UI and `bring-collect`
# copied each one's APKs and its One UI data into /data/oneos_bring. Only the
# restore script is written here; the UI Activator (oneos_switch.sh) runs it
# inside the guest's mount namespace once the guest's own package service
# answers. (Builds 101 and 102 started it from here: 101 trusted
# sys.boot_completed, which One UI had already set, and 102 waited for a
# system_server in this script's mount namespace, which never comes because
# zygote unshares its own. Neither ever installed anything.)
# 0.5.35: written whether or not /data/oneos_bring exists yet. A system set up fresh has no folder at
# its first start, and the first app brought from inside the guest (BringAppsActivity) makes it mid-session:
# the copy came through, but its install step runs this script, which had not been written, so nothing
# was installed (PixelOS on the A36, 11-21: com.fahadali.xgram copied, never in the guest). The watcher's
# own runs still need the folder and a copy waiting.
if [ ! -L /data/oneos_bring ]; then
    cat > /data/oneos_bring_restore.sh <<'BRINGEOF'
#!/system/bin/sh
# OneOS Bring apps, the guest's half (0.4.75 build 103). guest_start.sh writes
# this file at every boot and the UI Activator (oneos_switch.sh) runs it inside
# the guest's mount namespace once the guest's UI is up, so the package service
# that answers is the guest's own. For every app folder `bring-collect` left in
# /data/oneos_bring it installs the APKs and lays the copied One UI data over
# the fresh install with the guest's uid and label, so the app starts signed in.
#
# One way: nothing is written back to One UI. Safe to interrupt (the return to
# One UI kills it): the data is copied beside its place and swapped in, an app
# is marked applied only when all of it is there, and an unmarked app is done
# again at the next start. Everything it does and every answer of the package
# manager is in /data/oneos_bring.log, which the OneOS app shows on One UI.
BRING=/data/oneos_bring
LOG=/data/oneos_bring.log
GUEST_MARK=/data/oneos_genv.sh
HOST_MARK=/data/local/tmp/oneos/.oneos_stage
STOP=/data/oneos_rec_stop
GBB=/data/oneos_bin/busybox
NOTICE=1
CE=/data/user/0
DE=/data/user_de/0
PATH=/system/bin:$PATH
export PATH
umask 077

# Only ever in the guest: this replaces app data under /data/user/0, which on
# One UI would be One UI's own. The guest has its environment file and never
# sees the stage at its One UI path.
[ -f "$GUEST_MARK" ] || exit 0
[ ! -e "$HOST_MARK" ] || exit 0
[ -d "$BRING" ] && [ ! -L "$BRING" ] || exit 0

log() { echo "[$(date '+%m-%d %H:%M:%S')] $*" >> "$LOG"; }
is_dec() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ ${#1} -le 18 ]
}
is_package() {
    case "$1" in ''|.*|*.|*[!A-Za-z0-9._]*|*..*) return 1 ;; esac
    case "$1" in *.*) return 0 ;; *) return 1 ;; esac
}
first_line() {
    [ -f "$1" ] && [ ! -L "$1" ] || return 0
    head -n 1 "$1" 2>/dev/null
}
# The copy's stamp (when bring-collect finished it). 0 for a copy made before
# stamps (build 102); nothing while a copy is unfinished.
stamp_of() {
    s=$(first_line "$1/stamp")
    if is_dec "$s"; then echo "$s"; return; fi
    [ -e "$1/since" ] || [ -e "$1/stamp" ] || echo 0
}
stopping() { [ -e "$STOP" ]; }
short() { echo "$1" | tr '\n' ' ' | sed 's/[^A-Za-z0-9 ._:,()=\/-]/ /g' | cut -c1-240; }
notice() {
    [ "$NOTICE" = 1 ] || return 0
    timeout 10 cmd notification post -S bigtext -t "Apps from One UI" oneos_bring "$1" >/dev/null 2>&1
}
# The package manager, as root or (sys) as the system uid, which it never
# takes for an install over adb.
gpm() {
    gw=$1; gt=$2; shift 2
    if [ "$gw" = sys ]; then timeout "$gt" "$GBB" setuidgid 1000:1000 pm "$@"
    else timeout "$gt" pm "$@"; fi
}
pm_up() { gpm root 10 path android >/dev/null 2>&1; }
wait_pm() {
    i=0
    while ! pm_up; do
        stopping && return 1
        i=$((i + 1)); [ $i -lt 60 ] || return 1
        sleep 3
    done
}
empty() {
    for x in "$1"/* "$1"/.[!.]* "$1"/..?*; do
        [ -e "$x" ] || [ -L "$x" ] || continue
        rm -rf "$x"
    done
}

# "Verify apps over USB" would send every app to a scan first (and can ask on
# screen): off while this runs, and back to what it was afterwards (also when
# the last run was cut short: its saved value is still in the file).
VSAVE="$BRING/.verifier"
verifier_off() {
    if [ ! -f "$VSAVE" ]; then
        v=$(timeout 10 settings get global verifier_verify_adb_installs 2>/dev/null) || return 0
        echo "$v" > "$VSAVE"
    fi
    timeout 10 settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1
}
verifier_back() {
    [ -f "$VSAVE" ] || return 0
    v=$(first_line "$VSAVE")
    case "$v" in
        0|1) timeout 10 settings put global verifier_verify_adb_installs "$v" >/dev/null 2>&1 || return 0 ;;
        *) timeout 10 settings delete global verifier_verify_adb_installs >/dev/null 2>&1 || return 0 ;;
    esac
    rm -f "$VSAVE"
}

# One install attempt of $d/apk as <root|sys> with the given options. 0 when
# the package manager said Success; else 1 and $why holds its own words.
install_try() {
    who=$1; shift
    out=$(gpm "$who" 60 install-create "$@" 2>&1)
    sid=$(echo "$out" | sed -n 's/.*\[\([0-9][0-9]*\)\].*/\1/p' | head -n 1)
    if [ -z "$sid" ]; then why="no install session: $(short "$out")"; return 1; fi
    for a in "$d/apk"/*.apk; do
        [ -f "$a" ] && [ ! -L "$a" ] || continue
        name=${a##*/}
        size=$(stat -c %s "$a" 2>/dev/null)
        w=""
        # By path as root (the package service opens the file itself), else streamed to it.
        if [ "$who" = root ]; then w=$(gpm root 900 install-write -S "$size" "$sid" "$name" "$a" 2>&1); fi
        case "$w" in *Success*) how=path; continue ;; esac
        w=$(gpm "$who" 900 install-write -S "$size" "$sid" "$name" - < "$a" 2>&1)
        case "$w" in *Success*) how=stdin; continue ;; esac
        w=$(cat "$a" | gpm "$who" 900 install-write -S "$size" "$sid" "$name" - 2>&1)
        case "$w" in *Success*) how=pipe; continue ;; esac
        gpm "$who" 20 install-abandon "$sid" >/dev/null 2>&1
        why="the installer did not take $name: $(short "$w")"
        return 1
    done
    out=$(gpm "$who" 300 install-commit "$sid" 2>&1)
    case "$out" in *Success*) return 0 ;; esac
    gpm "$who" 20 install-abandon "$sid" >/dev/null 2>&1
    why=$(short "$out")
    [ -n "$why" ] || why="the installer gave no answer in 5 minutes"
    return 1
}

# What no second try changes (the guest has another build of the app, or an
# APK this system cannot run): said once, tried again only with a new copy.
final_reason() {
    case "$1" in
        *UPDATE_INCOMPATIBLE*|*INVALID_APK*|*NO_MATCHING_ABIS*|*OLDER_SDK*|*PARSE_FAILED*|*NO_CERTIFICATES*|*MISSING_SPLIT*|*ALREADY_EXISTS*) return 0 ;;
    esac
    return 1
}

# Include system packages disabled or uninstalled for this guest user.
guest_has_system_app() {
    gpm root 20 list packages -s -u --user 0 "$1" 2>/dev/null | grep -Fxq "package:$1"
}

# Installs $pkg from $d/apk. 0: installed, or the guest keeps its own newer
# version ($kept=1); 1: not installed and $why says why.
install_app() {
    kept=0
    n=0
    for a in "$d/apk"/*.apk; do [ -f "$a" ] && [ ! -L "$a" ] && n=$((n + 1)); done
    [ $n -gt 0 ] || { why="the copy has no APK"; return 1; }
    if [ "$system_copy" = 1 ]; then
        if guest_has_system_app "$pkg"; then
            why="the guest already has this system app (ALREADY_EXISTS)"
            return 1
        fi
        # Install only if absent, with the guest's ordinary application permissions.
        install_try root -R --user 0
        return $?
    fi
    vend=""
    gpm root 20 path com.android.vending >/dev/null 2>&1 && vend="-i com.android.vending"
    round=0
    while :; do
        for attempt in "root -r -g $vend --user 0" "root -r --user 0" "sys -r -g $vend --user 0" "sys -r --user 0"; do
            stopping && { why="the system was closing"; return 1; }
            case "$attempt" in sys*) [ -x "$GBB" ] || continue ;; esac
            if install_try $attempt; then
                log "$pkg: installed ($n APK, as ${attempt%% *}, by $how)"
                return 0
            fi
            log "$pkg: install as ${attempt%% *} did not work: $why"
            case "$why" in
                *VERSION_DOWNGRADE*)
                    if gpm root 20 path "$pkg" >/dev/null 2>&1; then kept=1; return 0; fi ;;
            esac
            final_reason "$why" && return 1
            case "$why" in *INSUFFICIENT_STORAGE*) return 1 ;; esac
        done
        round=$((round + 1)); [ $round -lt 2 ] || return 1
        sleep 10
        wait_pm || { why="the package manager stopped answering"; return 1; }
    done
}

# Lays the copy <src> over the app's data folder <dst>: copied beside its
# place inside <dst> (same quota project, so the swap is a rename), given the
# app's uid and the folder's own label, then swapped in. 0 done; 1 and $why.
restore_dir() {
    src=$1; dst=$2
    [ -d "$src" ] && [ ! -L "$src" ] || return 0
    if [ -L "$dst" ]; then why="$dst is a link"; return 1; fi
    if [ ! -d "$dst" ]; then
        mkdir -p "$dst" && chown "$uid:$uid" "$dst" && chmod 700 "$dst" || { why="could not make $dst"; return 1; }
        other=$(stat -c %C "$CE/$pkg" 2>/dev/null)
        case "$other" in u:object_r:*) chcon "$other" "$dst" 2>/dev/null ;; *) restorecon -D "$dst" 2>/dev/null ;; esac
    fi
    ctx=$(stat -c %C "$dst" 2>/dev/null)
    tmp="$dst/.oneos_bring_tmp"
    rm -rf "$tmp"
    need=$(du -sk "$src" 2>/dev/null | cut -f1)
    free=$(df -k "$dst" 2>/dev/null | awk 'NR == 2 { print $4 }')
    if is_dec "$need" && is_dec "$free" && [ "$free" -lt $((need + 262144)) ]; then
        why="not enough free space for its data ($((need / 1024)) MB)"; return 1
    fi
    mkdir "$tmp" || { why="could not write in $dst"; return 1; }
    cp -a "$src/." "$tmp/" 2>>"$LOG" || log "$pkg: some of its ${src##*/} data did not copy"
    chown -hR "$uid:$uid" "$tmp" 2>/dev/null
    case "$ctx" in
        u:object_r:*) chcon -hR "$ctx" "$tmp" 2>>"$LOG" || log "$pkg: could not label its ${src##*/} data ($ctx)" ;;
        *) log "$pkg: no label read from $dst, restorecon used"; restorecon -RD "$tmp" 2>>"$LOG" ;;
    esac
    chmod 700 "$tmp"
    stopping && { rm -rf "$tmp"; why="the system was closing"; return 1; }
    timeout 20 am force-stop "$pkg" >/dev/null 2>&1
    # What the fresh install (or the last bring) left goes; the cache folders
    # stay, emptied. Then the copy moves into place.
    for e in "$dst"/* "$dst"/.[!.]* "$dst"/..?*; do
        [ -e "$e" ] || [ -L "$e" ] || continue
        case "${e##*/}" in
            .oneos_bring_tmp) continue ;;
            cache|code_cache) if [ -d "$e" ] && [ ! -L "$e" ]; then empty "$e"; continue; fi ;;
        esac
        rm -rf "$e"
    done
    for e in "$tmp"/* "$tmp"/.[!.]* "$tmp"/..?*; do
        [ -e "$e" ] || [ -L "$e" ] || continue
        to="$dst/${e##*/}"
        if [ -e "$to" ] || [ -L "$to" ]; then rm -rf "$to"; fi
        mv "$e" "$to" || { why="could not move ${e##*/} into place"; return 1; }
    done
    rmdir "$tmp" 2>/dev/null || rm -rf "$tmp"
    return 0
}

restore_one() {
    pkg=$1; stamp=$2
    d="$BRING/$pkg"
    why=""
    system_copy=0
    if [ -f "$d/system" ] && [ ! -L "$d/system" ]; then system_copy=1; fi
    log "$pkg: starting (copy $stamp)"
    if ! install_app; then
        echo "$stamp $why" > "$d/failed"
        log "$pkg: NOT brought: $why"
        return 1
    fi
    if [ "$system_copy" = 0 ]; then
        uid=$(gpm root 20 list packages -U "$pkg" 2>/dev/null | sed -n "s/^package:$pkg uid:\([0-9][0-9]*\).*/\1/p" | head -n 1)
        is_dec "$uid" || uid=$(stat -c %u "$CE/$pkg" 2>/dev/null)
        if ! is_dec "$uid" || [ "$uid" -lt 10000 ]; then
            why="installed, but the system gave no app uid for it"
            echo "$stamp $why" > "$d/failed"
            log "$pkg: NOT brought: $why"
            return 1
        fi
        if ! { restore_dir "$d/ce" "$CE/$pkg" && restore_dir "$d/de" "$DE/$pkg"; }; then
            echo "$stamp $why" > "$d/failed"
            log "$pkg: NOT brought: $why"
            return 1
        fi
    fi
    echo "$stamp" > "$d/applied.new" && mv -f "$d/applied.new" "$d/applied" || { log "$pkg: could not mark it applied"; return 1; }
    rm -f "$d/failed"
    rm -rf "$d/apk" "$d/ce" "$d/de"
    if [ "$system_copy" = 1 ]; then log "$pkg: ready (installed as a regular app)"
    elif [ $kept = 1 ]; then log "$pkg: ready (data restored; the newer version already here was kept; uid $uid, label $ctx)"
    else log "$pkg: ready (installed and data restored; uid $uid, label $ctx)"; fi
    return 0
}

# One run at a time (a soft reboot of the guest starts the Activator's pass again).
# "early" (build 106): the Activator also starts this as soon as the guest's
# system_server is there, so the apps are in the launcher when it comes up and
# not 10-15 s later (owner, 11-10). The early run waits below; the Activator's
# later start finds it alive and only leaves it the go file.
MODE=${1:-}
GO="$BRING/.go"
if [ -f "$BRING/.pid" ]; then
    old=$(first_line "$BRING/.pid")
    if is_dec "$old" && [ "$old" != "$$" ] && grep -q oneos_bring_restore "/proc/$old/cmdline" 2>/dev/null; then
        [ "$MODE" = early ] || : > "$GO"
        exit 0
    fi
fi
echo $$ > "$BRING/.pid"
[ "$MODE" = early ] && rm -f "$GO"

# Removed in OneOS on One UI (0.5.07, root verb bring-forget): its copy is gone and
# its name is in .forget; the app goes from this system too. An app brought again
# since (a copy waits) stays. The list is done once, then removed.
if [ -s "$BRING/.forget" ] && [ ! -L "$BRING/.forget" ]; then
    if wait_pm; then
        while read -r fp; do
            is_package "$fp" || continue
            [ -d "$BRING/$fp" ] && continue
            guest_has_system_app "$fp" && continue
            gpm root 20 path "$fp" >/dev/null 2>&1 || continue
            out=$(gpm root 60 uninstall "$fp" 2>&1)
            log "$fp: removed (taken off the list in OneOS on One UI): $(short "$out")"
        done < "$BRING/.forget"
        rm -f "$BRING/.forget"
    else
        log "the package manager did not answer; removed apps go at the next start"
    fi
fi

# What waits: a finished copy that is not applied yet.
pending=""; count=0
for d in "$BRING"/*; do
    [ -d "$d" ] && [ ! -L "$d" ] || continue
    pkg=${d##*/}
    is_package "$pkg" || continue
    stamp=$(stamp_of "$d")
    [ -n "$stamp" ] || continue
    if [ "$(first_line "$d/applied")" = "$stamp" ]; then
        # Applied; what a cut-short clean-up left of the copy goes now.
        rm -rf "$d/apk" "$d/ce" "$d/de"
        continue
    fi
    [ -d "$d/apk" ] || continue
    f=$(first_line "$d/failed")
    case "$f" in "$stamp "*) final_reason "$f" && continue ;; esac
    pending="$pending $pkg"; count=$((count + 1))
done
if [ $count = 0 ]; then
    [ -f "$VSAVE" ] && pm_up && verifier_back
    rm -f "$BRING/.pid"
    exit 0
fi

if [ -f "$LOG" ] && [ "$(stat -c %s "$LOG" 2>/dev/null || echo 0)" -gt 262144 ]; then
    tail -n 200 "$LOG" > "$LOG.new" && mv -f "$LOG.new" "$LOG"
fi
log "start: $count app(s) to bring:$pending${MODE:+ ($MODE)}"
if [ "$MODE" = early ]; then
    # Until the guest's user 0 is unlocked (its app data is there) and its
    # package service answers, or the Activator's later start says go (what
    # build 105 waited for). Neither in 10 minutes: left to the later start.
    i=0; went=""
    while [ $i -lt 600 ]; do
        if stopping; then rm -f "$BRING/.pid"; exit 0; fi
        if [ -e "$GO" ]; then went="the Activator's start"; break; fi
        case "$(timeout 10 am get-started-user-state 0 2>/dev/null)" in
            *RUNNING_UNLOCKED*) if pm_up; then went="user 0 unlocked"; break; fi ;;
        esac
        i=$((i + 1)); sleep 1
    done
    rm -f "$GO"
    if [ -z "$went" ]; then
        log "early: the guest's user was not unlocked in 10 minutes; they come with the Activator's start"
        rm -f "$BRING/.pid"
        exit 0
    fi
    log "early: $went after $i s"
fi
if ! wait_pm; then
    log "the package manager did not answer; they come at the next start"
    rm -f "$BRING/.pid"
    exit 0
fi
notice "Bringing $count app(s) over from One UI. Keep this system open until they are ready."
verifier_off
ok=0; bad=0
for pkg in $pending; do
    if stopping; then log "the system is closing; the rest comes at the next start"; break; fi
    wait_pm || { log "the package manager stopped answering; the rest comes at the next start"; break; }
    stamp=$(stamp_of "$BRING/$pkg")
    [ -n "$stamp" ] || continue
    if restore_one "$pkg" "$stamp"; then ok=$((ok + 1)); else bad=$((bad + 1)); fi
done
verifier_back
log "done: $ok ready, $bad not brought"
if [ $bad = 0 ] && [ $ok -gt 0 ]; then notice "$ok app(s) from One UI are ready, with their data."
elif [ $ok -gt 0 ]; then notice "$ok app(s) from One UI are ready; $bad could not be brought (OneOS on One UI says why)."
elif [ $bad -gt 0 ]; then notice "$bad app(s) could not be brought from One UI (OneOS on One UI says why)."
fi
rm -f "$BRING/.pid"
exit 0
BRINGEOF
    chmod 700 /data/oneos_bring_restore.sh
    echo "[Pivoted Root] Bring apps: restore script written; the UI Activator runs it once the guest is up (/data/oneos_bring.log)"
else
    rm -f /data/oneos_bring_restore.sh
fi
# servicemanager diagnostics (0.5.09): on the Galaxy A34 SM-A346B with One UI 9
# every system dies because One UI's servicemanager answers the guest's add and
# find with "SELinux denied for service" (system_server's addService; gvld
# "didn't start" for StorageManagerService) while getenforce says Permissive and
# no avc line is logged (0.5.04+ reports 5d899189, ba9db9f5, 4a805de5). What the
# kernel and servicemanager see, now and once the guest framework runs, into
# /data/oneos_sm_diag.log (collected with the guest's other logs). Read only.
sm_diag() {
    {
        echo "== $1 $(date +%T)"
        sm=$(pidof servicemanager 2>/dev/null | cut -d' ' -f1)
        echo "enforce=$(cat /sys/fs/selinux/enforce 2>/dev/null) getenforce=$(getenforce 2>/dev/null) deny_unknown=$(cat /sys/fs/selinux/deny_unknown 2>/dev/null) reject_unknown=$(cat /sys/fs/selinux/reject_unknown 2>/dev/null)"
        echo "servicemanager pid=$sm ctx=$(cat /proc/$sm/attr/current 2>/dev/null | tr -d '\0') exe=$(ls -l /proc/$sm/exe 2>/dev/null | sed 's/.*-> //')"
        echo "this shell ctx=$(cat /proc/self/attr/current 2>/dev/null | tr -d '\0') uid=$(id -u)"
        for n in gvld vold android.system.vold.IVold/default activity package; do
            echo "service check $n: $(service check "$n" 2>&1 | head -n 1)"
        done
        z=$(pidof zygote64 2>/dev/null | cut -d' ' -f1); ss=$(pidof system_server 2>/dev/null | cut -d' ' -f1)
        [ -n "$z" ] && echo "zygote64 $z ctx=$(cat /proc/$z/attr/current 2>/dev/null | tr -d '\0')"
        [ -n "$ss" ] && echo "system_server $ss ctx=$(cat /proc/$ss/attr/current 2>/dev/null | tr -d '\0')"
        echo "-- kernel: servicemanager, avc and SELinux lines (last 40)"
        dmesg 2>/dev/null | grep -iE 'servicemanager|avc:|selinux|security_compute|context' | tail -n 40 | cut -c1-300
    } >> /data/oneos_sm_diag.log 2>&1
}
sm_diag "before zygote"
( sleep 45; sm_diag "45 s after zygote" ) &
# OneOS: netd is already up with host sdk_full (36.0); now set sdk_full to match
# the guest's ro.build.version.sdk so PackageManagerService does not abort on mismatch.
_g_sdk_full=$(sed -n 's/^ro\.build\.version\.sdk_full=//p' /system/build.prop 2>/dev/null | tail -n 1)
if [ -f /data/resetprop ] && [ -n "$_g_sdk_full" ] && [ "${_g_sdk_full%%.*}" = "$(getprop ro.build.version.sdk)" ] && [ "$_g_sdk_full" != "$(getprop ro.build.version.sdk_full)" ] && [ -x /data/resetprop ]; then
    _h_sdk_full=$(getprop ro.build.version.sdk_full)
    /data/resetprop -n ro.build.version.sdk_full "$_g_sdk_full" 2>/dev/null && echo "[Pivoted Root] sdk_full: $_h_sdk_full -> $_g_sdk_full (after netd)"
fi
rm -f /data/resetprop 2>/dev/null || true
# Galaxy Tab A9 (gta9/gta9wifi, 800x1340 at 213 dpi = sw601dp): 240 dpi gives sw533dp in portrait
# so SystemUI uses single-column Quick Settings and a centered lockscreen clock, plus MediaTek MT8781
# vendor-maximum CPU/GPU clocks (no overclock) and conservative swap tuning. Vendor thermal policy remains active.
case "${ONEOS_PROFILE:-}" in
    # 0.5.77: the Galaxy Tab A11 (gta11wifi, SM-X130) has the same MT8781 and 800x1340 213 dpi screen.
    gta9|gta9wifi|gta11wifi)
        # MT8781 is Mali-G57, not Adreno/kgsl. Do not force SkiaGL: upstream
        # guest_props.sh also leaves Vulkan RenderEngine enabled for Mali.
        echo 10 > /proc/sys/vm/swappiness 2>/dev/null || true
        # CPU: raise the scaling ceiling to the vendor hardware maximum on every
        # policy cluster (policy0 little 2.0 GHz, policy6 big 2.2 GHz).
        # Leave the governor untouched: schedutil/sugov_ext scale with load and
        # drop back at idle. Forcing "performance" would pin all cores at max
        # permanently, burning power and heat for no gain at rest.
        for _p in /sys/devices/system/cpu/cpufreq/policy*; do
            _hw=$(cat "$_p/cpuinfo_max_freq" 2>/dev/null)
            [ -n "$_hw" ] && echo "$_hw" > "$_p/scaling_max_freq" 2>/dev/null || true
        done
        # Mali-G57 max: 1100 MHz. Raise the devfreq ceiling to vendor maximum.
        # The governor (simple_ondemand) stays in place and scales with GPU load.
        if [ -r /sys/class/devfreq/13000000.mali/available_frequencies ]; then
            _gmax=$(cat /sys/class/devfreq/13000000.mali/available_frequencies | tr ' ' '\n' | sort -n | tail -n 1)
            [ -n "$_gmax" ] && echo "$_gmax" > /sys/class/devfreq/13000000.mali/max_freq 2>/dev/null || true
        fi
        # Samsung's vendor.samsung.hardware.hyper-service sets custom_boost_gpu_freq=37
        # (GED level 37 = 390 MHz floor lock), pinning the Mali DVFS at idle speed
        # even though the ceiling (custom_upbound_gpu_freq=0 = level 0 = 1100 MHz)
        # is already open. Write 0 to remove the floor lock; simple_ondemand then
        # scales freely from idle up to 1100 MHz based on actual GPU load.
        echo 0 > /sys/kernel/ged/hal/custom_boost_gpu_freq 2>/dev/null || true
        echo "[Pivoted Root] GTA9 perf: CPU ceiling -> vendor max (governor unchanged); Mali ceiling 1100 MHz; GED boost floor cleared"
        # GTA9 maximum-performance mode: vendor-maximum only, no overclocking.
        # Restore every cpufreq policy and Mali devfreq to its own cpuinfo/available maximum.
        (
            _i=0
            while [ $_i -lt 60 ]; do
                if [ "$(getprop sys.boot_completed)" = 1 ] && service check window 2>/dev/null | grep -q ": found"; then
                    wm density 240 2>/dev/null && echo "[Pivoted Root] ${ONEOS_PROFILE} density set to 240 dpi" >> /data/takeover.log 2>&1
                    break
                fi
                sleep 2; _i=$((_i + 1))
            done
        ) &
        ;;
esac

# Bluetooth: rely on OneOS's MediaTek BQR/A2DP first-session recovery and A2DP
# stream nudge above. Do not dispatch synthetic media keys or overwrite the user's
# stream volume: the guest shell has no supported active-A2DP setter, and forcing
# play/pause or volume=7 caused unwanted playback/volume reduction.

echo "[Pivoted Root] Launching guest Zygote & SystemServer via zygote_exec..."
if [ -f /data/oneos_root/enabled ]; then
    /system/bin/sh /data/oneos_runtime.sh pre || exit 3
    /system/bin/sh /data/oneos_runtime.sh late > /data/adb/oneos/run/late.log 2>&1 &
    exec /data/adb/oneos/bin/su --launch
fi
exec /data/zygote_exec
