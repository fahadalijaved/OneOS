"""The in-display sensor's place on Samsung's HIDL fingerprint HAL too (0.5.74).

guest_udfps_location.py gives the AIDL provider the phone's sensor place (OneOSUdfps.props()). A guest on a Galaxy
with Samsung's HIDL fingerprint HAL (S22s, S23 FE, F55/M55s, A52s) never asks there: AuthService.
getHidlFingerprintSensorProps reads the image's own config_udfps_sensor_props ({x, y, radius}), the place of the
phone the image was made for. ColorOS 17 on the F55 drew its fingerprint spot at the Find X9 Ultra's 540,1636 while
the sensor is at 540,2216 (R3212, One UI's own UdfpsOverlayParams: sensorBounds 448,2125-632,2310): "the light is in
the wrong spot", and no capture.

The array getIntArray returns there goes through OneOSUdfps.hidlLocation(int[]) first: the phone's place from
/data/system/oneos_udfps (guest_prepare.sh), or the array as it was. The method reads the int array only once, right
at its start, so the first getIntArray in it is the one.

The checked-in OneOSUdfps.smali (scripts/build-udfps-smali.sh OneOSUdfps) replaces a jar's older copy, wherever
guest_udfps_location.py or guest_seh_touch.py put it; a jar without the class gets it next to FingerprintProvider.

Usage: guest_udfps_hidl_location.py <smali root dir>
Prints the smali_* directories it changed, one per line.
"""
import filecmp
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "aidl")
HELPER = "Lcom/android/server/biometrics/sensors/fingerprint/aidl/OneOSUdfps;"
AUTH = os.path.join("com", "android", "server", "biometrics", "AuthService.smali")
ADAPTER = os.path.join("com", "android", "server", "biometrics", "sensors", "fingerprint", "hidl",
                       "HidlToAidlSensorAdapter.smali")
METHOD = re.compile(r"^\.method private getHidlFingerprintSensorProps\(II\)Landroid/hardware/fingerprint/"
                    r"FingerprintSensorPropertiesInternal;\n.*?^\.end method\n", re.S | re.M)
READ = re.compile(r"(    invoke-virtual \{(v\d+), v\d+\}, Landroid/content/res/Resources;->getIntArray\(I\)\[I\n\n"
                  r"    move-result-object (v\d+)\n)")
HIDL_ADAPTER_RE = re.compile(
    r"    new-instance v0, Ljava/util/ArrayList;\n\n"
    r"    invoke-direct \{v0\}, Ljava/util/ArrayList;-><init>\(\)V\n\n"
    r"(?:    move-object v1, p4\n\n    move v2, p7\n\n)?"
    r"    invoke-static \{p4, v0, p7\}, "
    r"Lcom/android/server/biometrics/sensors/fingerprint/aidl/Sensor;->getFingerprintSensorPropertiesInternal\("
    r"Landroid/hardware/biometrics/fingerprint/SensorProps;Ljava/util/List;Z\)"
    r"Landroid/hardware/fingerprint/FingerprintSensorPropertiesInternal;\n"
)
HIDL_ADAPTER_PATCH = (
    f"    invoke-static {{}}, {HELPER}->props()Ljava/util/List;\n\n"
    "    move-result-object v0\n\n"
    "    if-eqz v0, :oneos_hidl_no_udfps\n\n"
    "    iget-byte v1, p4, Landroid/hardware/biometrics/fingerprint/SensorProps;->sensorType:B\n\n"
    "    if-nez v1, :oneos_hidl_have_udfps\n\n"
    "    const/4 v1, 0x2\n\n"
    "    iput-byte v1, p4, Landroid/hardware/biometrics/fingerprint/SensorProps;->sensorType:B\n\n"
    "    goto :oneos_hidl_have_udfps\n\n"
    "    :oneos_hidl_no_udfps\n"
    "    new-instance v0, Ljava/util/ArrayList;\n\n"
    "    invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V\n\n"
    "    :oneos_hidl_have_udfps\n"
    "    invoke-static {p4, v0, p7}, "
    "Lcom/android/server/biometrics/sensors/fingerprint/aidl/Sensor;->getFingerprintSensorPropertiesInternal("
    "Landroid/hardware/biometrics/fingerprint/SensorProps;Ljava/util/List;Z)"
    "Landroid/hardware/fingerprint/FingerprintSensorPropertiesInternal;\n"
)


def find(root, rel):
    return [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if os.path.join(d, f).endswith(os.sep + rel)]


def top(root, path):
    return os.path.relpath(path, root).split(os.sep)[0]


def main(root):
    changed = []
    auths = find(root, AUTH)
    if len(auths) != 1:
        sys.exit(f"guest_udfps_hidl_location: expected one AuthService.smali, found {len(auths)}")
    s = open(auths[0], encoding="utf-8").read()
    m = METHOD.search(s)
    if m:
        body = m.group(0)
        if HELPER + "->hidlLocation" not in body:
            r = READ.search(body)
            if not r or body.count("getIntArray(I)[I") != 1:
                sys.exit("guest_udfps_hidl_location: getHidlFingerprintSensorProps does not read one int array: not patched")
            reg = r.group(3)
            hook = (f"\n    invoke-static {{{reg}}}, {HELPER}->hidlLocation([I)[I\n\n"
                    f"    move-result-object {reg}\n")
            body = body[:r.end()] + hook + body[r.end():]
            open(auths[0], "w", encoding="utf-8").write(s[:m.start()] + body + s[m.end():])
            changed.append(top(root, auths[0]))
    else:
        adapters = find(root, ADAPTER)
        if not adapters:
            # A framework without the HIDL fingerprint path (Moto's Android 17, Hello UI 17 12-20) has nothing to place:
            # the AIDL provider's place is guest_udfps_location's.
            print("guest_udfps_hidl_location: no AuthService.getHidlFingerprintSensorProps(II) (no HIDL fingerprint "
                  "path in this framework): nothing to patch", file=sys.stderr)
            return
        if len(adapters) != 1:
            sys.exit(f"guest_udfps_hidl_location: expected one HidlToAidlSensorAdapter, found {len(adapters)}")
        ad = open(adapters[0], encoding="utf-8").read()
        if HELPER + "->props()" not in ad:
            matches = list(HIDL_ADAPTER_RE.finditer(ad))
            if len(matches) != 1:
                sys.exit("guest_udfps_hidl_location: unexpected HidlToAidlSensorAdapter constructor shape: not patched")
            open(adapters[0], "w", encoding="utf-8").write(HIDL_ADAPTER_RE.sub(lambda _: HIDL_ADAPTER_PATCH, ad, count=1))
            changed.append(top(root, adapters[0]))
    src = os.path.join(HERE, "OneOSUdfps.smali")
    helpers = find(root, os.path.join(PKG, "OneOSUdfps.smali"))
    if len(helpers) > 1:
        sys.exit(f"guest_udfps_hidl_location: {len(helpers)} copies of OneOSUdfps.smali")
    if helpers:
        dst = helpers[0]
    else:
        prov = find(root, os.path.join(PKG, "FingerprintProvider.smali"))
        if len(prov) != 1:
            sys.exit("guest_udfps_hidl_location: no OneOSUdfps and no single FingerprintProvider to put it next to")
        dst = os.path.join(os.path.dirname(prov[0]), "OneOSUdfps.smali")
    if not (os.path.exists(dst) and filecmp.cmp(src, dst, shallow=False)):
        shutil.copyfile(src, dst)
        changed.append(top(root, dst))
    for d in sorted(set(changed)):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
