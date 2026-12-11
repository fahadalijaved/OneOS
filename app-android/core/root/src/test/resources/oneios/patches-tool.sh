#!/bin/sh
# A stand-in for the staged runtime's bin/oneios-tool, as the commands of the FairPlay, Apple ID shim,
# SAPD and Apple Music pieces answer (OneiOS tools/oneios-tool README "image patches", "image addon-merge",
# "image sapd-place", "sapd kit-fetch", "corefp fetch"), for OneiosScriptTest. Every call is appended to
# $ONEIOS_TEST_ROOT/<name>/calls, where <name> is patches, addon, sapd, kit or corefetch; what each command
# does is the file $ONEIOS_TEST_ROOT/<name>/mode:
#   patches: placed (the default mix of states), old (a tool from before the command: image's usage on stderr,
#            exit 1), error, wrongorder (two ids swapped), badstate (a state that is not one of the three),
#            badcounts (a done line that does not count the lines)
#   addon, sapd: placed (the default), none, error, old, stray (one file more), wrongsum (a SHA-256 that is not
#            the file's)
#   kit, corefetch: placed (the default), none, error, old, stray (one file more), wrongsum
R="$ONEIOS_TEST_ROOT"
name=
case "$1 $2" in
    "image patches") name=patches ;;
    "image addon-merge") name=addon ;;
    "image sapd-place") name=sapd ;;
    "sapd kit-fetch") name=kit ;;
    "corefp fetch") name=corefetch ;;
    *) echo "patches-tool.sh: not a stand-in for: $*" >&2; exit 9 ;;
esac
D="$R/$name"
mkdir -p "$D" || exit 1
echo "$*" >> "$D/calls"
mode=$(cat "$D/mode" 2>/dev/null)
stage=$(printf '%s\n' "$*" | sed -n 's/.*--stage \([^ ]*\).*/\1/p')
out=$(printf '%s\n' "$*" | sed -n 's/.*--out \([^ ]*\).*/\1/p')
kit=$(printf '%s\n' "$*" | sed -n 's/.*--kit \([^ ]*\).*/\1/p')
zero=$(printf '%064d' 0)

usage() {
    echo "The OneiOS image set: profile, inputs, hash lists, Data seed, manifest, archive." >&2
    echo "    oneios-tool image profile PROFILE [--shell | --members]      check a profile" >&2
    exit 1
}

if [ "$name" = patches ]; then
    [ "$1 $2 $3" = "image patches --stage" ] || { echo "patches-tool.sh: not a stand-in for: $*" >&2; exit 9; }
    [ "$mode" = old ] && usage
    [ "$mode" = error ] && { echo "@@PATCHES error: $stage/image/manifest.json is not readable"; exit 1; }
    ids="kernel kernel-fairplay kernel-service-addon kernel-sapd-inject kernel-appleid-compat addon shim-appleid shim-activation shim-location shim-fairplay sapd-service sapd-mescal sapd-assets corefp-kit conf boot"
    [ "$mode" = wrongorder ] && ids="kernel kernel-fairplay kernel-service-addon kernel-sapd-inject kernel-appleid-compat addon shim-appleid shim-activation shim-location shim-fairplay sapd-service sapd-mescal sapd-assets corefp-kit boot conf"
    a=0 m=0 u=0 n=0
    for id in $ids; do
        state=missing
        detail=""
        case "$id" in
            kernel) state=applied; detail="series 0001-0118" ;;
            kernel-fairplay) state=applied; detail="series 0118" ;;
            kernel-service-addon) state=applied; detail="series 0124" ;;
            kernel-sapd-inject) state=applied; detail="series 0126" ;;
            kernel-appleid-compat) state=applied; detail="series 0127" ;;
            conf) state=applied; detail="xnuhost.conf" ;;
            boot) state=applied; detail="kernel.kc.gpuaddon" ;;
        esac
        [ "$mode" = badstate ] && [ "$id" = addon ] && state=maybe
        case "$state" in
            applied) a=$((a + 1)) ;;
            missing) m=$((m + 1)) ;;
            unknown) u=$((u + 1)) ;;
        esac
        n=$((n + 1))
        printf '@@PATCH %s %s %s\n' "$id" "$state" "$detail"
    done
    [ "$mode" = badcounts ] && a=$((a + 1))
    echo "patches: $stage"
    echo "@@PATCHES done: $n items, $a applied, $m missing, $u unknown"
    exit 0
fi

if [ "$name" = kit ]; then
    [ "$1 $2 $3" = "sapd kit-fetch --out" ] || { echo "patches-tool.sh: not a stand-in for: $*" >&2; exit 9; }
    [ "$mode" = old ] && usage
    [ "$mode" = error ] && { echo "@@KIT error: the kit's server answered 404"; exit 1; }
    if [ "$mode" = none ]; then
        echo "@@KIT none: the kit's index names no file for this set"
        exit 0
    fi
    [ -z "$(ls -A "$out")" ] || { echo "@@KIT error: $out is not empty"; exit 1; }
    mkdir -p "$out/sapd" || exit 1
    n=0
    for f in sapd/sapd-service.bin sapd/mescal.bin; do
        printf 'kit file %s\n' "$f" > "$out/$f" || exit 1
        s=$(sha256sum "$out/$f" | cut -d' ' -f1)
        [ "$mode" = wrongsum ] && [ "$f" = sapd/mescal.bin ] && s=$zero
        b=$(wc -c < "$out/$f" | tr -d ' ')
        printf '@@KIT file: %s %s %s\n' "$f" "$s" "$b"
        n=$((n + 1))
    done
    [ "$mode" != stray ] || echo leftover > "$out/sapd/extra.txt"
    echo "kit-fetch: $n files"
    echo "@@KIT placed: $n files"
    exit 0
fi

if [ "$name" = corefetch ]; then
    [ "$1 $2 $3" = "corefp fetch --out" ] || { echo "patches-tool.sh: not a stand-in for: $*" >&2; exit 9; }
    [ "$mode" = old ] && usage
    [ "$mode" = error ] && { echo "@@APKFET error: the fetch's server answered 404"; exit 1; }
    if [ "$mode" = none ]; then
        echo "@@APKFET none: no Apple Music package on this phone holds an APK to fetch"
        exit 0
    fi
    [ -z "$(ls -A "$out")" ] || { echo "@@APKFET error: $out is not empty"; exit 1; }
    mkdir -p "$out/apks" || exit 1
    n=0
    for f in apks/apple-music.apk apks/apple-music-config.apk; do
        printf 'fetch file %s\n' "$f" > "$out/$f" || exit 1
        s=$(sha256sum "$out/$f" | cut -d' ' -f1)
        [ "$mode" = wrongsum ] && [ "$f" = apks/apple-music-config.apk ] && s=$zero
        b=$(wc -c < "$out/$f" | tr -d ' ')
        printf '@@APKFET file: %s %s %s\n' "$f" "$s" "$b"
        n=$((n + 1))
    done
    [ "$mode" != stray ] || echo leftover > "$out/apks/extra.txt"
    echo "fetch: $n files"
    echo "@@APKFET fetched: $n files"
    exit 0
fi

# image addon-merge / image sapd-place: the same three files.
if [ "$name" = addon ]; then
    # `addon-merge [--replace]`: drop the flag word before matching the rest.
    if [ "$3" = --replace ]; then set -- "$1" "$2" "$4" "$5" "$6" "$7"; fi
    [ "$1 $2 $3 $5" = "image addon-merge --stage --out" ] || { echo "patches-tool.sh: not a stand-in for: $*" >&2; exit 9; }
    tag=@@ADDON
else
    [ "$1 $2 $3 $5 $7" = "image sapd-place --stage --out --kit" ] || { echo "patches-tool.sh: not a stand-in for: $*" >&2; exit 9; }
    [ -d "$kit" ] && [ -n "$(ls -A "$kit")" ] || { echo "@@SAPD error: $kit holds no kit"; exit 1; }
    tag=@@SAPD
fi
[ "$mode" = old ] && usage
[ "$mode" = error ] && { echo "$tag error: the add-on is for another build than this set"; exit 1; }
if [ "$mode" = none ]; then
    echo "$tag none: the runtime carries no add-on for this set"
    exit 0
fi
[ -z "$(ls -A "$out")" ] || { echo "$tag error: $out is not empty"; exit 1; }
printf 'NGPUADD2' > "$out/kernel.kc.gpuaddon" || exit 1
i=0
while [ $i -lt 20 ]; do printf '0123456789' >> "$out/kernel.kc.gpuaddon"; i=$((i + 1)); done
printf '{\n  "cdhashes": [\n    "0000000000000000000000000000000000000000"\n  ]\n}\n' > "$out/owner-trust.json" || exit 1
old=$(sha256sum "$stage/image/overlay/userland/owner-trust.json" | cut -d' ' -f1)
new=$(sha256sum "$out/owner-trust.json" | cut -d' ' -f1)
size=$(wc -c < "$out/owner-trust.json" | tr -d ' ')
sed "/owner-trust.json/{s/$old/$new/;s/\"size\": [0-9]*/\"size\": $size/;}" "$stage/image/manifest.json" > "$out/manifest.json" || exit 1
[ "$mode" != stray ] || echo leftover > "$out/kernel.kc.gpuaddon.part"
a=$(sha256sum "$out/kernel.kc.gpuaddon" | cut -d' ' -f1)
[ "$mode" = wrongsum ] && a=$zero
b=$(wc -c < "$out/kernel.kc.gpuaddon" | tr -d ' ')
m=$(sha256sum "$out/manifest.json" | cut -d' ' -f1)
echo "$name: $stage"
echo "$tag placed: kernel.kc.gpuaddon $a $b; owner-trust.json $new; manifest.json $m"
