# usage: vparam.sh <key> <value> : one vendor parameter straight to the audio HAL (IModule.setVendorParameters)
s16() { echo $((4 + (${#1} * 2 + 5) / 4 * 4)); }
K=$1; V=$2
vs=$((4 + $(s16 "$V"))); hs=$(($(s16 qti.audio.core.VString) + vs)); ps=$((4 + $(s16 "$K") + 12 + hs))
service call android.hardware.audio.core.IModule/default 34 i32 1 i32 1 i32 $ps s16 "$K" i32 1 i32 1 i32 $hs s16 qti.audio.core.VString i32 $vs s16 "$V" i32 0 2>&1 | tr -s " \n" " " | head -c 120
echo
