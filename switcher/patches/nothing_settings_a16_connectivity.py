#!/usr/bin/env python3
"""Nothing OS 5 on One UI 8 (set nothing-a-a16): Nothing's Settings without the Android 17 connectivity calls.

S22 Ultra (Snapdragon) on 0.5.62, report b6b156cbb098bcfc: Settings crashed again and again, in its search index
(CellularFallbackPreferenceController.getAvailabilityStatus): "No static method shouldShowAvoidBadWifiToggle(
Landroid/content/Context;I)Z in class Landroid/net/ConnectivitySettingsManager". On a One UI 8 phone the guest keeps
One UI's Android 16 connectivity module (guest_prepare.sh A17_ON_A16), and NothingSettings.apk is built against the
Android 17 one, as the image's framework jars are (a16_connectivity_compat.py does the same for those).

Each call below is put in a try block for java.lang.LinkageError (NoSuchMethodError), with a handler that does what
a Settings without the member would:
  shouldShowAvoidBadWifiToggle(Context, int) -> false (the "switch to mobile data" row stays hidden)
  getNetworkAvoidBadWifi(Context, int)       -> false
  setNetworkAvoidBadWifi(Context, int, int)  -> nothing
Where One UI's module has the member, the try block costs nothing. Fail-closed: shouldShowAvoidBadWifiToggle must be
found exactly once (the crash); the other two at most once each.

Usage: nothing_settings_a16_connectivity.py <decoded APK dir>   -> prints the smali dirs it changed
"""
import os
import re
import sys

MARK = "# OneOS: nothing_settings_a16_connectivity"
CSM = "Landroid/net/ConnectivitySettingsManager;"
CALLS = [
    # (method with signature, result kind, (min, max) count)
    ("shouldShowAvoidBadWifiToggle(Landroid/content/Context;I)Z", "bool", (1, 1)),
    ("getNetworkAvoidBadWifi(Landroid/content/Context;I)Z", "bool", (0, 1)),
    ("setNetworkAvoidBadWifi(Landroid/content/Context;II)V", "void", (0, 1)),
]
R = r"[vp]\d+"


def wrap(text, sig, kind, n):
    """Wrap each call of sig in text; returns (text, count)."""
    call = re.escape(f"{CSM}->{sig}")
    if kind == "bool":
        pat = re.compile(r"(?P<ind>    )(?P<inv>invoke-static(?:/range)? \{[^}]*\}, " + call + r")\n\n    move-result (?P<res>" + R + r")\n")
    else:
        pat = re.compile(r"(?P<ind>    )(?P<inv>invoke-static(?:/range)? \{[^}]*\}, " + call + r")\n")
    out, count, pos, handlers = [], 0, 0, {}
    for m in pat.finditer(text):
        k = n + count
        lab = f"oneos_nsc_{k}"
        body = f"    {MARK}: {sig.split('(')[0]}\n    :{lab}_start\n    {m.group('inv')}\n"
        if kind == "bool":
            body += f"\n    move-result {m.group('res')}\n"
        body += (f"    :{lab}_end\n    .catch Ljava/lang/LinkageError; {{:{lab}_start .. :{lab}_end}} :{lab}_catch\n"
                 f"    :{lab}_after\n")
        handler = f"\n    :{lab}_catch\n"
        if kind == "bool":
            handler += f"    const/4 {m.group('res')}, 0x0\n"
        handler += f"    goto :{lab}_after\n"
        out.append(text[pos:m.start()])
        out.append(body)
        pos = m.end()
        # The handler goes at the end of the method that holds the call.
        end = text.find("\n.end method", m.end())
        handlers.setdefault(end, []).append(handler)
        count += 1
    out.append(text[pos:])
    text = "".join(out)
    if count:
        # Re-find each method end in the new text, in order, and put its handlers in front of it.
        for _, hs in sorted(handlers.items()):
            first_lab = re.search(r":(oneos_nsc_\d+)_catch", hs[0]).group(1)
            at = text.find(f":{first_lab}_after\n")
            end = text.find("\n.end method", at)
            text = text[:end] + "".join(hs) + text[end:]
    return text, count


def main(root):
    if not os.path.isdir(root):
        sys.exit(__doc__)
    files = []
    for d in sorted(os.listdir(root)):
        if not d.startswith("smali"):
            continue
        for dp, _, fs in os.walk(os.path.join(root, d)):
            for f in fs:
                if f.endswith(".smali"):
                    files.append(os.path.join(dp, f))
    totals = {sig: 0 for sig, _, _ in CALLS}
    changed = {}
    n = 0
    for p in files:
        with open(p) as fh:
            t = fh.read()
        if CSM not in t:
            continue
        if MARK in t:
            sys.exit(f"nothing_settings_a16_connectivity: {p} already patched")
        new = t
        for sig, kind, _ in CALLS:
            if f"{CSM}->{sig}" not in new:
                continue
            new, c = wrap(new, sig, kind, n)
            n += c
            totals[sig] += c
        if new != t:
            changed[p] = new
    for sig, _, (lo, hi) in CALLS:
        if not lo <= totals[sig] <= hi:
            sys.exit(f"nothing_settings_a16_connectivity: {sig} found {totals[sig]} times ({lo}..{hi} expected)")
    dirs = set()
    for p, t in changed.items():
        with open(p, "w") as fh:
            fh.write(t)
        dirs.add(os.path.relpath(p, root).split(os.sep)[0])
    for sig, _, _ in CALLS:
        print(f"nothing_settings_a16_connectivity: {sig.split('(')[0]}: {totals[sig]} call(s) guarded", file=sys.stderr)
    for d in sorted(dirs):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
