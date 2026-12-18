#!/usr/bin/env python3
"""AbstractVibratorStep.changeAmplitude: resolve DEFAULT_AMPLITUDE (-1) before it reaches the vibrator HAL.

One UI 9.5's vibrator service (VintfHalVibrator) hands a waveform step's amplitude to IVibrator.setAmplitude as it
is, including VibrationEffect.DEFAULT_AMPLITUDE (-1.0) for "default strength". The phones' own vibrator HALs reject
anything outside 0..1 with IllegalArgumentException, so every such vibration (keyboard, touch, notification
waveforms) logged an exception with its stack, about 8 a minute (A36, One UI 9.5 beta 3, 12-17), and played at
whatever amplitude the motor was left at. -1 (any negative) now becomes the configured default
(VibrationConfig.getDefaultVibrationAmplitude(), 1..255) / 255, as the older vibrator service resolved it.

usage: guest_vibrator_default_amplitude.py <apktool decoded services directory>
"""

import re
import sys
from pathlib import Path

CLASS = Path("com/android/server/vibrator/AbstractVibratorStep.smali")
METHOD = re.compile(r"(?ms)^\.method public (?:final )?changeAmplitude\(F\)V\n    \.locals (?P<n>\d+)\n.*?^\.end method\n")
NEEDED = (
    (Path("com/android/server/vibrator/Step.smali"),
     ".field public final conductor:Lcom/android/server/vibrator/VibrationStepConductor;"),
    (Path("com/android/server/vibrator/VibrationStepConductor.smali"),
     ".field public vibrationSettings:Lcom/android/server/vibrator/VibrationSettings;"),
    (Path("com/android/server/vibrator/VibrationSettings.smali"),
     ".field public final mVibrationConfig:Landroid/os/vibrator/VibrationConfig;"),
)
MARK = "# OneOS: DEFAULT_AMPLITUDE resolved"
INSERT = f"""    {MARK}
    const/4 v0, 0x0

    cmpg-float v0, p1, v0

    if-gez v0, :oneos_amplitude_ok

    iget-object v0, p0, Lcom/android/server/vibrator/Step;->conductor:Lcom/android/server/vibrator/VibrationStepConductor;

    iget-object v0, v0, Lcom/android/server/vibrator/VibrationStepConductor;->vibrationSettings:Lcom/android/server/vibrator/VibrationSettings;

    iget-object v0, v0, Lcom/android/server/vibrator/VibrationSettings;->mVibrationConfig:Landroid/os/vibrator/VibrationConfig;

    invoke-virtual {{v0}}, Landroid/os/vibrator/VibrationConfig;->getDefaultVibrationAmplitude()I

    move-result v0

    int-to-float v0, v0

    const/high16 v1, 0x437f0000    # 255.0f

    div-float p1, v0, v1

    :oneos_amplitude_ok
"""


def find(root: Path, rel: Path) -> Path:
    found = [d / rel for d in root.glob("smali*") if (d / rel).is_file()]
    if len(found) != 1:
        raise SystemExit(f"expected exactly one {rel}")
    return found[0]


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__.strip().splitlines()[-1])
    root = Path(sys.argv[1])
    path = find(root, CLASS)
    source = path.read_text()
    if MARK in source:
        print(path.relative_to(root).parts[0])
        return
    for rel, field in NEEDED:
        if field not in find(root, rel).read_text():
            raise SystemExit(f"{rel}: {field} not found")
    methods = list(METHOD.finditer(source))
    if len(methods) != 1:
        raise SystemExit("expected exactly one changeAmplitude(F)V")
    m = methods[0]
    body = m.group(0)
    if "->setAmplitude(F)Z" not in body:
        raise SystemExit("changeAmplitude: no setAmplitude(F)Z call")
    head = f"    .locals {max(int(m['n']), 2)}\n"
    first_line_end = body.index("\n") + 1
    locals_end = body.index("\n", first_line_end) + 1
    new_body = body[:first_line_end] + head + "\n" + INSERT + body[locals_end:]
    path.write_text(source[:m.start()] + new_body + source[m.end():])
    print(path.relative_to(root).parts[0])


if __name__ == "__main__":
    main()
