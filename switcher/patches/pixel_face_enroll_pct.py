"""Face unlock enrolment progress in Google's Settings (SettingsGoogle) on a Galaxy.

Google's face enrolment screen (future/biometrics/faceenroll) shows a ring of
segments filled from the head poses the face HAL reports. Samsung's face HAL
(guest own face, guest_face_own.py) reports no poses, only a remaining count
(100 down to 0) in onEnrollmentProgress, so the ring only showed where the head
was and never filled: "works but nobody knows when it's done" (the owner, A36
Pixel 18, 12-06). Its HAL also stalls at about 30 % and 70 % until the head
turns, and says so with acquired vendor codes 2050 (new angle wanted) and 2051
(same pose still) with no help string, which Google's screen drops.

Three changes, all in faceenroll:

1. EnrollStateController$1.onEnrollmentProgress(remaining) first calls
   EnrollStateController.oneosShowPct: the header (suc_layout_title) reads
   "Scanning your face... N%", N = 100 - remaining, kept in sOneosPct.
2. SegmentedRingController keeps its latest instance in sOneos (end of <init>);
   oneosShowPct calls oneosFill(N), which animates the first ceil(size * N / 100)
   segments to enrolled.
3. EnrollStateController$1.onEnrollmentHelp(code, text) first calls
   oneosShowHint: for 2050/2051 with no text the header reads "Slowly turn your
   head in a circle... N%".

Every OneOS method catches its own errors or touches nothing that can throw, so
the screen keeps Google's behaviour if a view is missing. Tested live on the A36
(Pixel 18 panther DP21 SettingsGoogle) on 12-06, owner: "all perfect now".

Usage: pixel_face_enroll_pct.py <smali root dir>
Prints the smali_* directory (dex file) it changed.
"""
import os
import re
import sys

PKG = "com/google/android/settings/future/biometrics/faceenroll"
ESC = "L%s/EnrollStateController;" % PKG
ESC1 = "L%s/EnrollStateController$1;" % PKG
SRC = "L%s/SegmentedRingController;" % PKG
SEG = "L%s/RingSegment;" % PKG


def find(root, rel):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.sep + rel)]
    if len(hits) != 1:
        sys.exit(f"expected exactly one {rel}, found {len(hits)}; left as it is")
    return hits[0]


def has(lines, pattern):
    return any(re.fullmatch(pattern, l) for l in lines)


def method(lines, header):
    idx = [i for i, l in enumerate(lines) if l == header]
    if len(idx) != 1:
        sys.exit(f"{header} not found once; left as it is")
    return idx[0], lines.index(".end method", idx[0])


def code(lines, start, end):
    """Indices of the instructions in a method (no blanks, .line, labels)."""
    return [i for i in range(start + 1, end)
            if lines[i].strip() and not lines[i].strip().startswith((".line", ":", ".locals", ".param", ".end param"))]


def add_field(lines, field):
    if field in lines:
        sys.exit(f"{field} is already there; left as it is")
    src = [i for i, l in enumerate(lines) if l.startswith(".source ")]
    if len(src) != 1:
        sys.exit("no .source line to put the field after; left as it is")
    lines[src[0] + 1:src[0] + 1] = ["", field]


def patch_esc(path):
    lines = open(path).read().split("\n")
    text = "\n".join(lines)
    if not has(lines, r"\.field private (final )?mContext:Landroid/content/Context;") or ".super Ljava/lang/Object;" not in lines:
        sys.exit("EnrollStateController: no Context mContext; not the build this patch was written for")
    add_field(lines, ".field public static sOneosPct:I")
    if "oneosShowPct" in text:
        sys.exit("EnrollStateController already has oneosShowPct")
    lines += ("""
.method public static oneosSetTitle(%ELjava/lang/String;)V
    .locals 5

    # OneOS: the enrolment header (suc_layout_title), if the screen has one (pixel_face_enroll_pct.py).
    :try_start_0
    iget-object v0, p0, %E->mContext:Landroid/content/Context;
    instance-of v1, v0, Landroid/app/Activity;
    if-eqz v1, :done
    check-cast v0, Landroid/app/Activity;
    invoke-virtual {v0}, Landroid/content/Context;->getResources()Landroid/content/res/Resources;
    move-result-object v1
    const-string v2, "suc_layout_title"
    const-string v3, "id"
    invoke-virtual {v0}, Landroid/content/Context;->getPackageName()Ljava/lang/String;
    move-result-object v4
    invoke-virtual {v1, v2, v3, v4}, Landroid/content/res/Resources;->getIdentifier(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)I
    move-result v1
    if-eqz v1, :done
    invoke-virtual {v0, v1}, Landroid/app/Activity;->findViewById(I)Landroid/view/View;
    move-result-object v0
    instance-of v1, v0, Landroid/widget/TextView;
    if-eqz v1, :done
    check-cast v0, Landroid/widget/TextView;
    invoke-virtual {v0, p1}, Landroid/widget/TextView;->setText(Ljava/lang/CharSequence;)V
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :done
    :done
    return-void
.end method

.method public static oneosShowPct(%EI)V
    .locals 3

    # OneOS: Samsung's HAL counts down from 100; header and ring show 100 - remaining (pixel_face_enroll_pct.py).
    rsub-int/lit8 v1, p1, 0x64
    if-gez v1, :pos
    const/4 v1, 0x0
    :pos
    sput v1, %E->sOneosPct:I
    new-instance v2, Ljava/lang/StringBuilder;
    const-string v0, "Scanning your face\\u2026 "
    invoke-direct {v2, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
    invoke-virtual {v2, v1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;
    const-string v0, "%"
    invoke-virtual {v2, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
    invoke-virtual {v2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
    move-result-object v2
    invoke-static {p0, v2}, %E->oneosSetTitle(%ELjava/lang/String;)V
    invoke-static {v1}, %S->oneosFill(I)V
    return-void
.end method

.method public static oneosShowHint(%EILjava/lang/CharSequence;)V
    .locals 3

    # OneOS: Samsung's "turn your head" codes come with no text (pixel_face_enroll_pct.py).
    if-nez p2, :done
    const/16 v0, 0x802
    if-eq p1, v0, :show
    const/16 v0, 0x803
    if-ne p1, v0, :done
    :show
    new-instance v2, Ljava/lang/StringBuilder;
    const-string v0, "Slowly turn your head in a circle\\u2026 "
    invoke-direct {v2, v0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
    sget v1, %E->sOneosPct:I
    invoke-virtual {v2, v1}, Ljava/lang/StringBuilder;->append(I)Ljava/lang/StringBuilder;
    const-string v0, "%"
    invoke-virtual {v2, v0}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
    invoke-virtual {v2}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
    move-result-object v2
    invoke-static {p0, v2}, %E->oneosSetTitle(%ELjava/lang/String;)V
    :done
    return-void
.end method
""".replace("%E", ESC).replace("%S", SRC)).split("\n")
    open(path, "w").write("\n".join(lines))


def patch_esc1(path):
    lines = open(path).read().split("\n")
    this0 = "    iget-object v0, p0, %s->this$0:%s" % (ESC1, ESC)

    # onEnrollmentProgress(remaining): first thing, before Google's own handling.
    start, end = method(lines, ".method public onEnrollmentProgress(I)V")
    loc = [i for i in range(start + 1, end) if lines[i].startswith("    .locals ")]
    if len(loc) != 1 or int(lines[loc[0]].split()[1]) < 1:
        sys.exit("$1.onEnrollmentProgress(): no .locals >= 1; left as it is")
    if any(lines[i].startswith(("    .param", "    .annotation")) for i in range(loc[0] + 1, end)):
        sys.exit("$1.onEnrollmentProgress() has .param/.annotation after .locals; not the build this patch was written for")
    ins_p = loc[0] + 1

    # onEnrollmentHelp(code, text): before translateHelpMessage, which takes the same v0/p1/p2.
    hs, he = method(lines, ".method public onEnrollmentHelp(ILjava/lang/CharSequence;)V")
    tr = [i for i in range(hs, he) if "->-$$Nest$mtranslateHelpMessage(%s" % ESC in lines[i]]
    if len(tr) != 1 or not lines[tr[0]].startswith("    invoke-static {v0, p1, p2}, "):
        sys.exit("$1.onEnrollmentHelp(): translateHelpMessage(v0, p1, p2) not found once; left as it is")
    prev = [i for i in code(lines, hs, tr[0]) if i < tr[0]]
    if not prev or lines[prev[-1]] != this0:
        sys.exit("$1.onEnrollmentHelp(): translateHelpMessage does not follow this$0 in v0; left as it is")
    # p1/p2 must still be the parameters there: no instruction may write them
    # (the destination is an instruction's first operand).
    for i in code(lines, hs, tr[0]):
        ops = lines[i].split(None, 1)
        if len(ops) == 2 and not ops[0].startswith(("invoke", "if-", "goto", "return", "throw", "iput", "sput", "aput", "check-cast")) \
                and ops[1].split(",")[0].strip() in ("p1", "p2"):
            sys.exit("$1.onEnrollmentHelp(): p1/p2 are written before translateHelpMessage; left as it is")

    # Edit the later method first, so the earlier index stays right.
    hint = ["    # OneOS: Samsung's no-text head-turn codes (pixel_face_enroll_pct.py).",
            "    invoke-static {v0, p1, p2}, %s->oneosShowHint(%sILjava/lang/CharSequence;)V" % (ESC, ESC), ""]
    prog = [
        "",
        "    # OneOS: header and ring from Samsung's remaining count (pixel_face_enroll_pct.py).",
        this0,
        "",
        "    invoke-static {v0, p1}, %s->oneosShowPct(%sI)V" % (ESC, ESC),
    ]
    for at, new in sorted([(tr[0], hint), (ins_p, prog)], reverse=True):
        lines[at:at] = new
    open(path, "w").write("\n".join(lines))


def patch_src(path):
    lines = open(path).read().split("\n")
    if not has(lines, r"\.field private (final )?mRingSegments:Ljava/util/List;"):
        sys.exit("SegmentedRingController: no List mRingSegments; not the build this patch was written for")
    add_field(lines, ".field public static sOneos:%s" % SRC)
    inits = [i for i, l in enumerate(lines) if re.match(r"\.method (public |protected )?constructor <init>\(", l)]
    if len(inits) != 1:
        sys.exit("SegmentedRingController: expected one constructor, found %d; left as it is" % len(inits))
    start, end = inits[0], lines.index(".end method", inits[0])
    rets = [i for i in range(start, end) if lines[i] == "    return-void"]
    if not rets:
        sys.exit("SegmentedRingController.<init>: no return-void; left as it is")
    for r in reversed(rets):
        lines[r:r] = ["    sput-object p0, %s->sOneos:%s" % (SRC, SRC), ""]
    lines += ("""
.method public static oneosFill(I)V
    .locals 5

    # OneOS: the first ceil(size * pct / 100) segments enrolled; Samsung's HAL sends no poses (pixel_face_enroll_pct.py).
    :try_start_0
    sget-object v0, %S->sOneos:%S
    if-eqz v0, :done
    iget-object v0, v0, %S->mRingSegments:Ljava/util/List;
    invoke-interface {v0}, Ljava/util/List;->size()I
    move-result v1
    mul-int v2, v1, p0
    add-int/lit8 v2, v2, 0x63
    div-int/lit8 v2, v2, 0x64
    if-le v2, v1, :ok
    move v2, v1
    :ok
    const/4 v3, 0x0
    :loop
    if-ge v3, v2, :done
    invoke-interface {v0, v3}, Ljava/util/List;->get(I)Ljava/lang/Object;
    move-result-object v4
    check-cast v4, %G
    const/4 p0, 0x1
    invoke-virtual {v4, p0}, %G->animateToEnrolled(I)V
    add-int/lit8 v3, v3, 0x1
    goto :loop
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :done

    :done
    return-void
.end method
""".replace("%S", SRC).replace("%G", SEG)).split("\n")
    open(path, "w").write("\n".join(lines))


def main():
    root = sys.argv[1]
    esc = find(root, os.path.join(*PKG.split("/"), "EnrollStateController.smali"))
    esc1 = find(root, os.path.join(*PKG.split("/"), "EnrollStateController$1.smali"))
    src = find(root, os.path.join(*PKG.split("/"), "SegmentedRingController.smali"))
    seg = find(root, os.path.join(*PKG.split("/"), "RingSegment.smali"))
    if not has(open(seg).read().split("\n"), r"\.method (public |protected )?(final )?animateToEnrolled\(I\)V"):
        sys.exit("RingSegment.animateToEnrolled(int) is not there; left as it is")
    dirs = []
    for p in (esc, esc1, src):
        d = os.path.relpath(p, root).split(os.sep)[0]
        if d not in dirs:
            dirs.append(d)
    patch_esc(esc)
    patch_esc1(esc1)
    patch_src(src)
    print("\n".join(dirs))


if __name__ == "__main__":
    main()
