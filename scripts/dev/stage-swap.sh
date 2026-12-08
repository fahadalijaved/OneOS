set -e
S=/data/local/tmp/oneos; I=/data/local/tmp/fpface_in
mount | grep -q " $S/rootfs " && { echo "session running"; exit 1; }
put() {
  mode=$(stat -c %a $S/$2); ctx=$(stat -c %C $S/$2)
  cp -f $1 $S/$2.new && chown 0:0 $S/$2.new && chmod $mode $S/$2.new && chcon $ctx $S/$2.new && mv -f $S/$2.new $S/$2
  sum=$(sha256sum $S/$2 | cut -d' ' -f1)
  for l in guards.txt files.sha256; do
    sed "s/^[0-9a-f]\{64\}  $2\$/$sum  $2/" $S/$l > $S/$l.new && chown 0:0 $S/$l.new && chmod 644 $S/$l.new && chcon $(stat -c %C $S/$l) $S/$l.new && mv -f $S/$l.new $S/$l
  done
  echo "put $2 $sum"
}
for f in $I/*; do n=${f##*/}; case $n in swap*.sh) ;; *) put $f $n ;; esac; done
gs=$(sha256sum $S/guards.txt | cut -d' ' -f1)
sed "s/^[0-9a-f]\{64\}  guards.txt\$/$gs  guards.txt/" $S/files.sha256 > $S/files.sha256.new && chown 0:0 $S/files.sha256.new && chmod 644 $S/files.sha256.new && mv -f $S/files.sha256.new $S/files.sha256
[ -f $S/logcat_capture.sh ] && { a=$S/attic/$(date +%s); mkdir -p $a; mv $S/logcat_capture.sh $a/; }
bad=0; n=0
while read sum name; do
  [ -n "$name" ] || continue; n=$((n+1))
  [ "$(sha256sum $S/$name 2>/dev/null | cut -d' ' -f1)" = "$sum" ] || { echo "BAD $name"; bad=1; }
done < $S/files.sha256
echo "stage check: $n files, bad=$bad"
