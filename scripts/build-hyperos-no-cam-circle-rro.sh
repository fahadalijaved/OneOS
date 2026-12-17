#!/bin/sh
# OneOSHyperNoCamCircle.apk (switcher/overlays/hyperos_no_cam_circle): disables
# Xiaomi's CameraBlackCoveredManager (config_frontcamera_circle_black=false on
# com.miui.rom), mounted into a free post-MiuiFrameworkResOverlay slot of
# /product/overlay by guest_prepare.sh so Zygote's libmiui_runtime.so loads it.
# Usage: scripts/build-hyperos-no-cam-circle-rro.sh <out.apk>
set -e
R=$(cd "$(dirname "$0")/.." && pwd)
OUT_DIR=$(mkdir -p "$(dirname "$1")" && cd "$(dirname "$1")" && pwd)
OUT="$OUT_DIR/$(basename "$1")"
SDK=${ANDROID_HOME:-/opt/android-sdk}; BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
AJ=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
RRO=$R/switcher/overlays/hyperos_no_cam_circle; W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
"$BT/aapt2" compile --dir "$RRO/res" -o "$W/res.zip"
"$BT/aapt2" link -o "$W/u.apk" -I "$AJ" --manifest "$RRO/AndroidManifest.xml" --min-sdk-version 35 --target-sdk-version 37 --no-resource-deduping "$W/res.zip"
"$BT/zipalign" -p -f 4 "$W/u.apk" "$W/a.apk"
"$BT/apksigner" sign --ks "${KEYSTORE:-$HOME/.android/debug.keystore}" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android --out "$OUT" "$W/a.apk"
rm -f "$OUT.idsig"
echo "built $OUT"
