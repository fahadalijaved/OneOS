#!/bin/sh
# Apply a smali patcher to a jar inside a set's module payload image (an ext4
# <module>_payload.img, e.g. telephonycore_payload.img's javalib/service-telecom.jar),
# without the guest image: dump the jar with debugfs, patch it with
# scripts/patch-built-jar.sh, and write it into a COPY of the image with the old
# file's mode, owner and SELinux label. The image grows (e2fsck + resize2fs) when
# the new jar needs the room. The input image is never written (sets share files
# through hard links).
#
# Usage: scripts/patch-payload-jar.sh <payload.img> <path in image> <patcher.py> <out.img>
#   e.g. scripts/patch-payload-jar.sh out/overlays_x_r1/telephonycore_payload.img \
#            /javalib/service-telecom.jar switcher/patches/a16_telecom_resources.py /tmp/new.img
set -eu
[ $# -eq 4 ] || { sed -n '2,11p' "$0"; exit 2; }
IMG=$1 INP=$2 PATCHER=$3 OUT=$4
HERE=$(cd "$(dirname "$0")" && pwd)
[ -f "$IMG" ] || { echo "patch-payload-jar: no $IMG" >&2; exit 1; }
[ ! -e "$OUT" ] || { echo "patch-payload-jar: $OUT exists" >&2; exit 1; }
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

debugfs -R "dump -p $INP $W/old.jar" "$IMG" >/dev/null 2>&1
[ -s "$W/old.jar" ] || { echo "patch-payload-jar: $INP not in $IMG" >&2; exit 1; }
stat=$(debugfs -R "stat $INP" "$IMG" 2>/dev/null)
mode=$(printf '%s\n' "$stat" | sed -n 's/.*Mode: *\([0-7]*\).*/\1/p' | head -1)
uid=$(printf '%s\n' "$stat" | sed -n 's/.*User: *\([0-9]*\).*/\1/p' | head -1)
gid=$(printf '%s\n' "$stat" | sed -n 's/.*Group: *\([0-9]*\).*/\1/p' | head -1)
debugfs -R "ea_get -f $W/label $INP security.selinux" "$IMG" >/dev/null 2>&1 || true
label=$(tr -d '\000' < "$W/label" 2>/dev/null)
[ -n "$mode" ] && [ -n "$uid" ] && [ -n "$gid" ] && [ -n "$label" ] ||
    { echo "patch-payload-jar: could not read mode/owner/label of $INP" >&2; exit 1; }

sh "$HERE/patch-built-jar.sh" "$W/old.jar" "$PATCHER" "$W/new.jar"
cmp -s "$W/old.jar" "$W/new.jar" && { echo "patch-payload-jar: the patcher changed nothing" >&2; exit 1; }

cp "$IMG" "$W/out.img"
e2fsck -fy "$W/out.img" >/dev/null 2>&1 || [ $? -le 1 ] || { echo "patch-payload-jar: e2fsck failed on the copy" >&2; exit 1; }
need=$(( ($(stat -c %s "$W/new.jar") - $(stat -c %s "$W/old.jar")) / 1048576 + 4 ))
size=$(( $(stat -c %s "$W/out.img") / 1048576 + need ))
resize2fs "$W/out.img" "${size}M" >/dev/null 2>&1
dir=$(dirname "$INP") name=$(basename "$INP")
debugfs -w -f - "$W/out.img" >/dev/null 2>&1 <<EOF
cd $dir
rm $name
write $W/new.jar $name
set_inode_field $name mode 0100$(printf '%s' "$mode" | tail -c 3)
set_inode_field $name uid $uid
set_inode_field $name gid $gid
ea_set -f $W/label $name security.selinux
EOF
e2fsck -fn "$W/out.img" >/dev/null 2>&1 || { echo "patch-payload-jar: the new image does not check clean" >&2; exit 1; }
debugfs -R "dump -p $INP $W/check.jar" "$W/out.img" >/dev/null 2>&1
cmp -s "$W/new.jar" "$W/check.jar" || { echo "patch-payload-jar: the jar read back differs" >&2; exit 1; }
mv "$W/out.img" "$OUT"
echo "patch-payload-jar: $INP patched ($(sha256sum "$W/new.jar" | cut -c1-12)), mode $mode $uid:$gid $label, image ${size} MiB -> $OUT"
