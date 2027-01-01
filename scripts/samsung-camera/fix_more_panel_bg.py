"""One UI's camera in a non-Samsung guest: the More (shooting mode chooser) panel's background.

The panel is a rectangular tint View (more_grid_list_view_bg, android:background
@color/more_top_button_background_upper_layer_color, sharp corners) with the
rounded list on top, over a blur. The blur is Samsung's framework
View.semSetBlurInfo (SamsungCamera reaches it by reflection, View.hidden_semSetBlurInfo).
ColorOS's framework has no such method and the OneOS shim for it
(Sem.android_view_ViewGroup__semSetBlurInfo) is a no-op, so the blur is missing
and the bare tint shows as a square-cornered rectangle behind the rounded card.

The camera already has a non-blur path for that panel: when the framework
setting Settings.Global.accessibility_reduce_transparency is on ("Reduce
transparency" in accessibility), the chooser's constructor gives
more_grid_list_view_bg the rounded drawable
more_shooting_mode_list_transparency_background instead. Here the one call
that tests that setting for the More panel is rewritten to take that branch
always. The global setting and the camera's other ~70 callers of the same
helper stay as they are (turning the setting on system-wide changes every
app's transparency).

Found by the setting name it reads ("accessibility_reduce_transparency") and a
string of the chooser class itself ("ShootingModeChooserMenuView"); the
obfuscated class/method names change with each camera version.

Usage: fix_more_panel_bg.py <smali root (the rewritten camera's out/camera/dec_SamsungCamera or a full decompile)>
"""
import os
import re
import sys

SETTING = '"accessibility_reduce_transparency"'
TAG = '"ShootingModeChooserMenuView"'


def smali_files(root):
    for d, _, fs in os.walk(root):
        for f in fs:
            if f.endswith(".smali"):
                yield os.path.join(d, f)


def main():
    root = sys.argv[1]

    # 1. The class that reads the setting: its method (Context)Z is the helper.
    holder = None
    for p in smali_files(root):
        if SETTING in open(p, encoding="utf-8").read():
            holder = p
            break
    if holder is None:
        sys.exit("fix_more_panel_bg: no %s found" % SETTING)
    src = open(holder, encoding="utf-8").read()
    cls = re.search(r"^\.class .*?(L[\w/$]+;)", src, re.M).group(1)
    lines = src.split("\n")
    sig = None
    for i, l in enumerate(lines):
        if SETTING in l:
            for j in range(i, -1, -1):
                if lines[j].startswith(".method"):
                    m = re.search(r" ([^\s(]+)\(Landroid/content/Context;\)Z", lines[j])
                    if m:
                        sig = m.group(1) + "(Landroid/content/Context;)Z"
                    break
            break
    if not sig:
        sys.exit("fix_more_panel_bg: the setting is not read by a (Context)Z method in %s" % holder)
    ref = "%s->%s" % (cls, sig)

    # 2. The More chooser's class is the one that both carries the chooser's tag
    #    and calls that helper.
    callers = []
    for p in smali_files(root):
        t = open(p, encoding="utf-8").read()
        if TAG in t and ref in t:
            callers.append(p)
    if len(callers) != 1:
        sys.exit("fix_more_panel_bg: expected one %s class calling %s, found %d" % (TAG, ref, len(callers)))
    path = callers[0]
    lines = open(path, encoding="utf-8").read().split("\n")

    hits = [i for i, l in enumerate(lines) if l.strip().startswith("invoke-static") and ref in l]
    if len(hits) != 1:
        sys.exit("fix_more_panel_bg: expected one call to %s in %s, found %d" % (ref, path, len(hits)))
    i = hits[0]
    m = re.match(r"\s*invoke-static \{([vp]\d+)\}, " + re.escape(ref) + r"\s*$", lines[i])
    if not m:
        sys.exit("fix_more_panel_bg: unexpected call form in %s: %s" % (path, lines[i]))
    reg = m.group(1)
    k = next(k for k in range(i + 1, len(lines)) if lines[k].strip().startswith("move-result"))
    if lines[k].strip() != "move-result " + reg:
        sys.exit("fix_more_panel_bg: move-result %s not right after the call in %s" % (reg, path))
    lines[i] = "    const/4 %s, 0x1" % reg
    lines[k] = "# oneos: fix_more_panel_bg - the More panel's rounded, non-blur background (no Samsung View.semSetBlurInfo)"

    # 3. That branch's drawables are opaque (#ff707070: the app's high-contrast colour); this
    #    camera's other controls are translucent dark. Tint each background the branch sets to
    #    a translucent black (Drawable.setTint, SRC_IN: the tint replaces the shape's colour).
    #    One new local register holds the colour.
    ms = next(j for j in range(i, -1, -1) if lines[j].startswith(".method"))
    ls = next(j for j in range(ms, len(lines)) if lines[j].strip().startswith(".locals"))
    m = re.match(r"(\s*\.locals\s+)(\d+)\s*$", lines[ls])
    if not m:
        sys.exit("fix_more_panel_bg: .locals in %s is not a plain count" % path)
    n = int(m.group(2))
    lines[ls] = "%s%d" % (m.group(1), n + 1)
    treg = "v%d" % n
    end = next(j for j in range(i + 1, len(lines)) if lines[j].strip().startswith(":cond_0"))
    ins = []
    for j in range(i, end):
        if "invoke-virtual" not in lines[j] or "Landroid/view/View;->setBackground(Landroid/graphics/drawable/Drawable;)V" not in lines[j]:
            continue
        m = re.match(r"\s*invoke-virtual \{([vp]\d+), ([vp]\d+)\}, Landroid/view/View;->setBackground\(Landroid/graphics/drawable/Drawable;\)V\s*$", lines[j])
        if not m:
            sys.exit("fix_more_panel_bg: unexpected setBackground form in %s: %s" % (path, lines[j]))
        view, dw = m.group(1), m.group(2)
        ins.append((j, ["    const %s, 0x66000000" % treg,
                        "    invoke-virtual {%s, %s}, Landroid/graphics/drawable/Drawable;->setTint(I)V" % (dw, treg)]))
    if not ins:
        sys.exit("fix_more_panel_bg: no setBackground in the branch of %s" % path)
    for j, add in reversed(ins):
        lines[j:j] = add
    open(path, "w", encoding="utf-8").write("\n".join(lines))

    print(os.path.relpath(path, root).split(os.sep)[0])
    print("fix_more_panel_bg: %s takes the reduce-transparency branch of %s and tints %d backgrounds to #66000000"
          % (os.path.relpath(path, root), ref, len(ins)), file=sys.stderr)


if __name__ == "__main__":
    main()
