#!/bin/sh
# Now Playing helpers (guest_soundtrigger_ambient.py): OneOSSoundTriggerOrder (src/com/...), the
# smali the services.jar patch adds (OneOSSoundTriggerOrder.smali here), and OneOSAmbientTrigger
# (src/oneos), the guest's injection client, as oneos_ambient_trigger.dex here. stubs/ holds
# compile-only copies of the hidden framework classes they use; neither output contains them.
# Usage: build.sh
set -e
HERE=$(cd "$(dirname "$0")" && pwd); R=$(cd "$HERE/../../.." && pwd)
SDK=${ANDROID_HOME:-/opt/android-sdk}; JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1); APKTOOL=${APKTOOL:-$(ls "$R"/mysticgsi/tools/apktool/*.jar | head -1)}
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
javac --release 17 -cp "$JAR" -d "$W/c" $(find "$HERE/src" "$HERE/stubs" -name '*.java')
mkdir -p "$W/t" "$W/o"
"$BT/d8" --min-api 34 --output "$W/t" $(find "$W/c/oneos" -name '*.class')
cp "$W/t/classes.dex" "$HERE/oneos_ambient_trigger.dex"
"$BT/d8" --min-api 34 --output "$W/o" "$W/c/com/android/server/soundtrigger/OneOSSoundTriggerOrder.class"
(cd "$W/o" && zip -q h.apk classes.dex) && java -jar "$APKTOOL" d -q -r -f -o "$W/dec" "$W/o/h.apk"
cp "$W/dec/smali/com/android/server/soundtrigger/OneOSSoundTriggerOrder.smali" "$HERE/"
ls -la "$HERE/oneos_ambient_trigger.dex" "$HERE/OneOSSoundTriggerOrder.smali"
