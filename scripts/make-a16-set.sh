#!/bin/sh
# A One UI 8 set (an Android 17 guest on a phone held on One UI 8 / 8.5, Android 16: the Galaxy S22 series) from an
# existing AOSP-family set and its own image, as x9u_in_1105_a16 r1-r8 was made by hand for ColorOS 17.
# 0.5.57 (owner 12-03: "add evox to s22 this build", then the same for PixelOS, InfinityX and LineageOS).
#
#   1. <out dir> = a hard-link copy of <source set dir> (cp -al). Every file changed below is removed and written
#      anew, never edited in place: the source set shares the inodes.
#   2. One UI 9.5's camera files go (framework_patched_oneui95.jar, libcamera_client_patched_oneui95.so: One UI 9.5
#      phones only).
#   3. The source set's own guard jars (every patch they carry is kept) get, in one decode each
#      (scripts/a16-patch-chain.py through scripts/patch-built-jar.sh):
#        services_patched.jar: a16_connectivity_compat.py (ONEOS_A16CC_ABSENT_OK=1), a16_call_listener_stub.py,
#          a16_bootphase_connectivity.py, then guest_prox_hover.py, guest_seh_touch_refresh.py, guest_face_own.py,
#          coloros_sc_brightness_auto.py (prints nothing and changes nothing outside ColorOS)
#        telephony-common_patched.jar: a16_connectivity_compat.py, then guest_signal_gate.py
#        framework_patched.jar: a16_connectivity_compat.py
#      A patcher that fails stops the script (nothing forced); one with nothing to do says so.
#   4. framework_patched_oneui8.jar / framework_patched_oneui85.jar: a16_camera.py on the new framework_patched.jar
#      with the image's own camera interface classes (One UI 8's and One UI 8.5's camera codes); the camera Proxy class
#      moved to the roomiest dex when its own is at the method id limit (scripts/a16-dex-move.py).
#   5. The image's own Android 17 modules One UI 8 cannot lend (PackageSets.A16_EXTRA_PAYLOADS), and nfcservices,
#      npumanager, telephonycore, webapp when the image's SystemServiceRegistry / TelephonyFrameworkInitializer call
#      their initializers (x9u_in_1105_a16 r2/r3: the zygote died on each missing one). A payload the set already
#      has is kept (it is the image's).
#   6. tethering_connectivity_native_a17.so from the image's tethering module (PackageSets.A17_CONNECTIVITY_NATIVE).
#   7. oneos-apex-requires.txt made again over every payload, when the source set has one.
#   8. guards.txt: the source's, without the hash lines of the files replaced or removed, plus A16_NOTE as a comment
#      and the new hash lines.
# Then the OneOS helper calls of every jar are checked (check-oneos-refs.py) and each file's sha256 and size listed.
#
# Usage: A16_NOTE="<guards.txt comment>" scripts/make-a16-set.sh <source set dir> <image: raw ext4, .img.gz, or a folder/ of pulled files> <out dir>
# A16_WORK: where the image is unpacked (default $TMPDIR or /tmp; ~7 GB for a .gz). The source must be a plain set (no
# a16 patches yet); to change an a16 set afterwards, run scripts/patch-built-jar.sh on its jar as before.
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SRC="$1"; IMG_IN="$2"; OUT="$3"
[ -d "$SRC" ] && [ -e "$IMG_IN" ] && [ -n "$OUT" ] && [ -n "${A16_NOTE:-}" ] ||
    { echo "usage: A16_NOTE=<comment> $0 <source set dir> <image raw or .img.gz> <out dir>" >&2; exit 2; }
SRC=$(cd "$SRC" && pwd)
APKTOOL=${APKTOOL:-$(ls "$ROOT"/mysticgsi/tools/apktool/apktool.jar "$ROOT"/mysticgsi/tools/apktool/*.jar 2>/dev/null | head -1)}
[ -f "$APKTOOL" ] || { echo "apktool jar not found (APKTOOL=...)" >&2; exit 2; }
export APKTOOL
DEBUGFS=$(command -v debugfs || echo /usr/sbin/debugfs)
EXTRACT_EROFS=${EXTRACT_EROFS:-$ROOT/mysticgsi/tools/bin/Linux/x86_64/extract.erofs}
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
P="$ROOT/switcher/patches"
SERVICES_CHAIN="$P/a16_connectivity_compat.py $P/a16_call_listener_stub.py $P/a16_bootphase_connectivity.py $P/guest_prox_hover.py $P/guest_seh_touch_refresh.py $P/guest_fp_own.py $P/guest_face_own.py $P/coloros_sc_brightness_auto.py $P/guest_fp_own_hidl.py $P/guest_udfps_hidl_location.py $P/guest_samsung_extended_brightness.py"
TELEPHONY_CHAIN="$P/a16_connectivity_compat.py $P/guest_signal_gate.py"
FRAMEWORK_CHAIN="$P/a16_connectivity_compat.py"
# For One UI 7 (AP3A) hosts, determine below whether libbinder.so needs native libo.so translation
# (prebuilt/OEM GSIs) or already uses AP3A slots from source (in which case a15_servicemanager.py
# handles Java ServiceManager). Never enable both together (would double-translate Java calls).
A15_LIBBINDER_PATCHED=0
# PackageSets.A16_EXTRA_PAYLOADS.
EXTRA_PAYLOADS="conscrypt profiling os.statsd media media.swcodec resolv ipsec uwb devicelock scheduling neuralnetworks tzdata uprobestats"
for j in services_patched.jar framework_patched.jar telephony-common_patched.jar guards.txt; do
    [ -f "$SRC/$j" ] || { echo "$SRC has no $j: not a set this script knows" >&2; exit 2; }
done
# 0.5.69 (Infinity-X): guest_seh_touch_refresh.py extends OneOSSehTouch, which only the sets built with guest_seh_touch.py
# carry (Evolution X, PixelOS, LineageOS); a set without it keeps its touch as it is.
if ! grep -q 'guest_seh_touch' "$SRC/guards.txt"; then
    SERVICES_CHAIN=$(echo "$SERVICES_CHAIN" | sed "s# $P/guest_seh_touch_refresh.py##")
    echo "$SRC has no OneOSSehTouch (guards.txt names no guest_seh_touch): guest_seh_touch_refresh.py left out"
fi
# A16_SKIP="<patcher> ...": patchers left out of every chain. 12-12 HyperOS 4 Global: guest_prox_hover.py (Xiaomi's
# DisplayPowerProximityStateController has no 250 ms far debounce; hyper-hk never had the hover-sensor fallback).
for k in ${A16_SKIP:-}; do
    SERVICES_CHAIN=$(echo "$SERVICES_CHAIN" | sed "s# $P/$k##")
    TELEPHONY_CHAIN=$(echo "$TELEPHONY_CHAIN" | sed "s# $P/$k##")
    echo "A16_SKIP: $k left out"
done
if grep -q 'a16_connectivity_compat' "$SRC/guards.txt"; then
    echo "$SRC is already a One UI 8 set (guards.txt names a16_connectivity_compat): use patch-built-jar.sh on it" >&2; exit 2
fi

WORK=$(mktemp -d "${A16_WORK:-${TMPDIR:-/tmp}}/a16set.XXXXXX")
trap 'rm -rf "$WORK"' EXIT

# The image. A folder instead holds the few files read from it, pulled with scripts/image-pull.py (no 10 GB unpack;
# 12-12 HyperOS 4 Global for the S22s): system/build.prop, system/framework/framework.jar, system/apex/*.
img_dump() {  # <path in the image, from /> <out file>
    if [ -d "$IMG" ]; then cp "$IMG$1" "$2" 2>/dev/null || true; else "$DEBUGFS" -R "dump $1 $2" "$IMG" 2>/dev/null; fi
}
case "$IMG_IN" in
    */) IMG=${IMG_IN%/} ;;
    *.gz)
        echo "image: unpacking $IMG_IN"
        if command -v pigz >/dev/null 2>&1; then pigz -dc "$IMG_IN" > "$WORK/system.raw"; else gzip -dc "$IMG_IN" > "$WORK/system.raw"; fi
        IMG="$WORK/system.raw" ;;
    *) IMG="$IMG_IN" ;;
esac
[ -d "$IMG_IN" ] && IMG=${IMG_IN%/}
if [ -d "$IMG" ]; then
    IMG_SDK=$(sed -n 's/^ro\.\(system\.\)\{0,1\}build\.version\.sdk=//p' "$IMG/system/build.prop" 2>/dev/null | tail -n 1)
    [ "$IMG_SDK" = 37 ] || { [ "${ONEOS_HOST_ONEUI7:-0}" = 1 ] && [ "$IMG_SDK" = 36 ]; } ||
        { echo "$IMG_IN: SDK '$IMG_SDK', a One UI 8 set is for an Android 17 (SDK 37) image" >&2; exit 1; }
    echo "image: files pulled into $IMG (SDK $IMG_SDK)"
else
[ "$(od -An -tx2 -j1080 -N2 "$IMG" | tr -d ' ')" = ef53 ] || { echo "$IMG_IN: not an ext4 system image" >&2; exit 1; }
IMG_SDK=$("$DEBUGFS" -R "cat /system/build.prop" "$IMG" 2>/dev/null | sed -n 's/^ro\.\(system\.\)\{0,1\}build\.version\.sdk=//p' | tail -n 1)
[ "$IMG_SDK" = 37 ] || { [ "${ONEOS_HOST_ONEUI7:-0}" = 1 ] && [ "$IMG_SDK" = 36 ]; } ||
    { echo "$IMG_IN: SDK '$IMG_SDK', a One UI 8 set is for an Android 17 (SDK 37) image" >&2; exit 1; }
echo "image: $(sha256sum "$IMG" | cut -c1-64) ($(stat -c %s "$IMG") bytes, SDK $IMG_SDK)"
fi

# The out dir: a fresh hard-link copy of the source.
if [ -e "$OUT" ]; then
    [ "$(stat -c %i "$OUT/services_patched.jar" 2>/dev/null)" = "$(stat -c %i "$SRC/services_patched.jar")" ] ||
        { echo "$OUT exists and is not a fresh hard-link copy of $SRC: remove it or name another" >&2; exit 1; }
    echo "out: $OUT (an existing hard-link copy of $SRC)"
else
    cp -al "$SRC" "$OUT"
    echo "out: $OUT (hard-link copy of $SRC)"
fi
OUT=$(cd "$OUT" && pwd)
# <name> <new file>: a new inode in $OUT (the old name may be a link to the source set's file).
put() {
    rm -f "$OUT/$1"
    mv "$2" "$OUT/$1"
    chmod 0664 "$OUT/$1"
}

for f in framework_patched_oneui95.jar libcamera_client_patched_oneui95.so; do
    if [ -e "$OUT/$f" ]; then rm -f "$OUT/$f"; echo "removed $f (One UI 9.5 phones only)"; fi
done

if [ "${ONEOS_HOST_ONEUI7:-0}" = 1 ]; then
    img_dump /system/lib64/libbinder.so "$WORK/libbinder64.so"
    if [ -s "$WORK/libbinder64.so" ]; then
        st64=$(python3 -I "$P/patch_libbinder_ap3a.py" "$WORK/libbinder64.so" "$WORK/libbinder64_ap3a.so")
        if [ "$st64" = PATCHED ] && [ -s "$WORK/libbinder64_ap3a.so" ]; then
            A15_LIBBINDER_PATCHED=1
            put libbinder64_ap3a.so "$WORK/libbinder64_ap3a.so"
            cp "$ROOT/switcher/assets/libo_arm64.so" "$WORK/libo_arm64.so" && put libo_arm64.so "$WORK/libo_arm64.so"
            img_dump /system/lib/libbinder.so "$WORK/libbinder32.so"
            if [ -s "$WORK/libbinder32.so" ]; then
                st32=$(python3 -I "$P/patch_libbinder_ap3a.py" "$WORK/libbinder32.so" "$WORK/libbinder32_ap3a.so")
                if [ "$st32" = PATCHED ] && [ -s "$WORK/libbinder32_ap3a.so" ]; then
                    put libbinder32_ap3a.so "$WORK/libbinder32_ap3a.so"
                    cp "$ROOT/switcher/assets/libo_arm32.so" "$WORK/libo_arm32.so" && put libo_arm32.so "$WORK/libo_arm32.so"
                fi
            fi
            echo "One UI 7 (AP3A): staged libbinder64_ap3a.so + libo_arm64.so (native+Java ISM bridge; skipping a15_servicemanager.py)"
        else
            FRAMEWORK_CHAIN="$FRAMEWORK_CHAIN $P/a15_servicemanager.py"
            echo "One UI 7 (AP3A): guest libbinder.so already AP3A-slot; enabling a15_servicemanager.py for Java"
        fi
    fi
fi

# <jar> <patchers>: the source set's jar through the chain.
patch_jar() {
    j=$1; shift
    echo "== $j: $(for p in "$@"; do basename "$p"; done | tr '\n' ' ')"
    A16_CHAIN="$*" ONEOS_A16CC_ABSENT_OK=1 sh "$ROOT/scripts/patch-built-jar.sh" "$SRC/$j" "$ROOT/scripts/a16-patch-chain.py" "$WORK/$j"
    put "$j" "$WORK/$j"
}
# Spill biometric adapters to the roomiest DEX when classes.dex nears the 65,536 method-ID limit.
rm -rf "$WORK/sdx" && mkdir -p "$WORK/sdx" && unzip -q -o "$SRC/services_patched.jar" 'classes*.dex' -d "$WORK/sdx"
smids() { "$BT/dexdump" -f "$WORK/sdx/$1" 2>/dev/null | sed -n 's/^method_ids_size *: *//p'; }
SVC_MOVE=""
if [ "$(smids classes.dex)" -gt 65450 ]; then
    SVC_ROOMY=$(for d in "$WORK"/sdx/classes*.dex; do echo "$(smids "$(basename "$d")") $(basename "$d" .dex)"; done | sort -n | head -1 | cut -d' ' -f2)
    SVC_ROOMY_DIR=$(echo "$SVC_ROOMY" | sed 's/^classes$/smali/; s/^classes/smali_classes/')
    if [ "$SVC_ROOMY_DIR" != smali ]; then
        SVC_MOVE="com/android/server/biometrics/sensors/fingerprint/hidl/HidlToAidlSessionAdapter.smali:$SVC_ROOMY_DIR com/android/server/biometrics/sensors/fingerprint/aidl/FingerprintStartUserClient.smali:$SVC_ROOMY_DIR"
        SERVICES_CHAIN="$SERVICES_CHAIN $ROOT/scripts/a16-dex-move.py"
        echo "services: classes.dex has $(smids classes.dex) method ids; spilling HIDL/AIDL fingerprint clients to $SVC_ROOMY.dex ($(smids "$SVC_ROOMY.dex"))"
    fi
fi
# shellcheck disable=SC2086
A16_MOVE="$SVC_MOVE" patch_jar services_patched.jar $SERVICES_CHAIN
# shellcheck disable=SC2086
patch_jar telephony-common_patched.jar $TELEPHONY_CHAIN
# shellcheck disable=SC2086
patch_jar framework_patched.jar $FRAMEWORK_CHAIN

# The image's framework.jar, decoded: its camera classes for a16_camera.py, its initializer calls below.
img_dump /system/framework/framework.jar "$WORK/framework.jar"
[ -s "$WORK/framework.jar" ] || { echo "the image has no /system/framework/framework.jar" >&2; exit 1; }
java -jar "$APKTOOL" d -q -f -r -o "$WORK/fw_img" "$WORK/framework.jar"
# a16_camera.py adds a method to ICameraService$Stub$Proxy (One UI 8's int rotationOverride). Where that class's dex
# is at the 65,536 method id limit (Evolution X 17: classes2.dex), it moves to the dex with the most room first
# (scripts/a16-dex-move.py; the same jar, one class path).
PROXY='android/hardware/ICameraService$Stub$Proxy.smali'
PROXY_DIR=$(cd "$WORK/fw_img" && ls -d smali*/"$PROXY" | cut -d/ -f1)
rm -rf "$WORK/dx" && mkdir -p "$WORK/dx" && unzip -q -o "$OUT/framework_patched.jar" 'classes*.dex' -d "$WORK/dx"
mids() { "$BT/dexdump" -f "$WORK/dx/$1" 2>/dev/null | sed -n 's/^method_ids_size *: *//p'; }
PROXY_DEX="$(echo "$PROXY_DIR" | sed 's/^smali_//; s/^smali$/classes/').dex"
CAMERA_CHAIN="$P/a16_camera.py"
A16_MOVE=""
if [ "$(mids "$PROXY_DEX")" -gt 65500 ]; then
    ROOMY=$(for d in "$WORK"/dx/classes*.dex; do echo "$(mids "$(basename "$d")") $(basename "$d" .dex)"; done | sort -n | head -1 | cut -d' ' -f2)
    A16_MOVE="$PROXY:$(echo "$ROOMY" | sed 's/^classes$/smali/; s/^classes/smali_classes/')"
    CAMERA_CHAIN="$CAMERA_CHAIN $ROOT/scripts/a16-dex-move.py"
    echo "framework: $PROXY_DEX has $(mids "$PROXY_DEX") method ids; the camera Proxy goes to $ROOMY.dex ($(mids "$ROOMY.dex")) after a16_camera.py"
fi
export A16_MOVE
if [ "$IMG_SDK" = 37 ]; then
    for host in oneui8 oneui85; do
        echo "== framework_patched_$host.jar: a16_camera.py ($host's camera codes) on the new framework_patched.jar"
        # shellcheck disable=SC2086
        A16_CHAIN="$CAMERA_CHAIN" ONEOS_CAMERA_ORIG_DECODED="$WORK/fw_img" ONEOS_A16_CAMERA_HOST=$host \
            sh "$ROOT/scripts/patch-built-jar.sh" "$OUT/framework_patched.jar" "$ROOT/scripts/a16-patch-chain.py" "$WORK/framework_patched_$host.jar"
        put "framework_patched_$host.jar" "$WORK/framework_patched_$host.jar"
    done
fi
if [ "${ONEOS_HOST_ONEUI7:-0}" = 1 ]; then
    ONEUI7_CHAIN="$P/a15_camera.py $P/guest_secims_members.py $P/guest_secims_a15_compat.py"
    ONEUI7_MOVE="$A16_MOVE"
    ROOMY_U7=$(for d in "$WORK"/dx/classes*.dex; do echo "$(mids "$(basename "$d")") $(basename "$d" .dex)"; done | sort -n | head -1 | cut -d' ' -f2)
    ROOMY_U7_SMALI=$(echo "$ROOMY_U7" | sed 's/^classes$/smali/; s/^classes/smali_classes/')
    for rel in android/media/ToneGenerator.smali android/telephony/ims/stub/ImsSmsImplBase.smali; do
        rdir=$(cd "$WORK/fw_img" && ls -d smali*/"$rel" 2>/dev/null | head -1 | cut -d/ -f1)
        [ -n "$rdir" ] || continue
        rdex="$(echo "$rdir" | sed 's/^smali_//; s/^smali$/classes/').dex"
        if [ "$rdir" != "$ROOMY_U7_SMALI" ] && [ "$(mids "$rdex")" -gt 65500 ]; then
            ONEUI7_MOVE="${ONEUI7_MOVE:+$ONEUI7_MOVE }$rel:$ROOMY_U7_SMALI"
            echo "framework (oneui7): $rdex has $(mids "$rdex") method ids; $rel goes to $ROOMY_U7.dex"
        fi
    done
    [ -n "$ONEUI7_MOVE" ] && ONEUI7_CHAIN="$ONEUI7_CHAIN $ROOT/scripts/a16-dex-move.py"
    echo "== framework_patched_oneui7.jar: a15_camera.py + guest_secims_a15_compat.py (One UI 7 AP3A camera & IMS bridge) on the new framework_patched.jar"
    # shellcheck disable=SC2086
    A16_CHAIN="$ONEUI7_CHAIN" A16_MOVE="$ONEUI7_MOVE" \
        sh "$ROOT/scripts/patch-built-jar.sh" "$OUT/framework_patched.jar" "$ROOT/scripts/a16-patch-chain.py" "$WORK/framework_patched_oneui7.jar"
    put "framework_patched_oneui7.jar" "$WORK/framework_patched_oneui7.jar"
fi

# <name> <out file>: the image's com.android.<name> payload (make-overlays.sh's layouts); 1 when the image has none.
apex_payload() {
    rm -f "$WORK/m.apex" "$WORK/m.capex"
    # Google's time zone module carries its format generation in the name (Pixel 18: com.google.android.tzdata6.apex,
    # module com.android.tzdata); pixel18-a16 r4 had none and the guest's Android 18 ICU read One UI 8's tzdata
    # ("Can't find resource ... TZVersion", "The provider doesn't support UTC": Google apps crashed, S22s 12-07).
    for f in com.android.$1.apex com.android.$1.capex com.google.android.$1.apex com.google.android.$1.capex \
             com.google.android.${1}_compressed.apex com.google.android.${1}_tplus_compressed.apex \
             com.google.android.${1}6.apex com.google.android.${1}7.apex; do
        img_dump "/system/apex/$f" "$WORK/m.capex"
        [ -s "$WORK/m.capex" ] || continue
        if unzip -l "$WORK/m.capex" original_apex >/dev/null 2>&1; then
            unzip -p "$WORK/m.capex" original_apex > "$WORK/m.apex"
        else
            mv "$WORK/m.capex" "$WORK/m.apex"
        fi
        unzip -p "$WORK/m.apex" apex_payload.img > "$2"
        rm -f "$WORK/m.apex" "$WORK/m.capex"
        [ -s "$2" ] && { echo "/system/apex/$f"; return 0; }
    done
    return 1
}
REGS=$(ls "$WORK"/fw_img/smali*/android/app/SystemServiceRegistry.smali "$WORK"/fw_img/smali*/android/telephony/TelephonyFrameworkInitializer.smali 2>/dev/null || true)
PAYLOADS="$EXTRA_PAYLOADS"
for pair in nfcservices:Landroid/nfc/NfcFrameworkInitializer\; npumanager:Landroid/npumanager/NpuManagerFrameworkInitializer\; \
            telephonycore:Landroid/telephony/TelephonyServicesInitializer\; webapp:Landroid/content/pm/webapp/WebAppFrameworkInitializer\;; do
    m=${pair%%:*}; cls=${pair#*:}
    # shellcheck disable=SC2086
    if [ -n "$REGS" ] && grep -qF "$cls->" $REGS; then
        PAYLOADS="$PAYLOADS $m"; echo "the image's framework calls $cls: $m too"
    fi
done
for m in $PAYLOADS; do
    if [ -f "$OUT/${m}_payload.img" ]; then
        echo "payload $m: kept (the set already has the image's)"
    elif from=$(apex_payload "$m" "$WORK/p.img"); then
        put "${m}_payload.img" "$WORK/p.img"
        echo "payload $m: from $from ($(stat -c %s "$OUT/${m}_payload.img") bytes)"
    else
        rm -f "$WORK/p.img"
        echo "payload $m: not in the image (One UI 8's module stays)"
    fi
done

# The image's connectivity_native, from its tethering module (the module itself stays One UI's: its BPF maps).
# Android 17 (SDK 37) only; Android 16 (SDK 36) guests do not call AConnectivityNative_getNetworkBlockedReason.
if [ "$IMG_SDK" = 37 ]; then
    LIB=lib64/libcom.android.tethering.connectivity_native.so
    apex_payload tethering "$WORK/t.img" >/dev/null || { echo "the image has no tethering module" >&2; exit 1; }
    if [ "$(od -An -tx4 -j1024 -N4 "$WORK/t.img" | tr -d ' ')" = e0f5e1e2 ]; then
        "$EXTRACT_EROFS" -i "$WORK/t.img" -X "/$LIB" -o "$WORK/t" -s >/dev/null 2>&1 || true
        CN=$(find "$WORK/t" -name "$(basename "$LIB")" -type f 2>/dev/null | head -1)
    else
        "$DEBUGFS" -R "dump /$LIB $WORK/cn.so" "$WORK/t.img" 2>/dev/null
        CN="$WORK/cn.so"
    fi
    [ -n "$CN" ] && [ -s "$CN" ] && grep -q AConnectivityNative_getNetworkBlockedReason "$CN" ||
        { echo "no $LIB with AConnectivityNative_getNetworkBlockedReason in the image's tethering module" >&2; exit 1; }
    put tethering_connectivity_native_a17.so "$CN"
    echo "tethering_connectivity_native_a17.so: $(file -b "$OUT/tethering_connectivity_native_a17.so" | cut -d, -f1-2)"
fi

# oneos-apex-requires.txt over every payload now in the set (make-overlays.sh's table).
if [ -f "$SRC/oneos-apex-requires.txt" ]; then
    : > "$WORK/req.txt"
    for p in "$OUT"/*_payload.img; do
        rm -f "$WORK/m.pb"
        "$DEBUGFS" -R "dump /apex_manifest.pb $WORK/m.pb" "$p" 2>/dev/null || true
        if [ ! -s "$WORK/m.pb" ] && [ "$(od -An -tx4 -j1024 -N4 "$p" | tr -d ' ')" = e0f5e1e2 ]; then
            rm -rf "$WORK/pb" && "$EXTRACT_EROFS" -i "$p" -X /apex_manifest.pb -o "$WORK/pb" -s >/dev/null 2>&1 || true
            f=$(find "$WORK/pb" -name apex_manifest.pb -type f 2>/dev/null | head -1)
            [ -n "$f" ] && cp "$f" "$WORK/m.pb"
        fi
        [ -s "$WORK/m.pb" ] || continue
        python3 -I - "$WORK/m.pb" >> "$WORK/req.txt" <<'PYEOF'
import sys
b = open(sys.argv[1], "rb").read()
def varint(i):
    r = s = 0
    while True:
        x = b[i]; i += 1; r |= (x & 0x7f) << s; s += 7
        if x < 0x80:
            return r, i
i, f = 0, {}
while i < len(b):
    k, i = varint(i)
    n, w = k >> 3, k & 7
    if w == 0:
        v, i = varint(i)
    elif w == 2:
        l, i = varint(i); v = b[i:i + l]; i += l
    elif w == 1:
        v = b[i:i + 8]; i += 8
    elif w == 5:
        v = b[i:i + 4]; i += 4
    else:
        sys.exit("apex_manifest.pb: wire type %d" % w)
    f.setdefault(n, []).append(v)
# ApexManifest: 1 name, 8 requireNativeLibs
name = f[1][0].decode()
req = [x.decode() for x in f.get(8, [])]
if req:
    print(name, name.replace(".", "_"), " ".join(req))
PYEOF
    done
    LC_ALL=C sort "$WORK/req.txt" > "$WORK/req.sorted"
    put oneos-apex-requires.txt "$WORK/req.sorted"
    echo "oneos-apex-requires.txt: $(wc -l < "$OUT/oneos-apex-requires.txt") payloads with native requirements"
fi

# guards.txt.
NEW_GUARDS="services_patched.jar framework_patched.jar telephony-common_patched.jar"
[ "$IMG_SDK" = 37 ] && NEW_GUARDS="$NEW_GUARDS framework_patched_oneui8.jar framework_patched_oneui85.jar"
if [ "${ONEOS_HOST_ONEUI7:-0}" = 1 ]; then
    NEW_GUARDS="$NEW_GUARDS framework_patched_oneui7.jar"
    [ "$A15_LIBBINDER_PATCHED" = 1 ] && NEW_GUARDS="$NEW_GUARDS libbinder64_ap3a.so libo_arm64.so"
    [ "$A15_LIBBINDER_PATCHED" = 1 ] && [ -f "$OUT/libbinder32_ap3a.so" ] && NEW_GUARDS="$NEW_GUARDS libbinder32_ap3a.so libo_arm32.so"
fi
{
    awk -v drop=" $NEW_GUARDS framework_patched_oneui95.jar libcamera_client_patched_oneui95.so " \
        '/^#/ || NF < 2 || index(drop, " " $2 " ") == 0' "$SRC/guards.txt"
    case " $SERVICES_CHAIN " in
        *" $P/guest_fp_own_hidl.py "*)
            if ! grep -q 'patches/guest_fp_own.py' "$SRC/guards.txt" || ! grep -q 'patches/guest_fp_own_hidl.py' "$SRC/guards.txt"; then
                echo "# ONEOS_GUEST_FP_CHAIN: patches/guest_fp_own.py patches/guest_fp_own_hidl.py patches/guest_udfps_hidl_location.py"
            fi ;;
    esac
    echo "# $A16_NOTE"
    for f in $NEW_GUARDS; do (cd "$OUT" && sha256sum "$f"); done
} > "$WORK/guards.txt"
put guards.txt "$WORK/guards.txt"

# Every OneOS helper call reaches a method its jar defines.
python3 -I "$ROOT/scripts/check-oneos-refs.py" "$BT/dexdump" "$OUT"/*_patched*.jar
echo "== $OUT"
(cd "$OUT" && for f in *; do printf '%s  %s  %s\n' "$(sha256sum "$f" | cut -c1-64)" "$(stat -c %s "$f")" "$f"; done)
echo "total bytes: $(stat -c %s "$OUT"/* | awk '{ t += $1 } END { print t }')"
