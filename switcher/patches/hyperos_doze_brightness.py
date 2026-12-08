"""Route HyperOS doze brightness through BacklightAdapter and exit DOZE_SUSPEND to apply it.

HyperOS's LocalDisplayAdapter$LocalDisplayDevice$2 (services.jar) breaks AOD
brightness on a Galaxy in three places:
  1. setDisplayBrightness(FF)V checks mLocalDisplayAdapterImpl.isAodNormalbrightness(),
     which reads FeatureParser.getBoolean("is_aod_normal_brightness", false). A
     Galaxy has no Xiaomi device_features file, so it is always false: in DOZE (3)
     and DOZE_SUSPEND (4) HyperOS routes brightness to
     DisplayFeatureManagerServiceStub.updateDozeBrightness (a no-op without
     Xiaomi's displayfeature HAL) and skips BacklightAdapter.setBacklight,
     leaving panel0-backlight/brightness at 0 ("level:0 candela:1CD").
  2. run()V skips switching DOZE_SUSPEND -> DOZE when val$brightnessChanged is
     true ("skip switch doze state! displayId:..."). Samsung's vendor SDM
     (HWPeripheralDRM::SetPanelBrightness) drops non-zero brightness levels while
     the display is suspended (active_ is false in DOZE_SUSPEND), so brightness
     updates after AOD enters DOZE_SUSPEND would be ignored.
  3. run()V returns to DOZE_SUSPEND immediately (~2 ms) after setDisplayBrightness.
     HyperOS SurfaceFlinger queues brightness asynchronously and Samsung SDM writes
     panel brightness via a DRM property flushed on the next DOZE atomic commit,
     so returning to DOZE_SUSPEND immediately cancels SDM's deferred DOZE transition
     before the panel backlight updates.

This patch forces isAodNormalbrightness() to read true in setDisplayBrightness
(keeping const/4 v12, 0x3 and const/4 v13, 0x1 intact so v13 stays defined for
galleryHdrBoost), forces the val$brightnessChanged skip check in run()V to
read false so DOZE_SUSPEND -> DOZE -> setDisplayBrightness -> DOZE_SUSPEND runs on
every AOD brightness change, and sleeps 100 ms in DOZE before restoring DOZE_SUSPEND
when val$brightnessChanged is true so async SF brightness + Force repaint commit.

Usage: hyperos_doze_brightness.py <smali root dir>
Prints the smali_* directory (dex file) it changed; nothing when the image is
not HyperOS (no LocalDisplayAdapterStub.isAodNormalbrightness). Exits non-zero
when the HyperOS hooks are present but not as expected (fail closed).
"""

import os
import re
import sys

TARGET_REL = os.path.join(
    "com", "android", "server", "display", "LocalDisplayAdapter$LocalDisplayDevice$2.smali"
)
IS_AOD_SIG = "Lcom/android/server/display/LocalDisplayAdapterStub;->isAodNormalbrightness()Z"
DOZE_LOG = " : setting doze brightness: "
SKIP_LOG = "skip switch doze state! displayId:"
NO_DOZE_SLEEP_LABEL = ":oneos_no_doze_sleep"
MARKER = "# OneOS: AOD brightness through BacklightAdapter (hyperos_doze_brightness.py)"

RE_IS_AOD = re.compile(
    r"(?P<indent>[ \t]*)invoke-virtual \{(?P<reg>[vp]\d+)\}, "
    r"Lcom/android/server/display/LocalDisplayAdapterStub;->isAodNormalbrightness\(\)Z\n+"
    r"[ \t]*move-result (?P=reg)\n"
)

RE_SKIP_DOZE = re.compile(
    r"(?P<indent>[ \t]*)iget-boolean (?P<reg>[vp]\d+), p0, "
    r"Lcom/android/server/display/LocalDisplayAdapter\$LocalDisplayDevice\$2;->val\$brightnessChanged:Z"
    r"(?P<gap>\n+[ \t]*if-eqz (?P=reg), :cond_\w+\n+"
    r"(?:[ \t]*\.line \d+\n+)?"
    r'[ \t]*const-string [vp]\d+, "LocalDisplayAdapter"\n+'
    r"[ \t]*new-instance [vp]\d+, Ljava/lang/StringBuilder;\n+"
    r"[ \t]*invoke-direct \{[vp]\d+\}, Ljava/lang/StringBuilder;-><init>\(\)V\n+"
    r'[ \t]*const-string/jumbo [vp]\d+, "skip switch doze state! displayId:")'
)

RE_RUN_LOCALS = re.compile(
    r"\.method public run\(\)V\n+[ \t]*\.locals (?P<locals>\d+)\n"
)

RE_FINAL_STATE = re.compile(
    r"(?P<head>(?P<indent>[ \t]*)iget (?P<state_reg>[vp]\d+), p0, "
    r"Lcom/android/server/display/LocalDisplayAdapter\$LocalDisplayDevice\$2;->val\$state:I\n+"
    r"[ \t]*if-eq (?P=state_reg), (?P<cur_reg>[vp]\d+), (?P<done_lbl>:cond_\w+)\n+)"
    r"(?P<tail>(?:[ \t]*\.line \d+\n+)?"
    r"[ \t]*iget (?P<state_reg2>[vp]\d+), p0, "
    r"Lcom/android/server/display/LocalDisplayAdapter\$LocalDisplayDevice\$2;->val\$state:I\n+"
    r"[ \t]*invoke-direct \{p0, (?P=state_reg2)\}, "
    r"Lcom/android/server/display/LocalDisplayAdapter\$LocalDisplayDevice\$2;->setDisplayState\(I\)V\n+"
    r"(?:[ \t]*\.line \d+\n+)?"
    r"[ \t]*(?P=done_lbl)\n+"
    r"[ \t]*return-void\n)"
)


def fail(msg):
    sys.exit("hyperos_doze_brightness: " + msg)


def find_target(root):
    hits = [
        os.path.join(root, d, TARGET_REL)
        for d in sorted(os.listdir(root))
        if d.startswith("smali") and os.path.isfile(os.path.join(root, d, TARGET_REL))
    ]
    if len(hits) > 1:
        fail(f"{TARGET_REL} found {len(hits)} times")
    return hits[0] if hits else None


def check_low_reg(reg, what):
    if not reg.startswith("v") or int(reg[1:]) >= 16:
        fail(f"{what} uses {reg}, expected v0..v15")


def pick_free_low_pair(locals_count, used_regs):
    limit = min(locals_count, 16)
    for i in range(limit - 2, -1, -1):
        lo, hi = f"v{i}", f"v{i + 1}"
        if lo not in used_regs and hi not in used_regs:
            return lo, hi
    fail(f"no consecutive free low-register pair in locals={locals_count} excluding {sorted(used_regs)}")


def patch_text(text):
    if MARKER in text:
        return None
    if IS_AOD_SIG not in text:
        return False

    if DOZE_LOG not in text:
        fail(f"{DOZE_LOG!r} missing despite {IS_AOD_SIG}")
    if SKIP_LOG not in text:
        fail(f"{SKIP_LOG!r} missing despite {IS_AOD_SIG}")
    if NO_DOZE_SLEEP_LABEL in text:
        fail(f"{NO_DOZE_SLEEP_LABEL} already present")

    aod_hits = list(RE_IS_AOD.finditer(text))
    if len(aod_hits) != 1:
        fail(f"isAodNormalbrightness anchor matched {len(aod_hits)} times, expected 1")
    aod_m = aod_hits[0]
    aod_reg = aod_m.group("reg")
    check_low_reg(aod_reg, "isAodNormalbrightness")

    skip_hits = list(RE_SKIP_DOZE.finditer(text))
    if len(skip_hits) != 1:
        fail(f"skip-switch-doze anchor matched {len(skip_hits)} times, expected 1")
    skip_m = skip_hits[0]
    skip_reg = skip_m.group("reg")
    check_low_reg(skip_reg, "val$brightnessChanged")

    locals_hits = list(RE_RUN_LOCALS.finditer(text))
    if len(locals_hits) != 1:
        fail(f"run()V .locals anchor matched {len(locals_hits)} times, expected 1")
    locals_count = int(locals_hits[0].group("locals"))
    if locals_count > 15:
        fail(f"run()V has .locals {locals_count}, expected <= 15 so p0 stays in v0..v15")

    final_hits = list(RE_FINAL_STATE.finditer(text))
    if len(final_hits) != 1:
        fail(f"final state-restore anchor matched {len(final_hits)} times, expected 1")
    final_m = final_hits[0]
    state_reg = final_m.group("state_reg")
    cur_reg = final_m.group("cur_reg")
    check_low_reg(state_reg, "final val$state")
    check_low_reg(cur_reg, "final currentState")
    tmp_lo, tmp_hi = pick_free_low_pair(locals_count, {state_reg, cur_reg})

    aod_repl = f"{aod_m.group('indent')}{MARKER}\n{aod_m.group('indent')}const/4 {aod_reg}, 0x1\n"
    skip_repl = (
        f"{skip_m.group('indent')}# OneOS: exit DOZE_SUSPEND to DOZE before setting brightness (hyperos_doze_brightness.py)\n"
        f"{skip_m.group('indent')}const/4 {skip_reg}, 0x0"
        f"{skip_m.group('gap')}"
    )
    ind = final_m.group("indent")
    dwell_block = (
        f"{ind}# OneOS: let async SF brightness + Force repaint commit in DOZE before DOZE_SUSPEND (hyperos_doze_brightness.py)\n"
        f"{ind}const/4 {tmp_lo}, 0x4\n\n"
        f"{ind}if-ne {state_reg}, {tmp_lo}, {NO_DOZE_SLEEP_LABEL}\n\n"
        f"{ind}const/4 {tmp_lo}, 0x3\n\n"
        f"{ind}if-ne {cur_reg}, {tmp_lo}, {NO_DOZE_SLEEP_LABEL}\n\n"
        f"{ind}iget-boolean {tmp_lo}, p0, Lcom/android/server/display/LocalDisplayAdapter$LocalDisplayDevice$2;->val$brightnessChanged:Z\n\n"
        f"{ind}if-eqz {tmp_lo}, {NO_DOZE_SLEEP_LABEL}\n\n"
        f"{ind}const-wide/16 {tmp_lo}, 0x64\n\n"
        f"{ind}invoke-static {{{tmp_lo}, {tmp_hi}}}, Landroid/os/SystemClock;->sleep(J)V\n\n"
        f"{ind}{NO_DOZE_SLEEP_LABEL}\n"
    )
    final_repl = f"{final_m.group('head')}{dwell_block}{final_m.group('tail')}"

    edits = sorted(
        [
            (aod_m.start(), aod_m.end(), aod_repl),
            (skip_m.start(), skip_m.end(), skip_repl),
            (final_m.start(), final_m.end(), final_repl),
        ],
        key=lambda item: item[0],
        reverse=True,
    )
    for idx in range(len(edits) - 1):
        if edits[idx][0] < edits[idx + 1][1]:
            fail("internal error: overlapping patch anchors")

    out = text
    for start, end, repl in edits:
        out = out[:start] + repl + out[end:]
    return out


def main(root):
    if not os.path.isdir(root):
        fail(f"{root}: not a decoded jar directory")
    path = find_target(root)
    if not path:
        print("hyperos_doze_brightness: no LocalDisplayDevice$2; left alone", file=sys.stderr)
        return
    text = open(path, encoding="utf-8").read()
    patched = patch_text(text)
    if patched is None:
        print("hyperos_doze_brightness: already applied", file=sys.stderr)
        return
    if patched is False:
        print("hyperos_doze_brightness: no isAodNormalbrightness; left alone", file=sys.stderr)
        return
    open(path, "w", encoding="utf-8").write(patched)
    dex_dir = os.path.relpath(path, root).split(os.sep)[0]
    print(
        f"hyperos_doze_brightness: AOD brightness routed through BacklightAdapter via DOZE ({dex_dir})",
        file=sys.stderr,
    )
    print(dex_dir)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage: hyperos_doze_brightness.py <smali root dir>")
    main(sys.argv[1])
