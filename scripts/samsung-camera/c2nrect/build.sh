#!/bin/bash
# Build switcher/assets/oneos_c2nrect.so (SONAME libc2nrect.so): android::Rect::EMPTY_RECT for
# One UI's libcore2nativeutil on guests whose libui lacks it (Android 18; guest_prepare.sh samcam_c2n).
# Needs libcamera_metadata.so from any Android arm64 system as the link stub: $1.
set -e
D=$(cd "$(dirname "$0")" && pwd); R=$(cd "$D/../../.." && pwd)
NDK=${NDK:-/opt/android-sdk/ndk/28.2.13676358}
STUB=${1:?usage: build.sh <dir with libcamera_metadata.so>}
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" --target=aarch64-linux-android29 -shared -fPIC -O2 \
    -Wl,-soname,libc2nrect.so -Wl,--no-as-needed -L"$STUB" -lcamera_metadata -Wl,--build-id=none -s \
    -o "$R/switcher/assets/oneos_c2nrect.so" "$D/c2nrect.c"
echo "built $R/switcher/assets/oneos_c2nrect.so"
