#!/usr/bin/env python3
"""vivo OriginOS haptics like O-Haptics: services.jar's vibrator plays vivo's effects through OneOSVivoLinearHaptics.

vivo_haptics_map.py made vivo's ExtPrebakedSegment effects play at all on a Galaxy, as one of
CLICK/TICK/HEAVY_CLICK at three strengths: every OriginOS touch, swipe and scroll felt like the same weak
click (owner's A36, 12-15). vivo's RichTap HE patterns (RichTapVibrationEffect$PatternHe) never played:
DefaultHalVibrator.on(JJ PatternHe Z) hands them to VxVibrationUtils.startHeVibration ->
VivoVibratorServiceImpl.startRichtapVibration -> libvivo_servers performVivoRichtap, which needs vivo's
vendor.aac.hardware.richtap IRichtapVibrator extension of IVibrator/default; a Galaxy's extension is
Samsung's ISehVibrator, so the result is <= 0 and nothing vibrates.

OneOSVivoLinearHaptics (switcher/patches/OneOSVivoLinearHaptics.java, smali by
scripts/build-vivo-ohaptics-smali.sh) plays them on Samsung's ISehVibrator prebaked waveforms, as
OneOSLinearHaptics does for ColorOS. In VintfHalVibrator$DefaultHalVibrator this patcher:
  1. on(JJ ExtPrebakedSegment): before vivo_haptics_map.py's mapping, playEffect(id, offset, strength);
     a duration > 0 becomes the result, DefaultHalVibrator's own completion callback is posted after it
     (as its no-callback branch does) and the HAL call is skipped; -1 leaves the mapping as it was;
  2. on(JJ PatternHe Z): when vivo's RichTap call returned <= 0, playHe(amplitude, freq, pattern) with the
     same completion callback;
  3. off(): cancel() first (pulses still to come are dropped);
  4. on(JJJ): prepareOneShot() first (Samsung's FF input back in constant mode after a prebaked pattern);
  5. on(JJ [PrimitiveSegment]): setAmplitude(1.0) first when needsGainReset() (gain after a prebaked pattern).
persist.oneos.vivo_haptics_rich=0 turns the player off on the phone (vivo_haptics_map.py's mapping alone).

Run after vivo_haptics_map.py (its mapping block is the anchor). Fail-closed: every anchor must be found
exactly once and every register must be usable, or nothing is written. Already patched: nothing changes.

Usage: vivo_ohaptics_wire.py <apktool decoded services.jar dir> <vivohaptics smali dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import shutil
import sys

PKG = os.path.join("com", "android", "server", "vibrator")
CLS = "VintfHalVibrator$DefaultHalVibrator"
SELF = "Lcom/android/server/vibrator/VintfHalVibrator$DefaultHalVibrator;"
HOOK = "Lcom/android/server/vibrator/OneOSVivoLinearHaptics;"
MAP = "Lcom/android/server/vibrator/OneOSVivoHaptics;"
SEG = "Landroid/os/vibrator/ExtPrebakedSegment;"
HE = "Landroid/os/RichTapVibrationEffect$PatternHe;"
CB = "Lcom/android/server/vibrator/HalVibrator$Callbacks;"
MARK = "# OneOS: vivo_ohaptics_wire"
GAP = r"(?:[ \t]*\n|[ \t]*\.line \d+\n)*"  # blank and .line lines apktool puts between instructions

M_EXT = ".method public on(JJ" + SEG + ")J"
M_HE = ".method public on(JJ" + HE + "Z)J"
M_OFF = ".method public off()Z"
M_MS = ".method public on(JJJ)J"
M_PRIM = ".method public on(JJ[Landroid/os/vibrator/PrimitiveSegment;)J"

POST = ("{ind}iget-object {h}, {this}, " + SELF + "->mHandler:Landroid/os/Handler;\n"
        "{ind}invoke-direct/range {{p0 .. p4}}, " + SELF + "->newVibrationCallback(JJ)Ljava/lang/Runnable;\n"
        "{ind}move-result-object {r}\n"
        "{ind}int-to-long {w}, {res}\n"
        "{ind}invoke-virtual {{{h}, {r}, {w}, {w1}}}, Landroid/os/Handler;->postDelayed(Ljava/lang/Runnable;J)Z\n")


def die(msg):
    sys.exit("vivo_ohaptics_wire: " + msg)


def reg(r):
    return int(r[1:])


def method(text, header):
    """(start, end) of the body between the header line and its .end method, exactly once."""
    hits = [m.start() for m in re.finditer("^" + re.escape(header) + "$", text, re.M)]
    if len(hits) != 1:
        die(f"{header} found {len(hits)} times (1 expected)")
    start = text.index("\n", hits[0]) + 1
    end = text.index("\n.end method", start) + 1
    return start, end


def one(pattern, body, what):
    ms = list(re.finditer(pattern, body, re.M))
    if len(ms) != 1:
        die(f"{what} found {len(ms)} times (1 expected)")
    return ms[0]


def locals_of(body, what):
    m = one(r"^[ \t]*\.locals (\d+)$", body, what + " .locals")
    return int(m.group(1))


def first_insn(body):
    """Offset of the first instruction or label, after .locals/.param/.annotation lines."""
    pos, in_ann = 0, False
    for line in body.splitlines(True):
        s = line.strip()
        if in_ann:
            in_ann = not s.startswith(".end annotation")
        elif s.startswith(".annotation"):
            in_ann = True
        elif s and not s.startswith((".locals", ".registers", ".param", ".end param", ".prologue", "#")):
            return pos
        pos += len(line)
    die("method without instructions")


def temps(pool, busy, n_single, wide=True):
    """n_single free 4-bit registers and a free 4-bit wide pair from pool."""
    free = sorted({r for r in pool if r not in busy and reg(r) < 15}, key=reg)
    pair = None
    if wide:
        for r in free:
            if f"v{reg(r) + 1}" in free:
                pair = r
                break
        if pair is None:
            die(f"no free register pair in {sorted(pool, key=reg)} (busy {sorted(busy)})")
        free = [r for r in free if r not in (pair, f"v{reg(pair) + 1}")]
    if len(free) < n_single:
        die(f"not enough free registers in {sorted(pool, key=reg)} (busy {sorted(busy)})")
    return free[:n_single], pair


def range_regs(a, b):
    return {f"v{i}" for i in range(reg(a), reg(b) + 1)}


def patch_ext(body):
    """1. on(JJ ExtPrebakedSegment): playEffect before vivo_haptics_map.py's block."""
    if locals_of(body, "on(ExtPrebaked)") > 15:
        die("on(ExtPrebaked): p0 is not a 4-bit register")
    m = one(r"^([ \t]*)invoke-static \{(v\d+), (v\d+), (v\d+)\}, " + re.escape(MAP) + r"->effect\(III\)I$",
            body, "vivo_haptics_map.py's effect() call (run vivo_haptics_map.py first)")
    ind, off, strength = m.group(1), m.group(3), m.group(4)
    # vivo_haptics_map.py's block starts with its comment (fresh decode) or with its getEffectId call.
    head = body[:m.start()]
    g = list(re.finditer(r"^[ \t]*invoke-virtual/range \{(p\d+) \.\. \1\}, " + re.escape(SEG)
                         + r"->getEffectId\(\)I\n" + GAP + r"[ \t]*move-result v\d+\n" + GAP + r"\Z", head, re.M))
    if len(g) != 1:
        die("on(ExtPrebaked): the mapping block's getEffectId call is not right before effect()")
    seg, at = g[0].group(1), g[0].start()
    c = head.rfind("\n", 0, max(0, at - 1)) + 1
    if head[c:at].strip().startswith("# OneOS: vivo_haptics_map"):
        at = c
    j = one(r"^((?:[ \t]*:\w+\n)+)[ \t]*if-lez (v\d+), :\w+\n(?:[ \t]*\n|[ \t]*\.line \d+\n)*[ \t]*int-to-long (v\d+), \2\n"
            r"(?:[ \t]*\n)*[ \t]*iput-wide \3, p0, " + re.escape(SELF) + r"->mCurrentSegmentDuration:J$",
            body, "on(ExtPrebaked): the result join (if-lez result; mCurrentSegmentDuration)")
    join, res = j.group(1).split()[-1], j.group(2)
    if j.start() < m.end():
        die("on(ExtPrebaked): the result join is above the mapping block")
    lock = one(r"^[ \t]*monitor-enter (v\d+)$", body, "on(ExtPrebaked) monitor-enter").group(1)
    trace = one(r"^[ \t]*const-wide/32 (v\d+), 0x800000$", body, "on(ExtPrebaked) trace tag").group(1)
    rng = one(r"^[ \t]*invoke-interface/range \{(v\d+) \.\. (v\d+)\}, Lcom/android/server/vibrator/HalNativeHandler;"
              r"->vibrateWithCallback\(IJJII\)I$", body, "on(ExtPrebaked) vibrateWithCallback")
    busy = {off, strength, res, lock, trace, f"v{reg(trace) + 1}", "v0"}
    (t, r), w = temps(range_regs(rng.group(1), rng.group(2)), busy, 2)
    for x in (off, strength, res):
        if reg(x) > 15:
            die(f"on(ExtPrebaked): {x} is not a 4-bit register")
    skip = ":oneos_vivo_rich_0"
    ins = (f"{ind}{MARK}: vivo's effect on Samsung's prebaked waveforms (OneOSVivoLinearHaptics)\n"
           f"{ind}invoke-virtual/range {{{seg} .. {seg}}}, {SEG}->getEffectId()I\n"
           f"{ind}move-result {t}\n"
           f"{ind}invoke-static {{{t}, {off}, {strength}}}, {HOOK}->playEffect(III)I\n"
           f"{ind}move-result {t}\n"
           f"{ind}if-lez {t}, {skip}\n"
           f"{ind}move {res}, {t}\n"
           + POST.format(ind=ind, h=t, this="p0", r=r, w=w, w1=f"v{reg(w) + 1}", res=res)
           + f"{ind}goto {join}\n"
           f"{ind}{skip}\n")
    return body[:at] + ins + body[at:]


def patch_he(body):
    """2. on(JJ PatternHe Z): playHe when vivo's RichTap call returned <= 0."""
    m = one(r"^([ \t]*)invoke-interface/range \{(v\d+) \.\. (v\d+)\}, " + re.escape(CB)
            + r"->startHeVibration\(III\[IJJ\)I\n(?:[ \t]*\n)*[ \t]*move-result (v\d+)\n", body,
            "on(PatternHe) startHeVibration")
    ind, res = m.group(1), m.group(4)
    he = one(r"^[ \t]*invoke-virtual/range \{(p\d+) \.\. \1\}, " + re.escape(HE) + r"->getPatternInfo\(\)\[I$",
             body, "on(PatternHe) getPatternInfo").group(1)
    this = one(r"^[ \t]*iget-object (v\d+), (v\d+), " + re.escape(SELF) + r"->mCallbacks:" + re.escape(CB)
               + r"\n(?:[ \t]*\n|[ \t]*\.line \d+\n)*[ \t]*invoke-virtual/range \{" + re.escape(he),
               body, "on(PatternHe) this register").group(2)
    if reg(res) > 15 or reg(this) > 15:
        die(f"on(PatternHe): result {res} / this {this} not 4-bit registers")
    busy = {res, this, "v0"}
    (a, f, p, n), w = temps(range_regs(m.group(2), m.group(3)), busy, 4)
    skip = ":oneos_vivo_he_0"
    ins = (f"{ind}{MARK}: RichTap HE on Samsung's prebaked waveforms when vivo's RichTap HAL played nothing\n"
           f"{ind}if-gtz {res}, {skip}\n"
           f"{ind}invoke-virtual/range {{{he} .. {he}}}, {HE}->getAmplitude()I\n"
           f"{ind}move-result {a}\n"
           f"{ind}invoke-virtual/range {{{he} .. {he}}}, {HE}->getFreq()I\n"
           f"{ind}move-result {f}\n"
           f"{ind}invoke-virtual/range {{{he} .. {he}}}, {HE}->getPatternInfo()[I\n"
           f"{ind}move-result-object {p}\n"
           f"{ind}invoke-static {{{a}, {f}, {p}}}, {HOOK}->playHe(II[I)I\n"
           f"{ind}move-result {n}\n"
           f"{ind}if-lez {n}, {skip}\n"
           f"{ind}move {res}, {n}\n"
           + POST.format(ind=ind, h=a, this=this, r=f, w=w, w1=f"v{reg(w) + 1}", res=res)
           + f"{ind}{skip}\n")
    return body[:m.end()] + ins + body[m.end():]


def patch_start(body, lines, need):
    """3.-5. a few lines at the start of a method."""
    if locals_of(body, "method") < need:
        die(f"method with fewer than {need} locals")
    at = first_insn(body)
    return body[:at] + "    " + MARK + "\n" + "".join("    " + l + "\n" for l in lines) + body[at:]


def main(root, hapdir):
    if not os.path.isdir(root) or not os.path.isfile(os.path.join(hapdir, "OneOSVivoLinearHaptics.smali")):
        sys.exit(__doc__)
    dexes = [d for d in sorted(os.listdir(root))
             if d.startswith("smali") and os.path.isfile(os.path.join(root, d, PKG, CLS + ".smali"))]
    if len(dexes) != 1:
        die(f"{CLS} found in {len(dexes)} dex dirs (1 expected)")
    dex = dexes[0]
    pkgdir = os.path.join(root, dex, PKG)
    path = os.path.join(pkgdir, CLS + ".smali")
    text = open(path).read()
    added = sorted(f for f in os.listdir(hapdir) if f.startswith("OneOSVivoLinearHaptics") and f.endswith(".smali"))
    if MARK in text:
        if not all(os.path.isfile(os.path.join(pkgdir, f)) for f in added):
            die("DefaultHalVibrator wired but OneOSVivoLinearHaptics missing")
        print(dex)
        return
    for d in os.listdir(root):
        if d.startswith("smali") and os.path.exists(os.path.join(root, d, PKG, "OneOSVivoLinearHaptics.smali")):
            die(f"OneOSVivoLinearHaptics already in {d}")

    edits = [
        (M_EXT, patch_ext),
        (M_HE, patch_he),
        (M_OFF, lambda b: patch_start(b, ["invoke-static {}, " + HOOK + "->cancel()V"], 0)),
        (M_MS, lambda b: patch_start(b, ["invoke-static {}, " + HOOK + "->prepareOneShot()V"], 0)),
        (M_PRIM, lambda b: patch_start(b, [
            "invoke-static {}, " + HOOK + "->needsGainReset()Z",
            "move-result v0",
            "if-eqz v0, :oneos_vivo_gain_0",
            "move-object/from16 v0, p0",
            "const/high16 v1, 0x3f800000",
            "invoke-virtual {v0, v1}, " + SELF + "->setAmplitude(F)Z",
            ":oneos_vivo_gain_0"], 2)),
    ]
    for header, fn in edits:
        start, end = method(text, header)
        text = text[:start] + fn(text[start:end]) + text[end:]
    if text.count(MARK) != 5:
        die(f"{text.count(MARK)} hooks written (5 expected)")
    open(path, "w").write(text)
    for f in added:
        shutil.copyfile(os.path.join(hapdir, f), os.path.join(pkgdir, f))
    print(f"vivo_ohaptics_wire: DefaultHalVibrator on(ExtPrebaked)/on(PatternHe)/off/on(ms)/on(primitives) "
          f"through OneOSVivoLinearHaptics ({len(added)} classes in {dex})", file=sys.stderr)
    print(dex)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
