#!/usr/bin/env python3
"""vivo's own haptic effects played on a Galaxy's vibrator (OriginOS).

OriginOS plays its touch and system haptics as ExtPrebakedSegment: vivo effect ids (e.g. 134 for
a touch, 261-300 / 9151-9300 for its touch styles) with a "stepless" strength 10-255.
VintfHalVibrator$DefaultHalVibrator.on(JJ, ExtPrebakedSegment) hands both straight to the
vibrator HAL's perform(). vivo's HAL knows those ids; a Galaxy's HAL supports Android's
standard effects only (CLICK, DOUBLE_CLICK, TICK, HEAVY_CLICK) with strength LIGHT/MEDIUM/STRONG,
so it refuses every one: vibrator_manager showed "ExtPrebakedSegment=134(MEDIUM, no fallback)
ignored_unsupported" and no OriginOS touch ever vibrated (owner's A36, 12-14).

This patcher adds OneOSVivoHaptics (smali below) and, in that on() method, right after the
strength is chosen (`move v13, v5` before mVibratorInfo is read), maps the effect and the
strength: the effect offset register is set so that the HAL gets
OneOSVivoHaptics.effect(id, offset, strength) and the strength
OneOSVivoHaptics.strength(strength). Android's own ids 0-21 pass unchanged.
persist.oneos.vivo_haptics=0 turns the mapping off (vivo's ids again).

Fail-closed: the method and its anchor must each be found exactly once, or nothing is written.

Usage: vivo_haptics_map.py <apktool decoded services.jar dir>
Prints the smali_* directory it changed.
"""
import os
import re
import sys

CLS_PATH = os.path.join("com", "android", "server", "vibrator", "VintfHalVibrator$DefaultHalVibrator.smali")
HOOK = "Lcom/android/server/vibrator/OneOSVivoHaptics;"
SEG = "Landroid/os/vibrator/ExtPrebakedSegment;"
MARK = "# OneOS: vivo_haptics_map"
METHOD = re.compile(r"^\.method public on\(JJ" + re.escape(SEG) + r"\)J$(.*?)^\.end method$", re.M | re.S)
ANCHOR = re.compile(
    r"^([ \t]*)move (v\d+), (v\d+)\n((?:[ \t]*\n|[ \t]*\.line \d+\n|[ \t]*\.local [^\n]*\n)*)([ \t]*)iget-object \3, p0, "
    r"Lcom/android/server/vibrator/VintfHalVibrator\$DefaultHalVibrator;->mVibratorInfo:Landroid/os/VibratorInfo;$",
    re.M)
# The effect offset (touch-style offset) is added to getEffectId() in both HAL calls below the anchor.
OFFSET = re.compile(r"^\s*add-int(?:/2addr)? v\d+, (v\d+)(?:, (v\d+))?$", re.M)

HELPER = """.class public final Lcom/android/server/vibrator/OneOSVivoHaptics;
.super Ljava/lang/Object;
.source "OneOSVivoHaptics.java"

# OneOS (patches/vivo_haptics_map.py): vivo's ExtPrebakedSegment effects mapped to the
# standard effects a Galaxy's vibrator HAL performs.

.method public constructor <init>()V
    .registers 1
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    return-void
.end method

.method private static enabled()Z
    .registers 2
    const-string v0, "persist.oneos.vivo_haptics"
    const/4 v1, 0x1
    invoke-static {v0, v1}, Landroid/os/SystemProperties;->getBoolean(Ljava/lang/String;Z)Z
    move-result v0
    return v0
.end method

# The id the HAL gets: Android's own ids (0-21) as they are; vivo's ids by the strength
# vivo asked for: light = TICK (2), strong = HEAVY_CLICK (5), else CLICK (0).
.method public static effect(III)I
    .registers 5
    add-int v0, p0, p1
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoHaptics;->enabled()Z
    move-result v1
    if-eqz v1, :keep
    if-ltz v0, :map
    const/16 v1, 0x15
    if-le v0, v1, :keep
    :map
    invoke-static {p2}, Lcom/android/server/vibrator/OneOSVivoHaptics;->strength(I)I
    move-result v1
    if-nez v1, :not_light
    const/4 v0, 0x2
    return v0
    :not_light
    const/4 v2, 0x2
    if-ne v1, v2, :click
    const/4 v0, 0x5
    return v0
    :click
    const/4 v0, 0x0
    :keep
    return v0
.end method

# The strength the HAL gets: LIGHT 0 / MEDIUM 1 / STRONG 2 as they are; vivo's stepless
# 10-255 in three bands (under 90 light, under 180 medium, else strong); anything else medium.
.method public static strength(I)I
    .registers 3
    invoke-static {}, Lcom/android/server/vibrator/OneOSVivoHaptics;->enabled()Z
    move-result v0
    if-eqz v0, :keep
    if-ltz p0, :medium
    const/4 v0, 0x2
    if-le p0, v0, :keep
    const/16 v0, 0x5a
    if-ge p0, v0, :not_light
    const/4 v0, 0x0
    return v0
    :not_light
    const/16 v0, 0xb4
    if-ge p0, v0, :strong
    :medium
    const/4 v0, 0x1
    return v0
    :strong
    const/4 v0, 0x2
    return v0
    :keep
    return p0
.end method
"""


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = sys.argv[1]
    hits = [d for d in sorted(os.listdir(root)) if d.startswith("smali") and os.path.isfile(os.path.join(root, d, CLS_PATH))]
    if len(hits) != 1:
        sys.exit(f"vivo_haptics_map: DefaultHalVibrator found in {len(hits)} dex dirs")
    d = hits[0]
    p = os.path.join(root, d, CLS_PATH)
    text = open(p).read()
    if MARK in text:
        print(d)
        return
    ms = list(METHOD.finditer(text))
    if len(ms) != 1:
        sys.exit(f"vivo_haptics_map: on(JJ ExtPrebakedSegment) found {len(ms)} times")
    body = ms[0].group(1)
    anchors = list(ANCHOR.finditer(body))
    if len(anchors) != 1:
        sys.exit(f"vivo_haptics_map: anchor found {len(anchors)} times")
    a = anchors[0]
    ind, strength_reg, tmp = a.group(1), a.group(2), a.group(3)
    sr = re.findall(r"invoke-virtual/range \{(p\d+) \.\. \1\}, " + re.escape(SEG) + r"->getEffectId\(\)I", body)
    if not sr or len(set(sr)) != 1:
        sys.exit(f"vivo_haptics_map: segment register unclear {set(sr)}")
    seg_reg = sr[0]
    after = body[a.end():]
    offs = OFFSET.findall(after)
    regs = {r for pair in offs for r in pair if r}
    # the offset register: the one added in both HAL paths that is not the id just read
    cands = [r for r in regs if sum(1 for pair in offs if r in pair) >= 2]
    if len(cands) != 1:
        sys.exit(f"vivo_haptics_map: offset register unclear {sorted(regs)} {offs}")
    off = cands[0]
    if off in (strength_reg, tmp) or not off.startswith("v") or int(off[1:]) > 15 or int(strength_reg[1:]) > 15:
        sys.exit(f"vivo_haptics_map: registers out of range off={off} strength={strength_reg}")
    tmp2 = "v6" if tmp != "v6" and off != "v6" and strength_reg != "v6" else "v7"
    ins = (f"{ind}{MARK}: vivo's effect and stepless strength mapped to the standard ones a Galaxy's HAL performs.\n"
           f"{ind}invoke-virtual/range {{{seg_reg} .. {seg_reg}}}, {SEG}->getEffectId()I\n"
           f"{ind}move-result {tmp}\n"
           f"{ind}invoke-static {{{tmp}, {off}, {strength_reg}}}, {HOOK}->effect(III)I\n"
           f"{ind}move-result {tmp2}\n"
           f"{ind}sub-int {off}, {tmp2}, {tmp}\n"
           f"{ind}invoke-static {{{strength_reg}}}, {HOOK}->strength(I)I\n"
           f"{ind}move-result {strength_reg}\n")
    cut = body.index("\n", a.start()) + 1
    new_body = body[:cut] + ins + body[cut:]
    text = text[:ms[0].start(1)] + new_body + text[ms[0].end(1):]
    open(p, "w").write(text)
    hp = os.path.join(root, d, "com", "android", "server", "vibrator", "OneOSVivoHaptics.smali")
    open(hp, "w").write(HELPER)
    print(f"vivo_haptics_map: offset {off}, strength {strength_reg}, temps {tmp}/{tmp2}", file=sys.stderr)
    print(d)


if __name__ == "__main__":
    main()
