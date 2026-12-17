#!/usr/bin/env python3
"""SchedulingPolicyService.requestPriority: also accept calls from uid 0.

The guest audioserver runs as root (guest_start.sh starts it from the takeover shell), and the stock check only
grants real-time priority to radio, bluetooth, audioserver and cameraserver (1001, 1002, 1041, 1047). Every
AudioFlinger request (FastMixer, FastCapture, the apps' AAudio/AudioTrack callback threads) was refused, so those
threads ran SCHED_OTHER and the speaker broke up whenever the UI was busy (One UI 9.5 beta 3 on the A36, 12-16).
Uid 0 is let through the same way as audioserver's own uid; the checks after it (priority 1..3, the thread belongs
to the calling pid) stay.

usage: guest_sched_policy_root.py <apktool decoded services directory>
"""

import re
import sys
from pathlib import Path

CLASS = Path("com/android/server/os/SchedulingPolicyService.smali")
METHOD = re.compile(r"(?ms)^\.method public (?:final )?requestPriority\(IIIZ\)I\n.*?^\.end method\n")
# The first uid check: getCallingUid, then compared against 0x3e9 (radio) with a branch to the "permitted" label.
UID_CHECK = re.compile(
    r"(    invoke-static \{\}, Landroid/os/Binder;->getCallingUid\(\)I\n(?:\n|    \.line \d+\n)*"
    r"    move-result (?P<reg>[vp]\d+)\n(?:\n|    \.line \d+\n)*)"
    r"(?P<rest>    const/16 (?P<k>[vp]\d+), 0x3e9\n(?:\n|    \.line \d+\n)*"
    r"    if-eq (?P=reg), (?P=k), (?P<label>:\w+)\n)"
)
MARK = "# OneOS: uid 0 (the guest audioserver)"


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__.strip().splitlines()[-1])
    root = Path(sys.argv[1])
    matches = [d / CLASS for d in root.glob("smali*") if (d / CLASS).is_file()]
    if len(matches) != 1:
        raise SystemExit("expected exactly one SchedulingPolicyService class")
    path = matches[0]
    source = path.read_text()
    if MARK in source:
        print(path.relative_to(root).parts[0])
        return
    methods = list(METHOD.finditer(source))
    if len(methods) != 1:
        raise SystemExit("expected exactly one requestPriority(IIIZ)I")
    body = methods[0].group(0)
    found = list(UID_CHECK.finditer(body))
    if not found:
        raise SystemExit("requestPriority: calling-uid check not found")
    m = found[0]
    insert = f"    {MARK}\n    if-eqz {m['reg']}, {m['label']}\n\n"
    new_body = body[:m.start("rest")] + insert + body[m.start("rest"):]
    path.write_text(source[:methods[0].start()] + new_body + source[methods[0].end():])
    print(path.relative_to(root).parts[0])


if __name__ == "__main__":
    main()
