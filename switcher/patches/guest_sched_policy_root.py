#!/usr/bin/env python3
"""SchedulingPolicyService.requestPriority: also accept calls from uid 0.

The guest audioserver runs as root (guest_start.sh starts it from the takeover shell), and the stock check only
grants real-time priority to radio, bluetooth, audioserver and cameraserver (1001, 1002, 1041, 1047). Every
AudioFlinger request (FastMixer, FastCapture, the apps' AAudio/AudioTrack callback threads) was refused, so those
threads ran SCHED_OTHER and the speaker broke up whenever the UI was busy (One UI 9.5 beta 3 on the A36, 12-16).
Uid 0 is let through the same way as audioserver's own uid; the checks after it (priority 1..3, the thread belongs
to the calling pid) stay.

AOSP-based guests (EvoX, LineageOS, Pixel, ColorOS, HyperOS...) keep the uid list in isPermitted()Z, which
requestPriority calls first; there the same uid 0 branch goes into isPermitted (Kadir A26 EvoX R3873 12-19: Roblox's
FMOD output restarted ~1400 times in 8 min after "registerAudioThread failed", 3 fps).

usage: guest_sched_policy_root.py <apktool decoded services directory>
"""

import re
import sys
from pathlib import Path

CLASS = Path("com/android/server/os/SchedulingPolicyService.smali")
METHOD = re.compile(r"(?ms)^\.method public (?:final )?requestPriority\(IIIZ\)I\n.*?^\.end method\n")
PERMITTED = re.compile(r"(?ms)^\.method (?:private |public )?(?:final )?isPermitted\(\)Z\n.*?^\.end method\n")
# The first uid check: getCallingUid, then compared against 0x3e9 (radio) with a branch to the "permitted" label.
UID_CHECK = re.compile(
    r"(    invoke-static \{\}, Landroid/os/Binder;->getCallingUid\(\)I\n(?:\n|    \.line \d+\n)*"
    r"    move-result (?P<reg>[vp]\d+)\n(?:\n|    \.line \d+\n)*)"
    r"(?P<rest>    const/16 (?P<k>[vp]\d+), 0x3e9\n(?:\n|    \.line \d+\n)*"
    r"    if-eq (?P=reg), (?P=k), (?P<label>:\w+)\n)"
)
# OEM builds (ColorOS/OxygenOS, HyperOS, OriginOS, Nothing OS): isPermitted switches on the uid instead.
SWITCH = re.compile(
    r"    invoke-static \{\}, Landroid/os/Binder;->getCallingUid\(\)I\n(?:\n|    \.line \d+\n)*"
    r"    move-result (?P<reg>[vp]\d+)\n(?:\n|    \.line \d+\n)*"
    r"(?P<sw>    sparse-switch (?P=reg), (?P<data>:\w+)\n)"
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
    method = methods[0]
    found = list(UID_CHECK.finditer(method.group(0)))
    if not found:
        permitted = list(PERMITTED.finditer(source))
        if len(permitted) == 1 and "isPermitted()Z" in method.group(0):
            method = permitted[0]
            found = list(UID_CHECK.finditer(method.group(0)))
    if not found and "isPermitted()Z" in methods[0].group(0):
        permitted = list(PERMITTED.finditer(source))
        sw = list(SWITCH.finditer(permitted[0].group(0))) if len(permitted) == 1 else []
        if sw:
            body = permitted[0].group(0)
            data = re.search(r"(?m)^    " + re.escape(sw[0]["data"]) + r"\n    \.sparse-switch\n((?:        .*\n)+?)    \.end sparse-switch\n", body)
            target = re.search(r"(?m)^        0x3e9 -> (:\w+)$", data.group(1)) if data else None
            if not target or re.search(r"(?m)^        0x0 -> ", data.group(1)):
                raise SystemExit("isPermitted: uid switch without a radio (0x3e9) entry, or 0 already there")
            body = body[:data.start(1)] + f"        0x0 -> {target.group(1)}\n" + body[data.start(1):]
            body = body.replace(sw[0]["sw"], f"    {MARK}\n" + sw[0]["sw"], 1)
            path.write_text(source[:permitted[0].start()] + body + source[permitted[0].end():])
            print(path.relative_to(root).parts[0])
            return
    if not found:
        raise SystemExit("requestPriority: calling-uid check not found (nor in isPermitted)")
    body = method.group(0)
    m = found[0]
    insert = f"    {MARK}\n    if-eqz {m['reg']}, {m['label']}\n\n"
    new_body = body[:m.start("rest")] + insert + body[m.start("rest"):]
    path.write_text(source[:method.start()] + new_body + source[method.end():])
    print(path.relative_to(root).parts[0])


if __name__ == "__main__":
    main()
