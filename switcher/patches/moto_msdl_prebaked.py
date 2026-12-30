"""Moto SystemUI haptics play the Galaxy vibrator's own effects (Hello UI 17, A36 12-20).

SystemUI's MSDL player (com.google.android.msdl) composes each token from vibrator primitives. A Galaxy's vibrator
HAL has none (supportedPrimitives = []), so MSDLPlayerImpl.playToken plays the token's fallbackEffect: a waveform of
5-10 ms steps (the fingerprint unlock: 5 ms at 0.39, 52 ms off, 10 ms each at 0.04 / 1.0 / 0.08). Samsung's motor
hardly starts in 10 ms (owner: "haptics are still pretty darn weak", "in One UI it's instant"). The Galaxy HAL bakes
CLICK, DOUBLE_CLICK, TICK and HEAVY_CLICK and plays them at the user's intensity, so the fallback branch now plays
those: UNLOCK -> HEAVY_CLICK, FAILURE -> DOUBLE_CLICK, KEYPRESS_STANDARD / DRAG_INDICATOR_DISCRETE -> TICK,
DRAG_INDICATOR_CONTINUOUS keeps its waveform (a texture, not a click), every other token -> CLICK.
createPredefined keeps the framework's fallback for a HAL without the effect. Phones with primitives never take the
fallback branch.

Usage: moto_msdl_prebaked.py <smali root dir>
Prints the smali_* directory (dex file) it changed. Exits with a message and changes nothing unless the branch is
found once in the known shape.
"""
import os
import sys

IMPL = os.path.join("com", "google", "android", "msdl", "domain", "MSDLPlayerImpl.smali")
TOKEN = "Lcom/google/android/msdl/data/model/MSDLToken;"
CLS = "Lcom/google/android/msdl/domain/MSDLPlayerImpl;"
FALLBACK = "    iget-object v0, v0, Lcom/google/android/msdl/data/model/HapticComposition;->fallbackEffect:Landroid/os/VibrationEffect;"
MARK = "    # OneOS: moto_msdl_prebaked: no primitives on a Galaxy: its baked effects, not 10 ms steps"

# token name -> VibrationEffect.EFFECT_* id; None keeps the waveform
MAP = [("UNLOCK", 5), ("FAILURE", 1), ("KEYPRESS_STANDARD", 2), ("DRAG_INDICATOR_DISCRETE", 2),
       ("DRAG_INDICATOR_CONTINUOUS", None)]
DEFAULT = 0


def helper():
    out = [
        "",
        ".method public static oneosPrebaked(" + TOKEN + "Landroid/os/VibrationEffect;)Landroid/os/VibrationEffect;",
        "    .locals 2",
        "",
        "    invoke-virtual {p0}, Ljava/lang/Enum;->name()Ljava/lang/String;",
        "",
        "    move-result-object v0",
    ]
    for n, (name, eff) in enumerate(MAP):
        out += [
            "",
            f'    const-string v1, "{name}"',
            "",
            "    invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z",
            "",
            "    move-result v1",
            "",
            f"    if-eqz v1, :oneos_n{n}",
            "",
        ]
        out += ["    return-object p1"] if eff is None else [f"    const/4 v0, 0x{eff:x}", "", "    goto :oneos_make"]
        out += ["", f"    :oneos_n{n}"]
    out += [
        f"    const/4 v0, 0x{DEFAULT:x}",
        "",
        "    :oneos_make",
        "    invoke-static {v0}, Landroid/os/VibrationEffect;->createPredefined(I)Landroid/os/VibrationEffect;",
        "",
        "    move-result-object v0",
        "",
        "    return-object v0",
        ".end method",
    ]
    return out


def main(root):
    found = [os.path.join(root, d, IMPL) for d in sorted(os.listdir(root))
             if d.startswith("smali") and os.path.isfile(os.path.join(root, d, IMPL))]
    if len(found) != 1:
        sys.exit(f"moto_msdl_prebaked: MSDLPlayerImpl found {len(found)} times")
    path = found[0]
    lines = open(path).read().split("\n")
    if MARK in lines:
        sys.exit("moto_msdl_prebaked: already patched")
    starts = [k for k, l in enumerate(lines) if l.startswith(".method public final playToken(" + TOKEN)]
    if len(starts) != 1:
        sys.exit(f"moto_msdl_prebaked: playToken found {len(starts)} times")
    k = starts[0]
    end = next(j for j in range(k, len(lines)) if lines[j] == ".end method")
    hits = [j for j in range(k, end) if lines[j] == FALLBACK]
    if len(hits) != 1 or "useHapticFallbackForToken" not in "\n".join(lines[k:hits[0]]):
        sys.exit("moto_msdl_prebaked: fallback branch is not the known shape")
    j = hits[0]
    lines[j + 1:j + 1] = [
        "",
        MARK,
        f"    invoke-static {{p1, v0}}, {CLS}->oneosPrebaked({TOKEN}Landroid/os/VibrationEffect;)Landroid/os/VibrationEffect;",
        "",
        "    move-result-object v0",
    ]
    lines += helper()
    open(path, "w").write("\n".join(lines) + "\n")
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
