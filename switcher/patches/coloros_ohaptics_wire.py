#!/usr/bin/env python3
"""ColorOS O-Haptics on a Galaxy: oplus-services.jar's vibrator steps through OneOSLinearHaptics.

ColorOS plays its linear-motor ("O-Haptics") and RichTap effects through OPPO's vibrator HAL
extensions (HalVibrator.linearMotorVibrator*/richtap*, OplusVibratorHalWrapper). A Galaxy has
neither, so every such effect is silent. OneOSLinearHaptics (switcher/patches/OneOSLinearHaptics.java,
compiled to smali by scripts/build-ohaptics-smali.sh) plays them on the host's vibrator: Samsung's
ISehVibrator prebaked waveforms for short clicks, composed primitives / amplitude curves for the rest.

This patcher:
  1. adds the OneOSLinearHaptics classes (smali dir given) next to VibrationStepConductorExtImpl;
  2. turns each call into OPPO's HAL extension below into an invoke-static of the matching hook
     (same registers: the receiver becomes the hook's first argument);
  3. calls OneOSLinearHaptics.prepareStandardSegment(segment, vibrator, segmentIndex) where
     VibrationStepConductorExtImpl.nextVibrateStep falls through to AOSP's own steps.

Fail-closed: every call site must be found exactly as many times as listed, or nothing is written.
guest_prepare.sh turns the OPPO vibrator features on only when guards.txt names OneOSLinearHaptics.

Usage: coloros_ohaptics_wire.py <oplus-services smali root> <OneOSLinearHaptics smali dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import shutil
import sys

PKG = os.path.join("com", "android", "server", "vibrator")
HOOK = "Lcom/android/server/vibrator/OneOSLinearHaptics;"
HAL = "Lcom/android/server/vibrator/HalVibrator;"
WRAP = "Lcom/android/server/vibrator/OplusVibratorHalWrapper;"
CB = "Lvendor/aac/hardware/richtap/vibrator/IRichtapCallback;"
MARK = "# OneOS: coloros_ohaptics_wire"

# (class file, original method ref, hook name, expected count)
SITES = [
    ("PerformOplusPrebakedStep", HAL + "->linearMotorVibratorOn(IIZJ)V", "on", 1),
    ("PerformOplusPrebakedStep", HAL + "->linearMotorVibratorOff()V", "off", 1),
    ("PrebakedTurnOffVibratorStep", HAL + "->linearMotorVibratorOff()V", "off", 1),
    ("PrebakedCompleteEffectVibratorStep", HAL + "->linearMotorVibratorOff()V", "completeOff", 1),
    ("PerformRichtapStep", HAL + "->richtapPerformHe(IIII[IJJ)V", "richtapPerformHe", 1),
    ("PerformRichtapStep", HAL + "->richtapPerformEnvelope([IZIJJ)V", "richtapPerformEnvelope", 1),
    ("PerformRichtapStep", HAL + "->richtapPerformEffect(IBJJ)I", "richtapPerformEffect", 1),
    ("PerformRichtapStep", HAL + "->richtapStop()V", "richtapStop", 1),
    ("RichtapTurnOffVibratorStep", HAL + "->richtapStop()V", "richtapStop", 1),
    ("RichtapCompleteEffectVibratorStep", HAL + "->richtapStop()V", "richtapCompleteOff", 1),
    ("LinearMotorVibratorController", WRAP + "->linearMotorVibratorGetStatus()I", "getVibratorStatus", 1),
    ("LinearMotorVibratorController", WRAP + "->linearMotorVibratorSetVmax(I)V", "setVmaxFromWrapper", 1),
    ("LinearMotorVibratorController", WRAP + "->linearMotorVibratorGetVibratorTouchStyle()I", "getTouchStyle", 1),
    ("LinearMotorVibratorController", WRAP + "->linearMotorVibratorSetVibratorTouchStyle(I)V", "setTouchStyle", 1),
    ("LinearMotorVibratorController", WRAP + "->setPowerOnVibratorSwitch(Ljava/lang/String;)V", "setPowerOnSwitch", 2),
    ("LinearMotorVibratorController", WRAP + "->richtapPerformHe(IIII[I" + CB + ")V", "richtapPerformHeFromWrapper", 1),
    ("LinearMotorVibratorController", WRAP + "->richtapStop(" + CB + ")V", "richtapStopFromWrapper", 1),
    ("LinearMotorVibratorController", WRAP + "->richtapPerformHeParam(III" + CB + ")V", "richtapPerformHeParamFromWrapper", 1),
    ("LinearMotorVibratorController", WRAP + "->richtapSetHapticParam([II" + CB + ")V", "richtapSetHapticParamFromWrapper", 1),
    ("VintfHalVibratorExtImpl$StaticExtImpl", WRAP + "->linearMotorVibratorSetVmax(I)V", "setVmaxFromWrapper", 1),
    ("VintfHalVibratorExtImpl$StaticExtImpl", WRAP + "->richtapPerformHe(IIII[I" + CB + ")V", "richtapPerformHeFromWrapper", 1),
    ("VintfHalVibratorExtImpl$StaticExtImpl", WRAP + "->richtapStop(" + CB + ")V", "richtapStopFromWrapper", 1),
]

STEP = ".method public nextVibrateStep(Landroid/os/vibrator/VibrationEffectSegment;JLcom/android/server/vibrator/HalVibrator;Landroid/os/VibrationEffect$Composed;IJ)Lcom/android/server/vibrator/AbstractVibratorStep;"
STEP_TAIL = "    :cond_2\n    const/4 v0, 0x0\n\n    return-object v0\n.end method"
STEP_HOOK = ("    :cond_2\n    " + MARK + ": AOSP segments (OneOSLinearHaptics.prepareStandardSegment)\n"
             "    move-object/from16 v0, p4\n\n    move/from16 v1, p6\n\n"
             "    invoke-static {p1, v0, v1}, " + HOOK +
             "->prepareStandardSegment(Landroid/os/vibrator/VibrationEffectSegment;" + HAL + "I)V\n\n"
             "    const/4 v0, 0x0\n\n    return-object v0\n.end method")


def die(msg):
    sys.exit("coloros_ohaptics_wire: " + msg)


def hook_ref(orig, hook):
    owner, rest = orig.split("->", 1)
    args, ret = rest[rest.index("(") + 1:].split(")", 1)
    return HOOK + "->" + hook + "(" + owner + args + ")" + ret


def main(root, hapdir):
    if not os.path.isdir(root) or not os.path.isfile(os.path.join(hapdir, "OneOSLinearHaptics.smali")):
        sys.exit(__doc__)
    dexes = [d for d in sorted(os.listdir(root))
             if d.startswith("smali") and os.path.isfile(os.path.join(root, d, PKG, "VibrationStepConductorExtImpl.smali"))]
    if len(dexes) != 1:
        die(f"VibrationStepConductorExtImpl found in {len(dexes)} dex dirs (1 expected)")
    dex = dexes[0]
    pkgdir = os.path.join(root, dex, PKG)
    for d in os.listdir(root):
        if d.startswith("smali") and os.path.exists(os.path.join(root, d, PKG, "OneOSLinearHaptics.smali")):
            die("already patched")

    texts = {}
    for cls, orig, hook, want in SITES:
        path = os.path.join(pkgdir, cls + ".smali")
        if path not in texts:
            if not os.path.isfile(path):
                die(f"{cls} is not in {dex}")
            texts[path] = open(path).read()
        pat = re.compile(r"^(    )invoke-(?:interface|virtual)(/range)? (\{[^}]*\}), " + re.escape(orig) + r"$", re.M)
        found = len(pat.findall(texts[path]))
        if found != want:
            die(f"{cls}: {orig} found {found} times ({want} expected)")
        texts[path] = pat.sub(lambda m: m.group(1) + MARK + "\n" + m.group(1) + "invoke-static" + (m.group(2) or "") +
                              " " + m.group(3) + ", " + hook_ref(orig, hook), texts[path])

    step = os.path.join(pkgdir, "VibrationStepConductorExtImpl.smali")
    text = texts.get(step) or open(step).read()
    parts = text.split(STEP, 1)
    if len(parts) != 2 or parts[1].split(".end method", 1)[0].count(":cond_2") != 3:
        die("nextVibrateStep is not in the expected shape")
    body, after = parts[1].split(".end method", 1)
    if not (body + ".end method").endswith(STEP_TAIL) or ".locals 12" not in body:
        die("nextVibrateStep does not end in the expected fall-through")
    texts[step] = parts[0] + STEP + (body + ".end method")[:-len(STEP_TAIL)] + STEP_HOOK + after

    added = sorted(f for f in os.listdir(hapdir) if f.startswith("OneOSLinearHaptics") and f.endswith(".smali"))
    for f in added:
        if os.path.exists(os.path.join(pkgdir, f)):
            die(f"{f} already in {dex}")
    for path, t in texts.items():
        open(path, "w").write(t)
    for f in added:
        shutil.copyfile(os.path.join(hapdir, f), os.path.join(pkgdir, f))
    print(f"coloros_ohaptics_wire: {sum(s[3] for s in SITES)} HAL extension calls + nextVibrateStep "
          f"through OneOSLinearHaptics ({len(added)} classes in {dex})", file=sys.stderr)
    print(dex)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
