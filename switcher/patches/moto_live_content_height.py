#!/usr/bin/env python3
"""Moto Live Content (status bar pill, e.g. screen recording) height on cutout/foldable panels.

In Motorola Hello UI 17's SystemUI, LiveContentHeadlineViewModel computes the status-bar Live
Content pill height as:
    min(SystemBarUtils.getStatusBarHeight(res, null) - 2 * vPad - statusBarPaddingTop, maxHeight)

Passing a null DisplayCutout ignores the panel's cutout inset: on foldables whose sw600dp overlay
sets status_bar_height_portrait=24dp (63 px at 420 dpi) while the cutout makes the actual status
bar 135 px tall (Galaxy Z Fold8 Ultra), `63 - 16 - 30 = 17 px` (~6 dp), collapsing the screen
recording / Live Content capsule at the top center into an unusable thin black line.

Replacing `SystemBarUtils.getStatusBarHeight(res, null)` with
`SystemBarUtils.getStatusBarHeight(context)` includes the active display cutout (135 px ->
`135 - 16 - 30 = 89 px` = 33 dp, centered cleanly inside the 135 px status bar).

Usage: moto_live_content_height.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import sys

VM_CLS = "Lcom/motorola/systemui/notification/livecontent/ui/viewmodel/LiveContentHeadlineViewModel;"
OLD_CALL = "Lcom/android/internal/policy/SystemBarUtils;->getStatusBarHeight(Landroid/content/res/Resources;Landroid/view/DisplayCutout;)I"
NEW_CALL = "Lcom/android/internal/policy/SystemBarUtils;->getStatusBarHeight(Landroid/content/Context;)I"
MARK = "# OneOS: moto_live_content_height"
SUBDIR = os.path.join("com", "motorola", "systemui", "notification", "livecontent", "ui", "viewmodel")


def find_target(root):
    hits = []
    for d in sorted(os.listdir(root)):
        if not d.startswith("smali"):
            continue
        base = os.path.join(root, d, SUBDIR)
        if not os.path.isdir(base):
            continue
        for f in sorted(os.listdir(base)):
            if not f.startswith("LiveContentHeadlineViewModel") or not f.endswith(".smali"):
                continue
            p = os.path.join(base, f)
            txt = open(p, encoding="utf-8").read()
            if OLD_CALL in txt or MARK in txt:
                hits.append((d, p, txt))
    if len(hits) != 1:
        sys.exit(f"moto_live_content_height: expected 1 LiveContentHeadlineViewModel target, found {len(hits)}")
    return hits[0]


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    smali_dir, path, text = find_target(root)
    if MARK in text:
        sys.exit("moto_live_content_height: already patched")

    # Match the exact sequence within the same basic block (no ':' labels between context load and call):
    #   iget-object <res>, <vm>, LiveContentHeadlineViewModel;->context:Landroid/content/Context;
    #   ...
    #   invoke-static {<res>, <nullreg>}, SystemBarUtils;->getStatusBarHeight(Resources;DisplayCutout;)I
    #   move-result <dst>
    pat = re.compile(
        r"(    iget-object [vp]\d+, ([vp]\d+), " + re.escape(VM_CLS) + r"->context:Landroid/content/Context;\n"
        r"(?:(?!\n    :)[\s\S])*?)"
        r"    invoke-static \{[vp]\d+, [vp]\d+\}, " + re.escape(OLD_CALL) + r"\n\n"
        r"    move-result ([vp]\d+)\n"
    )
    matches = list(pat.finditer(text))
    if len(matches) != 1:
        sys.exit(f"moto_live_content_height: expected 1 getStatusBarHeight(Resources, null) call, found {len(matches)}")
    m = matches[0]
    vm_reg = m.group(2)
    dst_reg = m.group(3)
    if vm_reg == dst_reg:
        sys.exit("moto_live_content_height: unexpected register aliasing")

    repl = (
        m.group(1)
        + f"    {MARK}: pass Context so DisplayCutout is included in status bar height\n"
        + f"    iget-object {dst_reg}, {vm_reg}, {VM_CLS}->context:Landroid/content/Context;\n\n"
        + f"    invoke-static {{{dst_reg}}}, {NEW_CALL}\n\n"
        + f"    move-result {dst_reg}\n"
    )
    text = text[: m.start()] + repl + text[m.end() :]
    open(path, "w", encoding="utf-8", newline="\n").write(text)
    print(
        f"moto_live_content_height: {os.path.basename(path)} uses SystemBarUtils.getStatusBarHeight(Context)",
        file=sys.stderr,
    )
    print(smali_dir)


if __name__ == "__main__":
    main(*sys.argv[1:2] or [""])
