#!/usr/bin/env python3
"""One UI framework.jar: SemPassStorageManager.getInstance() returns null in Smart Suggestions' Moneta process.

Samsung Keep storage (SemPassStorageManager) is the phone's and out of the guest's reach; Moneta (Now Brief, Now
Nudge) then crash-looped and guest_prepare.sh hid the whole app. With null from getInstance() the app uses its own
app-private storage fallback (as Josh's Fold8-only patch, oneui95_fold8_pdi_framework.py, did for one model and one
app version): every model, every app version, every other process untouched. A36 One UI 9.5 beta 3, 12-16: Now
Brief and Now Nudge in Galaxy AI settings. Sets carrying it say "# oneos-moneta-fallback" in guards.txt, and
guest_prepare.sh then keeps SamsungSmartSuggestions.

usage: oneui_moneta_fallback.py <apktool decoded framework directory>   (prints the smali folder it changed)
"""

import re
import sys
from pathlib import Path

CLASS = Path("com/samsung/android/security/SemPassStorageManager.smali")
ENTRY = re.compile(
    r"(?m)(^\.method public static(?: whitelist)? "
    r"getInstance\(\)Lcom/samsung/android/security/SemPassStorageManager;\n)"
    r"    \.locals [01]\n"
)
MARK = "# OneOS guest: Samsung Keep storage"
FALLBACK = """    .locals 2

    # OneOS guest: Samsung Keep storage is the phone's, out of the guest's reach; Smart Suggestions' Moneta
    # process (Now Brief, Now Nudge) uses its own app-private fallback when getInstance() returns null.
    invoke-static {}, Landroid/app/Application;->getProcessName()Ljava/lang/String;
    move-result-object v0
    const-string v1, "com.samsung.android.smartsuggestions:moneta"
    invoke-virtual {v1, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v0
    if-eqz v0, :oneos_pass_native
    const/4 v0, 0x0
    return-object v0

    :oneos_pass_native
"""


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("usage: oneui_moneta_fallback.py <apktool decoded framework directory>")
    root = Path(sys.argv[1])
    matches = [d / CLASS for d in root.glob("smali*") if (d / CLASS).is_file()]
    if not matches:
        return  # not a One UI framework: nothing to do, nothing printed
    if len(matches) != 1:
        raise SystemExit("expected exactly one SemPassStorageManager class")
    path = matches[0]
    source = path.read_text()
    if MARK in source or "smartsuggestions:moneta" in source:
        return  # already has a Moneta fallback (this one or Josh's Fold8 one)
    updated, count = ENTRY.subn(lambda m: m[1] + FALLBACK, source)
    if count != 1:
        raise SystemExit("unexpected SemPassStorageManager.getInstance shape")
    path.write_text(updated)
    print(path.relative_to(root).parts[0])


if __name__ == "__main__":
    main()
