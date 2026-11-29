"""One UI's camera in a guest: a One UI version newer than the camera's own table.

The camera maps ro.build.version.oneui (a guest shares the phone's properties) to its OneUiVersion
enum at start, by an exact match, and throws for a code the enum has no entry for. The staged camera
is built from one One UI (17.0.00.43, One UI 9.0: the enum ends at V9_0, 90000) and runs on whatever
One UI the phone has since been updated to: on One UI 9.5 every start died in
CameraApplication.onCreate, "IllegalArgumentException: get : argument is invalid - 90500" (e5.m.a
from e5.f.a1; Galaxy S26 Ultra, HyperOS guest, samcam_bar.tar). One UI's own 9.5 camera has V9_5.

The enum's lookup (the static method with that message; the names are R8's and differ in every
camera) is rewritten: an exact match as before, otherwise the newest entry below the code (90500 gives
V9_0, as the Tab S9 FE host camera's shim does, switcher/overlays/tab_s9_fe_cam_compat), and the same
exception only when no entry is below it (-1, 0: no One UI at all).

Usage: fix_oneui_version.py <smali root of the decoded camera APK>
Prints the smali_* directories (dex files) it changed, one per line; the summary goes to stderr.
"""
import os
import re
import sys

MSG = "get : argument is invalid - "
# R8 keeps the field's name in every camera seen (e5.m here, c5.m in the Tab S9 FE's); other enums
# (resolutions, ratios) throw the same message and are left alone.
FIELD = "mOneUiVersionCode"
HEAD = re.compile(r"^\.method public static (\w+)\(I\)(L[^;]+;)\s*$")
IGET = re.compile(r"^\s*iget \w+, \w+, (L[^;]+;)->(\w+):I\s*$")
VALUES = re.compile(r"^\s*invoke-static \{\}, (L[^;]+;)->(\w+)\(\)\[(L[^;]+;)\s*$")

BODY = """.method public static {name}(I){cls}
    .locals 8

    invoke-static {{}}, {cls}->{values}()[{cls}

    move-result-object v0

    array-length v1, v0

    const/4 v2, 0x0

    const/4 v5, 0x0

    const/4 v6, -0x1

    const/high16 v7, -0x80000000

    if-eq p0, v6, :oneos_none

    :oneos_loop
    if-ge v2, v1, :oneos_done

    aget-object v3, v0, v2

    iget v4, v3, {cls}->{field}:I

    if-ne v4, p0, :oneos_below

    return-object v3

    :oneos_below
    if-eq v4, v6, :oneos_next

    if-gt v4, p0, :oneos_next

    if-le v4, v7, :oneos_next

    move-object v5, v3

    move v7, v4

    :oneos_next
    add-int/lit8 v2, v2, 0x1

    goto :oneos_loop

    :oneos_done
    if-eqz v5, :oneos_none

    return-object v5

    :oneos_none
    new-instance v0, Ljava/lang/IllegalArgumentException;

    invoke-static {{p0}}, Ljava/lang/String;->valueOf(I)Ljava/lang/String;

    move-result-object v1

    const-string v2, "{msg}"

    invoke-virtual {{v2, v1}}, Ljava/lang/String;->concat(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v1

    invoke-direct {{v0, v1}}, Ljava/lang/IllegalArgumentException;-><init>(Ljava/lang/String;)V

    throw v0
.end method"""


def patch(text):
    """The file's text with the lookup rewritten, or None when it has none (or is already ours)."""
    lines = text.split("\n")
    i = 0
    while i < len(lines):
        m = HEAD.match(lines[i])
        if not m:
            i += 1
            continue
        end = next(j for j in range(i, len(lines)) if lines[j].strip() == ".end method")
        body = lines[i:end + 1]
        if any('"' + MSG + '"' in l for l in body) and not any(":oneos_loop" in l for l in body):
            name, cls = m.group(1), m.group(2)
            fields = [g.group(2) for g in map(IGET.match, body) if g and g.group(1) == cls]
            values = [g.group(2) for g in map(VALUES.match, body) if g and g.group(1) == cls and g.group(3) == cls]
            if set(fields) == {FIELD} and len(set(values)) == 1:
                new = BODY.format(name=name, cls=cls, values=values[0], field=fields[0], msg=MSG).split("\n")
                return "\n".join(lines[:i] + new + lines[end + 1:]), "%s->%s(I) by %s" % (cls, name, fields[0])
        i = end + 1
    return None


def main():
    root = sys.argv[1]
    done = []
    for d, _, fs in os.walk(root):
        for f in fs:
            if not f.endswith(".smali"):
                continue
            p = os.path.join(d, f)
            text = open(p, encoding="utf-8").read()
            if MSG not in text or ".super Ljava/lang/Enum;" not in text or FIELD + ":I" not in text:
                continue
            r = patch(text)
            if r:
                open(p, "w", encoding="utf-8").write(r[0])
                done.append((os.path.relpath(p, root).split(os.sep)[0], r[1]))
    if not done:
        sys.exit("no OneUiVersion lookup (\"%s\") found" % MSG)
    for x in sorted({d for d, _ in done}):
        print(x)
    print("One UI version: %s takes the newest entry below an unknown code" % ", ".join(w for _, w in done), file=sys.stderr)


if __name__ == "__main__":
    main()
