#!/bin/sh
# Builds liboneos_sbaidl.so (OneOSSoundBoosterAidl.cpp) into ../../assets/. Source paths are mapped to aosp/ and
# sbaidl/ (-ffile-prefix-map): the file names the AOSP log and assert macros keep carry no build machine path.
#
# An AIDL effect library is loaded by the vendor effect HAL, so it is built like one: AOSP android15's
# EffectImpl/EffectContext/EffectThread (effect HAL V2, what the A36's vendor HAL runs) and NDK headers for
# the frozen AIDL interfaces, against the platform's libc++ ABI (std::__1, not the NDK's __ndk1) and linked
# to the phone's own vendor libraries (pulled once into $LIBS, see below), so nothing of the NDK's C++
# runtime is inside and every symbol resolves in the HAL process.
#
# AOSP sources go to $AOSP (default ~/.cache/oneos-aosp15, sparse, ~25 MB). The link libraries come from a
# Qualcomm Galaxy with effect HAL V2 (A36):
#   for f in libc++ libbase libcutils libutils libfmq libaudioaidlcommon libaudioutils \
#            android.hardware.audio.effect-V2-ndk android.hardware.common-V2-ndk \
#            android.hardware.common.fmq-V1-ndk android.media.audio.common.types-V3-ndk; do
#       adb pull /vendor/lib64/$f.so $LIBS/; done
#   adb pull /system/lib64/libbinder_ndk.so $LIBS/; adb pull /system/lib64/liblog.so $LIBS/
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
AIDL="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/aidl"
AOSP="${AOSP:-$HOME/.cache/oneos-aosp15}"
LIBS="${LIBS:-$AOSP/phonelibs}"
BR=android15-release

fetch() {  # repo dir patterns...
    repo=$1; dir=$2; shift 2
    if [ ! -d "$AOSP/$dir/.git" ]; then
        git clone -q --depth 1 --filter=blob:none --no-checkout -b $BR "https://android.googlesource.com/platform/$repo" "$AOSP/$dir"
    fi
    git -C "$AOSP/$dir" sparse-checkout set --no-cone "$@"
    git -C "$AOSP/$dir" checkout -q $BR
}
mkdir -p "$AOSP"
fetch hardware/interfaces hardware_interfaces \
    '/audio/aidl/default/include/effect-impl/*' '/audio/aidl/default/EffectImpl.cpp' \
    '/audio/aidl/default/EffectContext.cpp' '/audio/aidl/default/EffectThread.cpp' '/audio/aidl/common/include/*' \
    '/audio/aidl/aidl_api/android.hardware.audio.effect/2/*' '/audio/aidl/aidl_api/android.hardware.audio.common/3/*' \
    '/common/aidl/aidl_api/android.hardware.common/2/*' '/common/fmq/aidl/aidl_api/android.hardware.common.fmq/1/*'
fetch system/hardware/interfaces system_hw_if '/media/aidl_api/android.media.audio.common.types/3/*'
fetch system/libfmq system_libfmq '/include/*' '/base/*'
fetch system/media system_media '/audio/include/*' '/audio_utils/include/*' '/audio_aidl_conversion/include/*'
fetch system/libbase system_libbase '/include/*'
fetch system/core system_core '/libcutils/include/*' '/libutils/include/*' '/libutils/binder/include/*' '/libsystem/include/*'
fetch system/logging system_logging '/liblog/include/*'
fetch frameworks/native frameworks_native '/libs/binder/ndk/include_cpp/*' '/libs/binder/ndk/include_ndk/*' \
    '/libs/binder/ndk/include_platform/*'

HI="$AOSP/hardware_interfaces"
GEN="$AOSP/gen"
if [ ! -f "$GEN/.done" ]; then
    rm -rf "$GEN"; mkdir -p "$GEN/h" "$GEN/src"
    INC="-I $HI/audio/aidl/aidl_api/android.hardware.audio.effect/2 -I $AOSP/system_hw_if/media/aidl_api/android.media.audio.common.types/3
         -I $HI/audio/aidl/aidl_api/android.hardware.audio.common/3 -I $HI/common/aidl/aidl_api/android.hardware.common/2
         -I $HI/common/fmq/aidl/aidl_api/android.hardware.common.fmq/1"
    for d in $HI/audio/aidl/aidl_api/android.hardware.audio.effect/2 $AOSP/system_hw_if/media/aidl_api/android.media.audio.common.types/3 \
             $HI/audio/aidl/aidl_api/android.hardware.audio.common/3 $HI/common/aidl/aidl_api/android.hardware.common/2 \
             $HI/common/fmq/aidl/aidl_api/android.hardware.common.fmq/1; do
        "$AIDL" --lang=ndk --structured --stability=vintf --min_sdk_version=current --version "${d##*/}" \
            --hash "$(tail -n 1 "$d/.hash")" $INC -h "$GEN/h" -o "$GEN/src" $(find "$d" -name '*.aidl')
    done
    touch "$GEN/.done"
fi
# The platform's libc++ ABI namespace (std::__1) with the NDK's libc++ headers.
CXX_INC="$AOSP/cxx"
if [ ! -f "$CXX_INC/__config_site" ]; then
    rm -rf "$CXX_INC"; cp -r "$TC/sysroot/usr/include/c++/v1" "$CXX_INC"
    sed -i 's/#define _LIBCPP_ABI_NAMESPACE __ndk1/#define _LIBCPP_ABI_NAMESPACE __1/' "$CXX_INC/__config_site"
fi
for f in libc++ libbase libcutils libutils libfmq libaudioaidlcommon libaudioutils liblog libbinder_ndk \
         android.hardware.audio.effect-V2-ndk android.hardware.common-V2-ndk android.hardware.common.fmq-V1-ndk \
         android.media.audio.common.types-V3-ndk; do
    [ -f "$LIBS/$f.so" ] || { echo "missing $LIBS/$f.so (pull it from a Qualcomm Galaxy, see the top of this file)"; exit 1; }
done

OUT="$DIR/../../assets/liboneos_sbaidl.so"
"$TC/bin/clang++" --target=aarch64-linux-android34 -std=c++20 -O2 -fPIC -shared -fno-rtti -fno-exceptions \
    -nostdinc++ -nostdlib++ -isystem "$CXX_INC" \
    -Wall -Wno-unused-parameter -Wno-deprecated-declarations -Wno-unknown-attributes \
    -D__ANDROID_VENDOR__ -D__ANDROID_VNDK__ -DLOG_TAG='"OneOSSoundBooster"' \
    -ffile-prefix-map="$AOSP"=aosp -ffile-prefix-map="$DIR"=sbaidl \
    -I "$HI/audio/aidl/default/include" -I "$HI/audio/aidl/default" -I "$HI/audio/aidl/common/include" \
    -I "$GEN/h" \
    -I "$AOSP/system_libfmq/include" -I "$AOSP/system_libfmq/base" \
    -I "$AOSP/system_media/audio/include" -I "$AOSP/system_media/audio_utils/include" \
    -I "$AOSP/system_media/audio_aidl_conversion/include" \
    -I "$AOSP/system_libbase/include" -I "$AOSP/system_core/libcutils/include" -I "$AOSP/system_core/libutils/include" \
    -I "$AOSP/system_core/libsystem/include" -I "$AOSP/system_logging/liblog/include" \
    -I "$AOSP/frameworks_native/libs/binder/ndk/include_cpp" -I "$AOSP/frameworks_native/libs/binder/ndk/include_ndk" \
    -I "$AOSP/frameworks_native/libs/binder/ndk/include_platform" \
    -o "$OUT" \
    "$DIR/OneOSSoundBoosterAidl.cpp" "$HI/audio/aidl/default/EffectImpl.cpp" \
    "$HI/audio/aidl/default/EffectContext.cpp" "$HI/audio/aidl/default/EffectThread.cpp" \
    -Wl,--no-undefined -Wl,-z,defs -Wl,--exclude-libs,ALL -Wl,-soname,liboneos_sbaidl.so \
    -Wl,--version-script,"$DIR/exports.map" \
    -L "$LIBS" -l:libc++.so -l:libbase.so -l:libcutils.so -l:libutils.so -l:libfmq.so -l:liblog.so -l:libbinder_ndk.so \
    -l:android.hardware.audio.effect-V2-ndk.so -l:android.hardware.common-V2-ndk.so \
    -l:android.hardware.common.fmq-V1-ndk.so -l:android.media.audio.common.types-V3-ndk.so -ldl -lm
"$TC/bin/llvm-strip" --strip-unneeded "$OUT"
ls -la "$OUT"
