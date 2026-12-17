#!/bin/sh
# Rebuilds switcher/patches/vivohaptics/OneOSVivoLinearHaptics*.smali from switcher/patches/OneOSVivoLinearHaptics.java
# (vivo OriginOS haptics on a Galaxy's vibrator; patches/vivo_ohaptics_wire.py adds the smali to services.jar).
# The class uses public SDK API and reflection only, so it compiles against android.jar alone.
# Run after changing the .java, and commit the smali with it.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_HOME:-/opt/android-sdk}
JAR=$(ls -d "$SDK"/platforms/android-*/android.jar | sort -V | tail -n 1)
D8=$(ls -d "$SDK"/build-tools/*/d8 | sort -V | tail -n 1)
APKTOOL=${APKTOOL:-$ROOT/mysticgsi/tools/apktool/apktool.jar}
[ -f "$APKTOOL" ] || APKTOOL=/srv/projects/OneOS/mysticgsi/tools/apktool/apktool.jar
JAVAC=javac
for j in /usr/lib/jvm/java-21-openjdk-amd64/bin/javac /usr/lib/jvm/java-1.21.0-openjdk-amd64/bin/javac; do
    [ -x "$j" ] && JAVAC=$j && break
done
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT
mkdir "$W/cls" "$W/dex"
"$JAVAC" --release 17 -nowarn -cp "$JAR" -d "$W/cls" "$ROOT/switcher/patches/OneOSVivoLinearHaptics.java"
"$D8" --release --min-api 31 --lib "$JAR" --output "$W/dex" $(find "$W/cls" -name 'OneOSVivoLinearHaptics*.class')
(cd "$W/dex" && zip -q -0 ../h.jar classes.dex)
java -jar "$APKTOOL" d -q -f -r -o "$W/sm" "$W/h.jar"
if grep -rqE 'invoke-custom|invoke-polymorphic|const-method-handle' "$W/sm"; then
    echo "build-vivo-ohaptics-smali: method handles / lambdas in the output (min-api 31 must desugar them)" >&2
    exit 1
fi
mkdir -p "$ROOT/switcher/patches/vivohaptics"
rm -f "$ROOT"/switcher/patches/vivohaptics/OneOSVivoLinearHaptics*.smali
cp "$W"/sm/smali/com/android/server/vibrator/OneOSVivoLinearHaptics*.smali "$ROOT/switcher/patches/vivohaptics/"
ls "$ROOT"/switcher/patches/vivohaptics/OneOSVivoLinearHaptics*.smali
