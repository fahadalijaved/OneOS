"""A guest's "Restart SystemUI" restarts SystemUI only, not the whole framework (0.5.56).

StatusBarManagerService.restart() (IStatusBarService.restart, what Evolution X's "Restart SystemUI" after an emoji,
font or icon change calls, and `cmd statusbar restart`) posts ActivityManagerInternal.restart(): the framework shuts
down and system_server restarts. A guest's framework cannot restart in place: the session ended, the phone came back
to One UI, and One UI's apps then failed until the phone rebooted (owner, A36 Evolution X, 2026-11-29: "restart
systemUI when changing OS emojis in EvoX caused reboot to OneUI and after sometime apps started failing").

The posted lambda (the StatusBarManagerService method whose body is mActivityManagerInternal.restart()) now kills the
com.android.systemui process instead (ActivityManagerInternal.killProcess with the package's uid from
PackageManagerInternal); SystemUI is persistent, so the activity manager starts it again at once and it reads the new
emoji/font/icon setting. A jar that already has this is left as it is.

Usage: guest_sysui_restart.py <smali root dir>
Prints the smali_* directory it changed.
"""
import os
import sys

REL = os.path.join("com", "android", "server", "statusbar", "StatusBarManagerService.smali")
AMI = "Landroid/app/ActivityManagerInternal;"
SBMS = "Lcom/android/server/statusbar/StatusBarManagerService;"
MARK = "OneOS: SystemUI only"

BODY = [
    "    .locals 5",
    "",
    f"    # {MARK}: a guest's framework cannot restart in place (patches/guest_sysui_restart.py).",
    "    const-class v0, Landroid/content/pm/PackageManagerInternal;",
    "",
    "    invoke-static {v0}, Lcom/android/server/LocalServices;->getService(Ljava/lang/Class;)Ljava/lang/Object;",
    "",
    "    move-result-object v0",
    "",
    "    check-cast v0, Landroid/content/pm/PackageManagerInternal;",
    "",
    '    const-string v1, "com.android.systemui"',
    "",
    "    const-wide/16 v2, 0x0",
    "",
    "    const/4 v4, 0x0",
    "",
    "    invoke-virtual {v0, v1, v2, v3, v4}, Landroid/content/pm/PackageManagerInternal;->getPackageUid(Ljava/lang/String;JI)I",
    "",
    "    move-result v0",
    "",
    "    if-ltz v0, :oneos_sysui_none",
    "",
    f"    iget-object v2, p0, {SBMS}->mActivityManagerInternal:{AMI}",
    "",
    '    const-string v3, "OneOS: restart SystemUI"',
    "",
    f"    invoke-virtual {{v2, v1, v0, v3}}, {AMI}->killProcess(Ljava/lang/String;ILjava/lang/String;)V",
    "",
    "    :oneos_sysui_none",
    "    return-void",
]


def main(root):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs if os.path.join(d, f).endswith(os.sep + REL)]
    if len(hits) != 1:
        sys.exit(f"guest_sysui_restart: expected one StatusBarManagerService.smali, found {len(hits)}")
    path = hits[0]
    lines = open(path, encoding="utf-8").read().split("\n")
    if any(MARK in l for l in lines):
        print("guest_sysui_restart: already in this jar", file=sys.stderr)
        return
    # The synthetic method whose only call is ActivityManagerInternal.restart().
    found = []
    for i, l in enumerate(lines):
        if l.startswith(".method") and "lambda$restart$" in l and l.rstrip().endswith("()V"):
            end = next(k for k in range(i, len(lines)) if lines[k] == ".end method")
            calls = [k for k in range(i, end) if lines[k].strip().startswith("invoke")]
            if len(calls) == 1 and f"{AMI}->restart()V" in lines[calls[0]]:
                found.append((i, end))
    if len(found) != 1:
        sys.exit(f"guest_sysui_restart: restart lambda found {len(found)} times, expected once")
    i, end = found[0]
    if f"{SBMS}->mActivityManagerInternal:{AMI}" not in "\n".join(lines):
        sys.exit("guest_sysui_restart: no mActivityManagerInternal field")
    lines[i + 1:end] = BODY
    open(path, "w", encoding="utf-8").write("\n".join(lines))
    print("guest_sysui_restart: Restart SystemUI kills and respawns SystemUI only", file=sys.stderr)
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    main(sys.argv[1])
