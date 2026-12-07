#!/bin/sh
# OneOSCamOneUiCompat-<pkg>.<cls>.jar: Samsung Camera's OneUiVersion enum with One UI 9.5 and later answered as
# 9.0 (switcher/overlays/samcam_oneui_compat/OneUiVersion.java.in), for every obfuscated class name in
# switcher/assets/samcam_oneui_compat.txt; and, with --scan, that list itself: "<sha256 of SamsungCamera.apk>
# <pkg>.<cls>" for every samcam*.tar camera under out/overlays_* whose enum has no V9_5 (those crash on One UI 9.5
# phones). guest_prepare.sh (samcam_prepare) uses the jar only for a camera whose sha256 is listed.
# Usage: scripts/build-samcam-oneui-compat.sh [--scan]
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_HOME:-/opt/android-sdk}
AJ=$(ls "$SDK"/platforms/*/android.jar | sort -V | tail -1)
D8=$(ls "$SDK"/build-tools/*/d8 | sort -V | tail -1)
DD=$(ls "$SDK"/build-tools/*/dexdump | sort -V | tail -1)
LIST="$R/switcher/assets/samcam_oneui_compat.txt"
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
if [ "${1:-}" = --scan ]; then
    OUT=${OUT:-$R/out}
    : > "$W/list"
    for t in "$OUT"/overlays_*/samcam*.tar; do
        rm -rf "$W/a"; mkdir "$W/a"
        tar xOf "$t" SamsungCamera.apk > "$W/a/a.apk" 2>/dev/null || continue
        sum=$(sha256sum "$W/a/a.apk" | cut -d' ' -f1)
        grep -q "^$sum " "$W/list" && continue
        (cd "$W/a" && unzip -q a.apk 'classes*.dex')
        for d in "$W"/a/classes*.dex; do "$DD" "$d" 2>/dev/null; done |
            awk -v s="$sum" '
                /Class descriptor/ { c = $4; gsub(/^.L|;.$/, "", c) }
                /name *: .mOneUiVersionCode./ { cls = c }
                /name *: .V9_5./ { v95[c] = 1 }
                END { if (cls != "" && !(cls in v95)) { gsub("/", ".", cls); print s, cls } }' >> "$W/list"
    done
    { echo "# <sha256 of SamsungCamera.apk> <OneUiVersion class>: cameras without One UI 9.5 (scripts/build-samcam-oneui-compat.sh --scan)"
      sort -k2,2 -k1,1 "$W/list"; } > "$LIST"
    echo "wrote $LIST: $(grep -vc '^#' "$LIST") cameras"
fi
for cls in $(grep -v '^#' "$LIST" | awk '{print $2}' | sort -u); do
    pkg=${cls%.*}; name=${cls##*.}
    rm -rf "$W/src" "$W/cls" "$W/out.jar"; mkdir -p "$W/src/$pkg" "$W/cls"
    sed -e "s/@PKG@/$pkg/g" -e "s/@CLS@/$name/g" "$R/switcher/overlays/samcam_oneui_compat/OneUiVersion.java.in" > "$W/src/$pkg/$name.java"
    javac -nowarn --release 17 -classpath "$AJ" -d "$W/cls" "$W/src/$pkg/$name.java"
    "$D8" --release --min-api 31 --lib "$AJ" --output "$W/out.jar" "$W"/cls/"$pkg"/*.class
    cp "$W/out.jar" "$R/switcher/assets/OneOSCamOneUiCompat-$cls.jar"
    echo "built switcher/assets/OneOSCamOneUiCompat-$cls.jar"
done
