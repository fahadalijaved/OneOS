set -e
SDK=$(readlink -f ~/Android/Sdk)
ls $SDK/build-tools/36.0.0/lib/d8.jar
F=/tmp/fakesdk; rm -rf $F; mkdir -p $F/build-tools/36.0.0 $F/platforms/android-36
ln -s $SDK/platforms/android-36/android.jar $F/platforms/android-36/android.jar
printf '#!/bin/sh\nexec java -cp %s com.android.tools.r8.D8 "$@"\n' "$SDK/build-tools/36.0.0/lib/d8.jar" > $F/build-tools/36.0.0/d8
chmod +x $F/build-tools/36.0.0/d8
cd /mnt/c/Development/OneOS-1
export ANDROID_HOME=$F APKTOOL=/mnt/c/Users/SGUser1/AppData/Local/Temp/claude/1331386354be6c23/57a1b6b7-4d28-4e09-83c9-a339015ff428/scratchpad/tools/apktool.jar
sh scripts/build-guest-fp-smali.sh
sh scripts/build-gaze-smali.sh
