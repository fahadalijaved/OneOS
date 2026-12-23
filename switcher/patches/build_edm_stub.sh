#!/bin/sh
# Build switcher/assets/OneOSEdmStub.dex from OneOSEdmStub.java and
# OneOSCameraWorker.java (0.4.34: the stand-ins for the One UI services the
# shared cameraserver asks on every camera open) and OneOSSoundFx.java (0.4.58:
# the vendor effect HAL's Dolby on the guest's output mix, an experiment).
#
#   switcher/patches/build_edm_stub.sh
#
# The dex is committed (like switcher/assets/zygote_exec and
# switcher/probe-av/avprobe.apk): the app ships it with the session scripts
# (sessionScripts in app/build.gradle.kts), so no package set has to be rebuilt
# for it. Re-run this after changing the .java and commit both.
#
# Needs ANDROID_HOME (default /opt/android-sdk): a platform's android.jar to
# compile against, and d8 from the build tools. --min-api 31 covers every phone
# OneOS runs on (Android 12 and newer).
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
SDK=${ANDROID_HOME:-/opt/android-sdk}

AJ=$(ls -d "$SDK"/platforms/* 2>/dev/null | sort -V | tail -1)/android.jar
[ -f "$AJ" ] || { echo "no android.jar under $SDK/platforms" >&2; exit 1; }
D8=$(ls "$SDK"/build-tools/*/d8 2>/dev/null | sort -V | tail -1)
[ -n "$D8" ] || { echo "no d8 under $SDK/build-tools" >&2; exit 1; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT INT TERM
mkdir -p "$WORK/classes"
# OneOSAon asks the guest's face service for a match (android.hardware.face.FaceManager, hidden: not in
# android.jar). Compile-only stubs of what it calls; they are not part of the dex.
mkdir -p "$WORK/stub/android/hardware/face" "$WORK/stub/android/hardware/biometrics" "$WORK/stubcls"
cat > "$WORK/stub/android/hardware/biometrics/CryptoObject.java" <<'STUB'
package android.hardware.biometrics;
public class CryptoObject { }
STUB
cat > "$WORK/stub/android/hardware/face/FaceManager.java" <<'STUB'
package android.hardware.face;
public class FaceManager {
    public static class AuthenticationResult { }
    public abstract static class AuthenticationCallback {
        public void onAuthenticationSucceeded(AuthenticationResult result) { }
        public void onAuthenticationFailed() { }
        public void onAuthenticationError(int errorCode, CharSequence errString) { }
    }
    public boolean hasEnrolledTemplates(int userId) { throw new RuntimeException("stub"); }
    public void authenticate(android.hardware.biometrics.CryptoObject crypto, android.os.CancellationSignal cancel,
            AuthenticationCallback callback, android.os.Handler handler, int userId) { throw new RuntimeException("stub"); }
}
STUB
javac -nowarn --release 17 -classpath "$AJ" -d "$WORK/stubcls" "$WORK/stub/android/hardware/biometrics/CryptoObject.java" "$WORK/stub/android/hardware/face/FaceManager.java"

javac -nowarn --release 17 -classpath "$AJ:$WORK/stubcls" -d "$WORK/classes" "$HERE/OneOSEdmStub.java" "$HERE/OneOSCameraWorker.java" "$HERE/OneOSSoundFx.java" "$HERE/OneOSScreenWatch.java" "$HERE/OneOSAudioParam.java" "$HERE/OneOSNtColor.java" "$HERE/OneOSCfmsStub.java" "$HERE/OneOSUrccBridge.java" "$HERE/OneOSAppFeatureSeed.java" "$HERE/OneOSAon.java" "$HERE/OneOSMicMode.java" "$HERE/OneOSWifiQrWatch.java" "$HERE/OneOSAppDataWatch.java" "$HERE/OneOSTspOpt.java"
"$D8" --release --min-api 31 --lib "$AJ" --classpath "$WORK/stubcls" --output "$WORK" "$WORK"/classes/*.class
mv "$WORK/classes.dex" "$ROOT/switcher/assets/OneOSEdmStub.dex"

echo "built switcher/assets/OneOSEdmStub.dex ($(stat -c%s "$ROOT/switcher/assets/OneOSEdmStub.dex") bytes)"
echo "android.jar: $AJ"
echo "d8:          $D8"
