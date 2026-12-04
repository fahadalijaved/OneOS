#!/usr/bin/env python3
"""One UI 9.5 One UI 8 set r11: BluetoothManagerService asks for Samsung's ISehBluetooth HAL without waiting.

BluetoothManagerService.getSecBTAIDLServiceMockable gets
vendor.samsung.hardware.bluetooth.ISehBluetooth/default with ServiceManager.waitForService, which has no
time limit. A phone without that HAL (the Galaxy A06 on One UI 8, board R1545) never serves it, so the
call never returned: system_server logged "Waited one second" for it 710 times, init refused its lazy
start 2139 times, every other Bluetooth binder call blocked behind it, and 12 minutes in the watchdog
killed system_server ("Blocked in monitor ...BinderThreadMonitor ... for 88s").

The call becomes ServiceManager.checkService (same signature; it neither waits nor starts a lazy
service). The method already handles a null binder: it logs "getService failed" and returns null.
Where the HAL is registered, checkService returns it as before. guest_prepare.sh binds the patched jar
only when the host has no such service (ONEOS_GUEST_SEHBT_NOWAIT). Fail-closed: the call must be found
exactly once in that method.

    oneui_sehbt_nowait.py <service-bluetooth smali dir>   -> prints the smali dir it changed
"""
import os
import re
import sys

CLS = os.path.join("com", "android", "server", "bluetooth", "BluetoothManagerService.smali")
INSTANCE = "vendor.samsung.hardware.bluetooth.ISehBluetooth/default"
WAIT = "Landroid/os/ServiceManager;->waitForService(Ljava/lang/String;)Landroid/os/IBinder;"
CHECK = "Landroid/os/ServiceManager;->checkService(Ljava/lang/String;)Landroid/os/IBinder;"
MARK = "    # OneOS: no waiting for a missing ISehBluetooth HAL (oneui_sehbt_nowait.py)\n"
METHOD = re.compile(
    r"^\.method protected (?:\w+ )*getSecBTAIDLServiceMockable\(\)Lvendor/samsung/hardware/bluetooth/ISehBluetooth;\n"
    r".*?^\.end method$",
    re.M | re.S,
)


def die(message):
    sys.exit(f"oneui_sehbt_nowait: {message}")


def main():
    if len(sys.argv) != 2 or not os.path.isdir(sys.argv[1]):
        die("usage: oneui_sehbt_nowait.py <service-bluetooth smali dir>")
    root = sys.argv[1]
    hits = [d for d in sorted(os.listdir(root))
            if d.startswith("smali") and os.path.isfile(os.path.join(root, d, CLS))]
    if len(hits) != 1:
        die(f"{CLS} found in {hits} (one expected)")
    path = os.path.join(root, hits[0], CLS)
    with open(path, encoding="utf-8") as source:
        text = source.read()
    found = list(METHOD.finditer(text))
    if len(found) != 1:
        die(f"getSecBTAIDLServiceMockable found {len(found)} times (one expected)")
    m = found[0]
    body = m.group(0)
    if MARK in body:
        print("oneui_sehbt_nowait: already patched", file=sys.stderr)
        return
    call = re.compile(
        r"^(    const-string (v\d+), \"" + re.escape(INSTANCE) + r"\"\n\n)"
        r"    invoke-static \{\2\}, " + re.escape(WAIT) + r"\n\n"
        r"    move-result-object \2\n\n"
        r"    if-nez \2, :cond_\d+\n",
        re.M,
    )
    calls = list(call.finditer(body))
    if len(calls) != 1 or body.count(WAIT) != 1:
        die(f"the null-checked waitForService({INSTANCE}) call found {len(calls)} times (one expected)")
    c = calls[0]
    reg = c.group(2)
    new = MARK + c.group(1) + f"    invoke-static {{{reg}}}, {CHECK}\n"
    old = c.group(1) + f"    invoke-static {{{reg}}}, {WAIT}\n"
    body = body[:c.start()] + body[c.start():].replace(old, new, 1)
    text = text[:m.start()] + body + text[m.end():]
    with open(path, "w", encoding="utf-8", newline="") as output:
        output.write(text)
    print(hits[0])


if __name__ == "__main__":
    main()
