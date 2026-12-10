#!/bin/sh
# A stand-in for the staged runtime's bin/oneios-tool, as `image corefp-place --stage STAGE --out DIR --apk APK`
# answers (OneiOS tools/oneios-tool README "image corefp-place"), for OneiosScriptTest. What it does is the file
# $ONEIOS_TEST_ROOT/corefp/mode: placed (default), stray (placed, and a file the line does not name), none (an APK
# with no libCoreFP.so), old (a runtime's tool from before the command: image's usage on stderr, exit 1), error,
# or wrongsum (a file line whose SHA-256 is not the file's). Every call is appended to $ONEIOS_TEST_ROOT/corefp/calls.
R="$ONEIOS_TEST_ROOT/corefp"
echo "$*" >> "$R/calls"
mode=$(cat "$R/mode" 2>/dev/null)
case "$*" in
    "image corefp-place --stage "*" --out "*" --apk "*) ;;
    *) echo "corefp-tool.sh: not a stand-in for: $*" >&2; exit 9 ;;
esac
out=$(printf '%s\n' "$*" | sed -n 's/.*--out \([^ ]*\) .*/\1/p')
stage=$(printf '%s\n' "$*" | sed -n 's/.*--stage \([^ ]*\) .*/\1/p')
case "$mode" in
    old)
        echo "The OneiOS image set: profile, inputs, hash lists, Data seed, manifest, archive." >&2
        echo "    oneios-tool image profile PROFILE [--shell | --members]      check a profile" >&2
        exit 1 ;;
    none)
        echo "corefp: unpacked the package"
        echo "@@COREFP none: none of the 1 APKs holds lib/arm64-v8a/libCoreFP.so"
        exit 0 ;;
    error)
        echo "@@COREFP error: --libs DIR is not an extracted set"
        exit 1 ;;
esac
[ -z "$(ls -A "$out")" ] || { echo "@@COREFP error: $out is not empty"; exit 1; }
    zero=$(printf '%064d' 0)
    lib="$out/overlay/userland/corefp/lib/arm64-v8a"
    mkdir -p "$lib" || exit 1
    n=0
    for name in libCore-first.so libCore-second.so; do
        cp "$R/$name" "$lib/$name" || exit 1
        s=$(sha256sum "$lib/$name" | cut -d' ' -f1)
        [ "$mode" = wrongsum ] && [ "$name" = libCore-second.so ] && s=$zero
        b=$(wc -c < "$lib/$name" | tr -d ' ')
        printf '@@COREFP file: overlay/userland/corefp/lib/arm64-v8a/%s %s %s\n' "$name" "$s" "$b"
        n=$((n + 1))
    done
    # The tool's manifest: the set's own, the new files' entries before the list's closing bracket (path
    # order), and a corefp.json entry (the record the real tool writes beside them).
    {
        echo "{"
        echo '  "build": "24A446",'
        echo '  "files": ['
        for name in libCore-first.so libCore-second.so; do
            s=$(sha256sum "$lib/$name" | cut -d' ' -f1)
            b=$(wc -c < "$lib/$name" | tr -d ' ')
            printf '    { "path": "overlay/userland/corefp/lib/arm64-v8a/%s", "size": %s, "sha256": "%s", "role": "overlay" },\n' "$name" "$b" "$s"
        done
        printf '    { "path": "overlay/userland/owner-trust.json", "size": 1, "sha256": "%s", "role": "overlay" },\n' "$zero"
        printf '    { "path": "kernel.kc", "size": 1, "sha256": "%s" }\n' "$(sha256sum "$stage/image/kernel.kc" | cut -d' ' -f1)"
        echo '  ]'
        echo '}'
    } > "$out/manifest.json" || exit 1
[ "$mode" != stray ] || echo leftover > "$out/overlay/userland/corefp/extra.txt"
m=$(sha256sum "$out/manifest.json" | cut -d' ' -f1)
mb=$(wc -c < "$out/manifest.json" | tr -d ' ')
c=$(sha256sum "$lib/libCore-first.so" | cut -d' ' -f1)
echo "corefp-place: $stage (from the installed package)"
echo "@@COREFP placed: $n files; manifest.json $m $mb; CoreFP $c"
