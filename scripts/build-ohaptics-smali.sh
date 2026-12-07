#!/bin/sh
# Rebuilds switcher/patches/ohaptics/OneOSLinearHaptics*.smali from switcher/patches/OneOSLinearHaptics.java.
# The classes compile against compile-only stubs of oplus-services.jar's and services.jar's vibrator classes
# (switcher/patches/ohaptics/stubs, never shipped); patches/coloros_ohaptics_wire.py adds the smali to
# oplus-services.jar. Run after changing the .java, and commit the smali with it.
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
"$JAVAC" --release 17 -nowarn -cp "$JAR" -d "$W/cls" \
    $(find "$ROOT/switcher/patches/ohaptics/stubs" -name '*.java') "$ROOT/switcher/patches/OneOSLinearHaptics.java"
"$D8" --release --min-api 31 --lib "$JAR" --classpath "$W/cls" --output "$W/dex" \
    $(find "$W/cls" -name 'OneOSLinearHaptics*.class')
(cd "$W/dex" && zip -q -0 ../h.jar classes.dex)
java -jar "$APKTOOL" d -q -f -r -o "$W/sm" "$W/h.jar"
if grep -rqE 'invoke-custom|invoke-polymorphic|const-method-handle' "$W/sm"; then
    echo "build-ohaptics-smali: method handles / lambdas in the output (min-api 31 must desugar them)" >&2
    exit 1
fi
rm -f "$ROOT"/switcher/patches/ohaptics/OneOSLinearHaptics*.smali
cp "$W"/sm/smali/com/android/server/vibrator/OneOSLinearHaptics*.smali "$ROOT/switcher/patches/ohaptics/"
ls "$ROOT"/switcher/patches/ohaptics/OneOSLinearHaptics*.smali
