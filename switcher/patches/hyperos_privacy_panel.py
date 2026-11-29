"""HyperOS's whole-screen Privacy Display on Samsung's privacy panel (S26 Ultra).

DisplayPrivacyImpl (miui-services.jar) keeps HyperOS's Privacy Display state: the master switch
(mEnableDisplayPrivacy, accessibility_display_privacy_enabled), whole-screen privacy (mIsGlobalPrivacy,
accessibility_global_privacy_enabled) and the enhanced effect (mIsDeepPrivacy, peep_protection_enhanced_effect).
It sends the panel mode to Xiaomi's displayfeature HAL, which a Galaxy does not have, so the panel never
changed (docs/hyperos-privacy-display.md). Before every return of the methods that change that state
(applyBrightnessParam, switchGlobalPrivacy, onDeepPrivacyChange, onDisplayPrivacyChange), the three fields now
go to OneOSPrivacyPanel.update(ZZZ) (OneOSPrivacyPanel.smali, in the dex with the fewest classes), which writes
Samsung's /sys/class/lcd/panel/screen_mode as One UI's SurfaceFlinger does. A phone without the node is left
as it was (the helper checks).

Every method and field must be found exactly once, or the build stops (fail closed).

Usage: hyperos_privacy_panel.py <smali root dir of miui-services.jar> <helper smali>
Prints the smali_* directories (dex files) it changed.
"""
import os
import re
import shutil
import sys

CLS = "com/android/server/wm/DisplayPrivacyImpl.smali"
D = "Lcom/android/server/wm/DisplayPrivacyImpl;"
FIELDS = ("mEnableDisplayPrivacy", "mIsGlobalPrivacy", "mIsDeepPrivacy")
# lambda$init$0 is the boot-time load of the settings: without it the helper stays "off" until a switch moves,
# and the chosen apps and pages (appVisible) do nothing after every start of the guest.
METHODS = ("applyBrightnessParam()V", "switchGlobalPrivacy()V", "onDeepPrivacyChange()V", "onDisplayPrivacyChange()V",
           "lambda$init$0()V")
MARK = "# OneOS: HyperOS privacy display -> Samsung screen_mode (hyperos_privacy_panel.py)"
CALL = ("{ind}" + MARK + "\n"
        + "".join("{ind}iget-boolean v%d, p0, %s->%s:Z\n" % (i, D, f) for i, f in enumerate(FIELDS))
        + "{ind}invoke-static {{v0, v1, v2}}, Lcom/android/server/wm/OneOSPrivacyPanel;->update(ZZZ)V\n\n")


def fail(msg):
    sys.exit("hyperos_privacy_panel: " + msg)


def main(root, helper):
    hits = [os.path.join(root, d, CLS) for d in sorted(os.listdir(root)) if os.path.isfile(os.path.join(root, d, CLS))]
    if len(hits) != 1:
        fail(f"{CLS} found {len(hits)} times")
    path = hits[0]
    s = open(path).read()
    if MARK in s:
        fail("already patched")
    for f in FIELDS:
        if len(re.findall(r"^\.field [^\n]*\b%s:Z$" % f, s, re.M)) != 1:
            fail(f"field {f}:Z not found exactly once")
    total = 0
    for sig in METHODS:
        pat = re.compile(r"^\.method (?:private|public|protected)[^\n]* %s\n.*?^\.end method\n" % re.escape(sig), re.M | re.S)
        found = pat.findall(s)
        if len(found) != 1:
            fail(f"{sig} found {len(found)} times")
        body = found[0]
        if re.search(r"^\s*(?:move[-a-z/0-9]*|const[-a-z/0-9]*|iget[-a-z]*|sget[-a-z]*|new-instance|check-cast) p0\b", body, re.M):
            fail(f"{sig} reuses p0; the inserted code reads this through it")
        loc = re.search(r"^(\s*)\.locals (\d+)$", body, re.M)
        if not loc:
            fail(f"{sig} has no .locals")
        new = body
        if int(loc.group(2)) < 3:
            new = new.replace(loc.group(0), f"{loc.group(1)}.locals 3", 1)
        new, n = re.subn(r"^(\s*)(return-void)$", lambda m: CALL.format(ind=m.group(1)) + m.group(1) + m.group(2), new, flags=re.M)
        if not n:
            fail(f"{sig} has no return-void")
        s = s.replace(body, new, 1)
        total += n
    # Xiaomi's pixel mask off on Samsung's panel: the type sent to SurfaceFlinger goes through shieldType(I)I.
    pat = re.compile(r"^(\.method private[^\n]* updatePrivacyType\(I\)V\n(?:[^\n]*\n)*?\s*\.locals \d+\n)", re.M)
    if len(pat.findall(s)) != 1:
        fail("updatePrivacyType(I)V not found exactly once")
    s = pat.sub(lambda m: m.group(1) + "\n    " + MARK + "\n"
                "    invoke-static {p1}, Lcom/android/server/wm/OneOSPrivacyPanel;->shieldType(I)I\n\n"
                "    move-result p1\n", s, count=1)
    # Chosen apps and pages: every activity visibility change reports whether a privacy app or page is on
    # the screen (OneOSPrivacyPanel.appVisible), before the method's own early returns.
    pat = re.compile(r"^(\.method public[^\n]* onActivityVisibleChange\(Lcom/android/server/wm/ActivityRecord;\)V\n"
                     r"(?:[^\n]*\n)*?\s*\.locals (\d+)\n)", re.M)
    found = pat.findall(s)
    if len(found) != 1:
        fail("onActivityVisibleChange(ActivityRecord)V not found exactly once")
    if int(found[0][1]) < 7:
        fail("onActivityVisibleChange has fewer than 7 locals")
    if len(re.findall(r"^\.method private[^\n]* isPrivacyPackage\(ILjava/lang/String;\)Z$", s, re.M)) != 1:
        fail("isPrivacyPackage(ILjava/lang/String;)Z not found exactly once")
    AR, TASK = "Lcom/android/server/wm/ActivityRecord;", "Lcom/android/server/wm/Task;"
    hook = f"""
    {MARK}
    invoke-virtual {{p1}}, {AR}->getTask(){TASK}

    move-result-object v0

    if-eqz v0, :oneos_pd_skip

    invoke-virtual {{v0}}, {TASK}->getUserId()I

    move-result v1

    invoke-virtual {{v0}}, {TASK}->getBasePackageName()Ljava/lang/String;

    move-result-object v2

    const/4 v3, 0x0

    if-eqz v2, :oneos_pd_noapp

    invoke-direct {{p0, v1, v2}}, {D}->isPrivacyPackage(ILjava/lang/String;)Z

    move-result v3

    :oneos_pd_noapp
    iget-boolean v4, p1, {AR}->mIsActivityPrivacy:Z

    or-int/2addr v3, v4

    iget-boolean v4, p0, {D}->mEnableDisplayPrivacy:Z

    and-int/2addr v3, v4

    invoke-virtual {{p1}}, {AR}->isVisible()Z

    move-result v4

    invoke-static {{p1}}, Ljava/lang/System;->identityHashCode(Ljava/lang/Object;)I

    move-result v5

    invoke-virtual {{v0}}, {TASK}->inMultiWindowMode()Z

    move-result v6

    invoke-static {{v3, v4, v5, v6}}, Lcom/android/server/wm/OneOSPrivacyPanel;->appVisible(ZZIZ)V

    :oneos_pd_skip
"""
    s = pat.sub(lambda m: m.group(1) + hook, s, count=1)
    open(path, "w").write(s)
    changed = {os.path.relpath(path, root).split(os.sep)[0]}
    dirs = sorted((sum(len(fs) for _, _, fs in os.walk(os.path.join(root, d))), d) for d in os.listdir(root)
                  if (d == "smali" or d.startswith("smali_classes")) and os.path.isdir(os.path.join(root, d)))
    hdir = dirs[0][1]
    dest = os.path.join(root, hdir, "com", "android", "server", "wm")
    os.makedirs(dest, exist_ok=True)
    shutil.copy(helper, os.path.join(dest, "OneOSPrivacyPanel.smali"))
    changed.add(hdir)
    print(f"DisplayPrivacyImpl: {total} return(s) in {len(METHODS)} methods through OneOSPrivacyPanel (helper in {hdir})",
          file=sys.stderr)
    for c in sorted(changed):
        print(c)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
