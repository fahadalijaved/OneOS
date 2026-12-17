#!/usr/bin/env python3
"""framework.jar: another CSC (sales code and country) for chosen apps only, from the property sys.oneos.csc_spoof.

Google's call service (com.google.android.callcore, One UI 9.5's Scam detection) keeps its own list of supported
phones: model, hardware, ro.csc.country_code and ro.csc.sales_code. A KSA phone's guest (KSA, KSA) fails on the
country ("Device not supported ... country code is KSA") and the Phone app's Scam detection spins with "temporarily
unavailable" (A36, One UI 9.5 beta 3, 12-17). The whole guest can't take another CSC: Samsung Wallet, the stores and
the CSC features follow ro.csc.sales_code. So the value is changed for the listed apps only:

  sys.oneos.csc_spoof = <sales code>,<country code>,<package>[,<package>...]   e.g. INS,India,com.google.android.callcore

ActivityThread.handleBindApplication hands the app's package name to SystemProperties.get(BIND_KEY, package) (the
framework's first dex is full at 65536 method references, so the call reuses one it already has); get passes it to
oneosCscSpoofFor, which keeps the property's fields when the package is listed; SystemProperties.get then answers ro.csc.sales_code and
ro.csc.country_code with them in that process. Unset (the default), every app reads the phone's own values.

usage: guest_csc_spoof.py <apktool decoded framework directory>
"""

import re
import sys
from pathlib import Path

SP = Path("android/os/SystemProperties.smali")
AT = Path("android/app/ActivityThread.smali")
MARK = "# OneOS: CSC spoof"
PROP = "sys.oneos.csc_spoof"
BIND_KEY = "oneos.csc_spoof.bind"

FIELD = ".field private static volatile blacklist oneosCscSpoof:[Ljava/lang/String;\n"

METHODS = f"""
.method public static blacklist oneosCscSpoofFor(Ljava/lang/String;)V
    .locals 4

    {MARK}
    if-eqz p0, :oneos_done

    const-string v0, "{PROP}"

    const-string v1, ""

    invoke-static {{v0, v1}}, Landroid/os/SystemProperties;->native_get(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :oneos_done

    const-string v1, ","

    invoke-virtual {{v0, v1}}, Ljava/lang/String;->split(Ljava/lang/String;)[Ljava/lang/String;

    move-result-object v0

    array-length v1, v0

    const/4 v2, 0x2

    :oneos_loop
    if-ge v2, v1, :oneos_done

    aget-object v3, v0, v2

    invoke-virtual {{p0, v3}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v3

    if-nez v3, :oneos_hit

    add-int/lit8 v2, v2, 0x1

    goto :oneos_loop

    :oneos_hit
    sput-object v0, Landroid/os/SystemProperties;->oneosCscSpoof:[Ljava/lang/String;

    :oneos_done
    return-void
.end method

.method private static blacklist oneosCsc(Ljava/lang/String;)Ljava/lang/String;
    .locals 2

    {MARK}
    sget-object v0, Landroid/os/SystemProperties;->oneosCscSpoof:[Ljava/lang/String;

    if-eqz v0, :oneos_none

    const-string v1, "ro.csc.sales_code"

    invoke-virtual {{v1, p0}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :oneos_country

    const/4 v1, 0x0

    aget-object v0, v0, v1

    return-object v0

    :oneos_country
    const-string v1, "ro.csc.country_code"

    invoke-virtual {{v1, p0}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :oneos_none

    const/4 v1, 0x1

    aget-object v0, v0, v1

    return-object v0

    :oneos_none
    const/4 v0, 0x0

    return-object v0
.end method
"""

GET_BIND = """    {mark} (handleBindApplication's package)
    const-string v0, "{key}"

    if-ne p0, v0, :oneos_csc_get

    invoke-static {{p1}}, Landroid/os/SystemProperties;->oneosCscSpoofFor(Ljava/lang/String;)V

    const-string v0, ""

    return-object v0

    :oneos_csc_get
"""

GET_CALL = """    {mark}
    invoke-static {{p0}}, Landroid/os/SystemProperties;->oneosCsc(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

    if-eqz v0, :oneos_csc_none

    return-object v0

    :oneos_csc_none
"""

BIND_CALL = """    {mark}
    iget-object {b}, {reg}, Landroid/app/ActivityThread$AppBindData;->appInfo:Landroid/content/pm/ApplicationInfo;

    iget-object {b}, {b}, Landroid/content/pm/ApplicationInfo;->packageName:Ljava/lang/String;

    const-string {a}, "{key}"

    invoke-static {{{a}, {b}}}, Landroid/os/SystemProperties;->get(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;

"""


def find(root: Path, rel: Path) -> Path:
    found = [d / rel for d in root.glob("smali*") if (d / rel).is_file()]
    if len(found) != 1:
        raise SystemExit(f"expected exactly one {rel}")
    return found[0]


def patch_get(source: str, sig: str, bind: bool = False) -> str:
    pat = re.compile(r"(?ms)^\.method public static (?:\w+ )*get\(" + re.escape(sig) + r"\)Ljava/lang/String;\n"
                     r"    \.locals (?P<n>\d+)\n.*?^\.end method\n")
    found = list(pat.finditer(source))
    if len(found) != 1:
        raise SystemExit(f"SystemProperties: expected exactly one get({sig})")
    m = found[0]
    body = m.group(0)
    call = re.search(r"(?m)^    invoke-static \{p0[^}]*\}, Landroid/os/SystemProperties;->native_get\(", body)
    if not call:
        raise SystemExit(f"SystemProperties.get({sig}): no native_get call")
    insert = (GET_BIND.format(mark=MARK, key=BIND_KEY) + "\n" if bind else "") + GET_CALL.format(mark=MARK)
    body = body[:call.start()] + insert + "\n" + body[call.start():]
    body = body.replace(f"    .locals {m.group('n')}\n", f"    .locals {max(1, int(m.group('n')))}\n", 1)
    return source[:m.start()] + body + source[m.end():]


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__.strip().splitlines()[-1])
    root = Path(sys.argv[1])
    sp, at = find(root, SP), find(root, AT)
    sps, ats = sp.read_text(), at.read_text()
    dirs = []
    if MARK not in sps:
        if "->native_get(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;" not in sps:
            raise SystemExit("SystemProperties: native_get(String, String) not found")
        sps = patch_get(sps, "Ljava/lang/String;")
        sps = patch_get(sps, "Ljava/lang/String;Ljava/lang/String;", bind=True)
        first = re.search(r"(?m)^\.field ", sps)
        sps = sps[:first.start()] + FIELD + "\n" + sps[first.start():]
        sps = sps.rstrip("\n") + "\n" + METHODS
        sp.write_text(sps)
    dirs.append(sp.relative_to(root).parts[0])
    if MARK not in ats:
        pat = re.compile(r"(?ms)^\.method private (?:\w+ )*handleBindApplication\(Landroid/app/ActivityThread\$AppBindData;\)V\n"
                         r"    \.locals (?P<n>\d+)\n.*?^\.end method\n")
        found = list(pat.finditer(ats))
        if len(found) != 1:
            raise SystemExit("ActivityThread: expected exactly one handleBindApplication(AppBindData)")
        m = found[0]
        body = m.group(0)
        if int(m.group("n")) < 1:
            raise SystemExit("handleBindApplication: no local register")
        n = int(m.group("n"))
        lead = re.match(r"(?s)    \.locals \d+\n(?:\n|    move-object(?:/from16)? v\d+, p\d+\n)*", body[body.index("    .locals"):])
        at_pos = body.index("    .locals") + lead.end()
        used = set(re.findall(r"move-object(?:/from16)? (v\d+), p\d+", lead.group(0)))
        mv = re.search(r"move-object(?:/from16)? (v\d+), p1\n", lead.group(0))
        if mv and int(mv.group(1)[1:]) < 16:
            reg = mv.group(1)
        elif n + 1 < 16:
            reg = "p1"
        else:
            raise SystemExit("handleBindApplication: AppBindData is in no low register")
        free = [f"v{i}" for i in range(min(n, 16)) if f"v{i}" not in used]
        if len(free) < 2:
            raise SystemExit("handleBindApplication: no two free low registers")
        body = body[:at_pos] + "\n" + BIND_CALL.format(mark=MARK, reg=reg, a=free[0], b=free[1], key=BIND_KEY) + body[at_pos:]
        ats = ats[:m.start()] + body + ats[m.end():]
        at.write_text(ats)
    dirs.append(at.relative_to(root).parts[0])
    print(" ".join(sorted(set(dirs))))


if __name__ == "__main__":
    main()
