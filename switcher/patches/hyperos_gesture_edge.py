"""HyperOS's back gesture from the screen edges, on a Galaxy's touch panel.

HyperOS's launcher puts two windows on the screen edges (GestureStubLeft, GestureStubRight; 20 dp, 73 px of 1440
on the S26 Ultra) and takes a back swipe only when its first position is within that distance of the edge.
Samsung's panel reports an edge swipe's first position 66 to 85 px in, so most swipes missed
(OneOSGestureEdge.java). Two changes in services.jar, both through OneOSGestureEdge:

- WindowState.getTouchableRegion(Region)V: the region input dispatch uses for the strips is 30 dp wide
  (widen()), so a touch that begins beyond the launcher's 73 px goes to the strip, not to the app under it.
- SystemGesturesPointerEventListener.onPointerEvent(MotionEvent)V: every pointer event goes to onPointer()
  first, which sends Back for an inward swipe that began in that band. The launcher cannot be made to take
  those itself: it checks the first position against its own width (injected swipes from 30 and 72 px went
  back, from 85 and 100 px did not, also with its windows laid out 30 dp wide).

Each method must be found exactly once in the expected shape, and getWindowTag() and getDisplayInfo() must
exist, or the build stops (fail closed). Only for HyperOS images (make-overlays.sh).

Usage: hyperos_gesture_edge.py <smali root dir of services.jar> <helper smali>
Prints the smali_* directories (dex files) it changed.
"""
import os
import re
import shutil
import sys

CLS = "com/android/server/wm/WindowState.smali"
LISTENER = "com/android/server/wm/SystemGesturesPointerEventListener.smali"
W = "Lcom/android/server/wm/WindowState;"
E = "Lcom/android/server/wm/OneOSGestureEdge;"
MARK = "# OneOS: HyperOS gesture strips widened (hyperos_gesture_edge.py)"
REGION = re.compile(r"^\.method [^\n]*\bgetTouchableRegion\(Landroid/graphics/Region;\)V\n.*?^\.end method\n", re.M | re.S)
POINTER = re.compile(r"^(\.method public[^\n]* onPointerEvent\(Landroid/view/MotionEvent;\)V\n(?:[^\n]*\n)*?\s*\.locals \d+\n)", re.M)
REUSE = r"^\s*(?:move[-a-z/0-9]*|const[-a-z/0-9]*|iget[-a-z]*|sget[-a-z]*|new-instance|check-cast) p[01]\b"


def fail(msg):
    sys.exit("hyperos_gesture_edge: " + msg)


def only(root, rel):
    hits = [os.path.join(root, d, rel) for d in sorted(os.listdir(root)) if os.path.isfile(os.path.join(root, d, rel))]
    if len(hits) != 1:
        fail(f"{rel} found {len(hits)} times")
    return hits[0]


def main(root, helper):
    path = only(root, CLS)
    s = open(path).read()
    if MARK in s:
        fail("already patched")
    for need in ("getWindowTag()Ljava/lang/CharSequence;", "getDisplayInfo()Landroid/view/DisplayInfo;"):
        if len(re.findall(r"^\.method [^\n]*\b" + re.escape(need) + "$", s, re.M)) != 1:
            fail(f"{need} not found exactly once")
    found = REGION.findall(s)
    if len(found) != 1:
        fail(f"getTouchableRegion(Region) found {len(found)} times")
    body = found[0]
    loc = re.search(r"^(\s*)\.locals (\d+)$", body, re.M)
    if not loc:
        fail("getTouchableRegion: no .locals")
    n = int(loc.group(2))
    if n + 2 > 14:
        fail(f"getTouchableRegion: {n} locals, the two added registers would not fit the short forms")
    if re.search(REUSE, body, re.M):
        fail("getTouchableRegion reuses p0 or p1")
    if len(re.findall(r"^\s*return-void$", body, re.M)) != 1:
        fail("getTouchableRegion: not exactly one return-void")
    a, b = f"v{n}", f"v{n + 1}"
    add = (f"    {MARK}\n"
           f"    invoke-virtual {{p0}}, {W}->getWindowTag()Ljava/lang/CharSequence;\n\n"
           f"    move-result-object {a}\n\n"
           f"    invoke-virtual {{p0}}, {W}->getDisplayInfo()Landroid/view/DisplayInfo;\n\n"
           f"    move-result-object {b}\n\n"
           f"    invoke-static {{p1, {a}, {b}}}, {E}->widen("
           f"Landroid/graphics/Region;Ljava/lang/CharSequence;Landroid/view/DisplayInfo;)V\n\n")
    new = body.replace(loc.group(0), f"{loc.group(1)}.locals {n + 2}", 1)
    new = re.sub(r"^(\s*return-void)$", lambda m: add + m.group(1), new, count=1, flags=re.M)
    s = s.replace(body, new, 1)
    open(path, "w").write(s)
    top = os.path.relpath(path, root).split(os.sep)[0]

    lpath = only(root, LISTENER)
    ls = open(lpath).read()
    if MARK in ls:
        fail("listener already patched")
    if len(POINTER.findall(ls)) != 1:
        fail("SystemGesturesPointerEventListener.onPointerEvent(MotionEvent) not found exactly once")
    ls = POINTER.sub(lambda m: m.group(1) + "\n    " + MARK + "\n"
                     + "    invoke-static {p1}, " + E + "->onPointer(Landroid/view/MotionEvent;)V\n", ls, count=1)
    open(lpath, "w").write(ls)
    ltop = os.path.relpath(lpath, root).split(os.sep)[0]

    dest = os.path.join(root, top, "com", "android", "server", "wm")
    shutil.copy(helper, os.path.join(dest, "OneOSGestureEdge.smali"))
    print(f"WindowState and SystemGesturesPointerEventListener through OneOSGestureEdge (helper in {top})", file=sys.stderr)
    for t in sorted({top, ltop}):
        print(t)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
