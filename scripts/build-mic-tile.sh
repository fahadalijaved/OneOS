#!/bin/sh
# OneOSMicTile.apk (switcher/apps/mic_tile): the control centre tile and panel for Samsung's call mic modes in a
# guest. It only writes the guest's settings; patches/OneOSMicMode.java (in OneOSEdmStub.dex) does the work.
# The UI activator installs it in the guest and grants it WRITE_SECURE_SETTINGS (oneos_switch.sh).
# Usage: scripts/build-mic-tile.sh <out.apk>
# Needs ANDROID_HOME (aapt2, d8, zipalign, apksigner, a platform's android.jar) and a JDK; signed with the debug
# key like the overlays (KEYSTORE to override).
set -e
R=$(cd "$(dirname "$0")/.." && pwd); OUT=$(realpath -m "$1")
SDK=${ANDROID_HOME:-/opt/android-sdk}; BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
AJ=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
APP=$R/switcher/apps/mic_tile; W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
"$BT/aapt2" compile --dir "$APP/res" -o "$W/res.zip"
"$BT/aapt2" link -o "$W/u.apk" -I "$AJ" --manifest "$APP/AndroidManifest.xml" "$W/res.zip"
mkdir "$W/cls" "$W/dex"
javac -nowarn --release 17 -classpath "$AJ" -d "$W/cls" "$APP"/src/oneos/mictile/*.java
"$BT/d8" --release --min-api 31 --lib "$AJ" --output "$W/dex" $(find "$W/cls" -name '*.class')
(cd "$W/dex" && zip -q -0 "$W/u.apk" classes.dex)
"$BT/zipalign" -p -f 4 "$W/u.apk" "$W/a.apk"
"$BT/apksigner" sign --ks "${KEYSTORE:-$HOME/.android/debug.keystore}" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android --out "$OUT" "$W/a.apk"
rm -f "$OUT.idsig"
echo "built $OUT"
