"""Old-API cameras (android.hardware.Camera) in ColorOS on a Galaxy: the app's own package name, not its activity (0.5.74).

ColorOS's Camera.cameraInit replaces the attribution's package name with ICameraExt.getComponentName(), the
"package/activity" OPPO's own cameraserver reads for its camera whitelists. One UI's cameraserver checks that name
against the caller's uid (AppOps) like AOSP, finds no such package and drops the client within ~20 ms: WhatsApp's and
Telegram's "link a device" QR scanners (Camera API1) stayed black on every ColorOS guest while the ColorOS camera and
Camera2 apps worked (A34 R3219: 'AppOps: Bad call made by uid 1047. Package "com.whatsapp/com.whatsapp.
companiondevice.qrcode.DevicePairQrScannerActivity" does not belong to uid ...', then the disconnect).

The three instructions that read the component name and set it as the package go; the builder keeps the context's
attribution source as AOSP has it. The builder call returns the builder itself, so its register stays right.

Usage: coloros_camera1_package.py <smali root dir>
Prints the smali_* directory it changed (none when the jar has no such code: not ColorOS, or already patched).
"""
import os
import re
import sys

REL = os.path.join("android", "hardware", "Camera.smali")
NOISE = r"(?:\n\n    \.line \d+)?"
EXT = re.compile(
    r"\n\n    sget-object (v\d+), Landroid/hardware/Camera;->sCamExt:Landroid/hardware/ICameraExt;" + NOISE +
    r"\n\n    invoke-interface \{\1\}, Landroid/hardware/ICameraExt;->getComponentName\(\)Ljava/lang/String;" + NOISE +
    r"\n\n    move-result-object \1" + NOISE +
    r"\n\n    invoke-virtual \{(v\d+), \1\}, Landroid/content/AttributionSource\$Builder;->setPackageName\(Ljava/lang/String;\)"
    r"Landroid/content/AttributionSource\$Builder;"
    r"(?:\n\n    move-result-object \2)?")
METHOD = re.compile(r"^\.method [a-z ]*cameraInit\(.*?^\.end method\n", re.S | re.M)


def main(root):
    found = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
             if os.path.join(d, f).endswith(os.sep + REL)]
    if len(found) != 1:
        sys.exit(f"coloros_camera1_package: expected one android/hardware/Camera.smali, found {len(found)}")
    path = found[0]
    s = open(path, encoding="utf-8").read()
    m = METHOD.search(s)
    if not m:
        sys.exit("coloros_camera1_package: no Camera.cameraInit: not patched")
    body = m.group(0)
    if "ICameraExt;->getComponentName()" not in body:
        return
    new, n = EXT.subn("", body)
    if n != 1 or "ICameraExt;->getComponentName()" in new:
        sys.exit(f"coloros_camera1_package: cameraInit's component name code has another shape ({n} matches): not patched")
    open(path, "w", encoding="utf-8").write(s[:m.start()] + new + s[m.end():])
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
