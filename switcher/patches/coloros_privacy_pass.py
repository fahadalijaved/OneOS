"""ColorOS privacy password (app lock, hidden apps) on phones without OPPO's cryptoeng HAL (0.5.71).

ColorOS keeps the privacy password in a trusted app behind vendor.oplus.hardware.cryptoeng.ICryptoeng. Samsung phones
have none, so CryptoEngManager.cryptoEngCommand returned null, Settings logged "isMethodExecuteSuccess resultSummary
is null" and App lock went back to "set password" after every save (A36 + A34 ColorOS 17, 12-12). This puts
OneOSPrivacyPass (OneOSPrivacyPass.java, built by scripts/build-udfps-smali.sh OneOSPrivacyPass) next to
CryptoEngManager in oplus-framework.jar and makes cryptoEngCommand return OneOSPrivacyPass.command(bytes) where it
returned null: the privacy password commands get answers, every other command still gets null.

Usage: coloros_privacy_pass.py <smali root dir>
Prints the smali_* directories it changed (nothing if the jar already has it).
"""
import filecmp
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = os.path.join("com", "oplus", "hardware", "cryptoeng")
CALL = "invoke-static {p1}, Lcom/oplus/hardware/cryptoeng/OneOSPrivacyPass;->command([B)[B"


def main(root):
    hits = [os.path.join(d, "CryptoEngManager.smali") for d, _, fs in os.walk(root)
            if d.endswith(os.sep + PKG) and "CryptoEngManager.smali" in fs]
    if len(hits) != 1:
        sys.exit(f"coloros_privacy_pass: expected one CryptoEngManager.smali, found {len(hits)}")
    path = hits[0]
    text = open(path).read()
    m = re.search(r"^\.method (?:[a-z]+ )*cryptoEngCommand\(\[B\)\[B\n.*?^\.end method\n", text, re.M | re.S)
    if not m:
        sys.exit("coloros_privacy_pass: no cryptoEngCommand([B)[B")
    body = m.group(0)
    # The helper goes into the jar's last dex: CryptoEngManager's (classes.dex) has 65,507 of 65,535 method
    # references in x9u_in_1105_a16 r11, and the helper's own would overflow it ("Unsigned short value out of range").
    dirs = sorted((d for d in os.listdir(root) if re.fullmatch(r"smali(_classes\d+)?", d)),
                  key=lambda d: int(d[len("smali_classes"):]) if d != "smali" else 1)
    homes = [os.path.join(root, d, PKG, "OneOSPrivacyPass.smali") for d in dirs]
    found = [h for h in homes if os.path.exists(h)]
    helper = found[0] if found else homes[-1]
    src = os.path.join(HERE, "OneOSPrivacyPass.smali")
    changed = []
    if CALL not in body:
        tail = re.compile(r"^    const/4 (v\d+), 0x0\n\n    return-object \1\n(\.end method\n)\Z", re.M)
        if not tail.search(body):
            sys.exit("coloros_privacy_pass: cryptoEngCommand no longer ends in 'return null'")
        new = tail.sub(lambda t: f"    {CALL}\n\n    move-result-object {t.group(1)}\n\n    return-object {t.group(1)}\n"
                       + t.group(2), body)
        text = text[:m.start()] + new + text[m.end():]
        open(path, "w").write(text)
        changed.append(path)
    if not os.path.exists(helper) or not filecmp.cmp(src, helper, shallow=False):
        os.makedirs(os.path.dirname(helper), exist_ok=True)
        shutil.copyfile(src, helper)
        changed.append(helper)
    if not changed:
        print("coloros_privacy_pass: the jar already has it", file=sys.stderr)
        return
    for d in sorted({os.path.relpath(c, root).split(os.sep)[0] for c in changed}):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
