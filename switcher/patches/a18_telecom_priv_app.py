#!/usr/bin/env python3
"""Android 18 Telecom on a One UI 8 phone (set pixel18-a16): the telephonycore apps accepted from /system/priv-app.

S22 Ultra on 0.5.62-p18oneui8test3 (report db979e9840332bcd): system_server died binding TelecomService,
"Resources$NotFoundException: String resource ID #0x0" in TelecomResourceId.getText, after "No telecom resource
package found via intent. Using caller context." and "Unknown package: com.android.server.telecomui". One UI 8 has no
telephonycore module, so guest_prepare.sh puts the image's module apps (TelecomResourcesGoogle, TelecomUiGoogle) on
the guest's /system/priv-app (the 0.5.58 Evolution X fix). Android 18's service-telecom.jar then drops them: it keeps
a resources or UI package only when its sourceDir starts with /apex/com.android.telephonycore/.

Both checks also accept a sourceDir under /system/priv-app/Telecom (where guest_prepare.sh puts them; the queries
still ask the system apps only, MATCH_SYSTEM_ONLY, and the image's TelecomShim answers neither intent):
  TelecomResourceId.lambda$getTelecomContext$0      (removeIf: true drops the package)
  TelecomServiceInitializer.isAppInApex             (the UI package filter)
Fail-closed: each method must have exactly the shape below.

Usage: a18_telecom_priv_app.py <decoded service-telecom.jar dir>   -> prints the smali dirs it changed
"""
import os
import re
import sys

MARK = "# OneOS: a18_telecom_priv_app"
PRIV = "/system/priv-app/Telecom"

RES_OLD = """.method static synthetic lambda$getTelecomContext$0(Landroid/content/pm/ResolveInfo;)Z
    .locals 1

    .line 58
    iget-object p0, p0, Landroid/content/pm/ResolveInfo;->activityInfo:Landroid/content/pm/ActivityInfo;

    iget-object p0, p0, Landroid/content/pm/ActivityInfo;->applicationInfo:Landroid/content/pm/ApplicationInfo;

    iget-object p0, p0, Landroid/content/pm/ApplicationInfo;->sourceDir:Ljava/lang/String;

    const-string v0, "/apex/com.android.telephonycore/"

    invoke-virtual {p0, v0}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result p0

    xor-int/lit8 p0, p0, 0x1

    return p0
.end method"""

RES_NEW = f""".method static synthetic lambda$getTelecomContext$0(Landroid/content/pm/ResolveInfo;)Z
    .locals 1

    .line 58
    iget-object p0, p0, Landroid/content/pm/ResolveInfo;->activityInfo:Landroid/content/pm/ActivityInfo;

    iget-object p0, p0, Landroid/content/pm/ActivityInfo;->applicationInfo:Landroid/content/pm/ApplicationInfo;

    iget-object p0, p0, Landroid/content/pm/ApplicationInfo;->sourceDir:Ljava/lang/String;

    const-string v0, "/apex/com.android.telephonycore/"

    invoke-virtual {{p0, v0}}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v0

    {MARK}: the module's apps on /system/priv-app (no telephonycore module on the phone)
    if-nez v0, :oneos_tel_keep

    const-string v0, "{PRIV}"

    invoke-virtual {{p0, v0}}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v0

    :oneos_tel_keep
    xor-int/lit8 v0, v0, 0x1

    return v0
.end method"""

UI_OLD = """.method private static isAppInApex(Landroid/content/pm/ApplicationInfo;)Z
    .locals 1

    .line 378
    iget-object p0, p0, Landroid/content/pm/ApplicationInfo;->sourceDir:Ljava/lang/String;

    sget-object v0, Landroid/telecom/service/TelecomServiceInitializer;->TELEPHONYCORE_APEX_PATH:Ljava/lang/String;

    invoke-virtual {p0, v0}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result p0

    return p0
.end method"""

UI_NEW = f""".method private static isAppInApex(Landroid/content/pm/ApplicationInfo;)Z
    .locals 1

    .line 378
    iget-object p0, p0, Landroid/content/pm/ApplicationInfo;->sourceDir:Ljava/lang/String;

    sget-object v0, Landroid/telecom/service/TelecomServiceInitializer;->TELEPHONYCORE_APEX_PATH:Ljava/lang/String;

    invoke-virtual {{p0, v0}}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v0

    {MARK}: the module's apps on /system/priv-app (no telephonycore module on the phone)
    if-nez v0, :oneos_tel_in

    const-string v0, "{PRIV}"

    invoke-virtual {{p0, v0}}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v0

    :oneos_tel_in
    return v0
.end method"""

TARGETS = [
    ("com/android/server/telecom/TelecomResourceId.smali", RES_OLD, RES_NEW),
    ("android/telecom/service/TelecomServiceInitializer.smali", UI_OLD, UI_NEW),
]


def find(root, rel):
    hits = [os.path.join(root, d, rel) for d in sorted(os.listdir(root))
            if d.startswith("smali") and os.path.isfile(os.path.join(root, d, rel))]
    if len(hits) != 1:
        sys.exit(f"a18_telecom_priv_app: {rel} found {len(hits)} times (1 expected)")
    return hits[0]


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    out, dirs = {}, set()
    for rel, old, new in TARGETS:
        p = find(root, rel)
        with open(p) as fh:
            t = fh.read()
        if MARK in t:
            sys.exit(f"a18_telecom_priv_app: {p} already patched")
        pat = re.sub(r"\\\.line\\ \d+", r"\\.line \\d+", re.escape(old))
        nt, cnt = re.subn(pat, lambda _m: new, t)
        if cnt != 1:
            sys.exit(f"a18_telecom_priv_app: {rel}: the method is not in the expected shape ({cnt} matches)")
        out[p] = nt
        dirs.add(os.path.relpath(p, root).split(os.sep)[0])
    for p, t in out.items():
        with open(p, "w") as fh:
            fh.write(t)
    print("a18_telecom_priv_app: TelecomResourceId and TelecomServiceInitializer accept " + PRIV + "*", file=sys.stderr)
    for d in sorted(dirs):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
