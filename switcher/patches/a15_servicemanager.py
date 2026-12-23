#!/usr/bin/env python3
"""Patch Android 15 QPR1+/16/17 framework.jar IServiceManager proxy for Android 15 QPR0 (AP3A) hosts.

One UI 7 (AP3A) servicemanager implements the pre-getService2 wire layout:
  1=getService, 2=checkService, 3=addService, 4=listServices, ..., 14=getServiceDebugInfo.
Newer Android guests insert getService2/checkService2 at slots 2/4 and route ServiceManager
calls through checkService2/getService2, which return Service unions instead of IBinder.

This patcher updates android/os/IServiceManager$Stub.smali and $Stub$Proxy.smali so:
  1. All 14 AP3A transaction codes match One UI 7's servicemanager (works whether or not
     IServiceManager.aidl was patched in frameworks/native).
  2. getService2(String) and checkService2(String) delegate to getService(String)/checkService(String)
     and wrap the returned IBinder in Service.serviceWithMetadata(ServiceWithMetadata).

Usage: a15_servicemanager.py <decoded framework.jar dir>
"""
import glob
import os
import re
import sys

AP3A_SLOTS = {
    "getService": 1,
    "checkService": 2,
    "addService": 3,
    "listServices": 4,
    "registerForNotifications": 5,
    "unregisterForNotifications": 6,
    "isDeclared": 7,
    "getDeclaredInstances": 8,
    "updatableViaApex": 9,
    "getUpdatableNames": 10,
    "getConnectionInfo": 11,
    "registerClientCallback": 12,
    "tryUnregisterService": 13,
    "getServiceDebugInfo": 14,
}


def find_smali(root, rel):
    hits = sorted(glob.glob(os.path.join(root, "smali*", rel)))
    if not hits:
        sys.exit(f"a15_servicemanager: {rel} not found under {root}")
    return hits[0]


def dex_dir(root, path):
    return os.path.relpath(path, root).split(os.sep)[0]


def make_wrapper_method(name, target):
    return (
        f".method public blacklist {name}(Ljava/lang/String;)Landroid/os/Service;\n"
        f"    .locals 2\n"
        f"    .annotation system Ldalvik/annotation/Throws;\n"
        f"        value = {{\n"
        f"            Landroid/os/RemoteException;\n"
        f"        }}\n"
        f"    .end annotation\n"
        f"\n"
        f"    new-instance v0, Landroid/os/ServiceWithMetadata;\n"
        f"\n"
        f"    invoke-direct {{v0}}, Landroid/os/ServiceWithMetadata;-><init>()V\n"
        f"\n"
        f"    invoke-virtual {{p0, p1}}, Landroid/os/IServiceManager$Stub$Proxy;->{target}(Ljava/lang/String;)Landroid/os/IBinder;\n"
        f"\n"
        f"    move-result-object v1\n"
        f"\n"
        f"    iput-object v1, v0, Landroid/os/ServiceWithMetadata;->service:Landroid/os/IBinder;\n"
        f"\n"
        f"    const/4 v1, 0x0\n"
        f"\n"
        f"    iput-boolean v1, v0, Landroid/os/ServiceWithMetadata;->isLazyService:Z\n"
        f"\n"
        f"    invoke-static {{v0}}, Landroid/os/Service;->serviceWithMetadata(Landroid/os/ServiceWithMetadata;)Landroid/os/Service;\n"
        f"\n"
        f"    move-result-object v0\n"
        f"\n"
        f"    return-object v0\n"
        f".end method"
    )


def patch_stub_fields(text):
    changed = 0
    for name, code in AP3A_SLOTS.items():
        pat = re.compile(rf"^(\.field[^\n]*\bTRANSACTION_{name}:I = )0x[0-9a-fA-F]+$", re.M)
        new_val = f"0x{code:x}"

        def _rep(m):
            nonlocal changed
            if m.group(0) != m.group(1) + new_val:
                changed += 1
            return m.group(1) + new_val

        text = pat.sub(_rep, text)
    return text, changed


def patch_proxy_method_slot(text, name, code):
    m = re.search(rf"^\.method[^\n]*\b{name}\([^\n]*\n.*?^\.end method$", text, re.M | re.S)
    if not m:
        return text, False
    body = m.group(0)
    # Match the const loading the transaction code (2nd register arg to IBinder.transact).
    tpat = re.compile(
        r"(const(?:/4|/16)?\s+([vp]\d+),\s+)0x[0-9a-fA-F]+"
        r"(\s*\n(?:\s*\n|\s*\.line\s+\d+\s*\n|\s*const(?:/4|/16)?\s+[vp]\d+,\s+0x[0-9a-fA-F]+\s*\n)*"
        r"\s*invoke-interface(?:/range)?\s*\{[vp]\d+,\s*\2,\s*[vp]\d+,\s*[vp]\d+,\s*[vp]\d+\},\s*Landroid/os/IBinder;->transact\(ILandroid/os/Parcel;Landroid/os/Parcel;I\)Z)"
    )
    tm = tpat.search(body)
    if not tm:
        return text, False
    ins = "const/4" if code <= 7 else "const/16"
    repl = f"{ins} {tm.group(2)}, 0x{code:x}{tm.group(3)}"
    if tm.group(0) == repl:
        return text, False
    new_body = body[:tm.start()] + repl + body[tm.end():]
    return text[:m.start()] + new_body + text[m.end():], True


def patch_proxy_service2(text):
    changed = 0
    for name, target in (("getService2", "getService"), ("checkService2", "checkService")):
        pat = re.compile(
            rf"^\.method[^\n]*\b{name}\(Ljava/lang/String;\)Landroid/os/Service;\n.*?^\.end method$",
            re.M | re.S,
        )
        m = pat.search(text)
        if not m:
            sys.exit(f"a15_servicemanager: {name}(String)Service not found in IServiceManager$Stub$Proxy")
        body = m.group(0)
        if f"IServiceManager$Stub$Proxy;->{target}(Ljava/lang/String;)Landroid/os/IBinder;" in body:
            continue
        new_method = make_wrapper_method(name, target)
        text = text[:m.start()] + new_method + text[m.end():]
        changed += 1
    return text, changed


def main(root):
    stub_path = find_smali(root, "android/os/IServiceManager$Stub.smali")
    proxy_path = find_smali(root, "android/os/IServiceManager$Stub$Proxy.smali")
    changed_dirs = set()

    stub_txt = open(stub_path, encoding="utf-8").read()
    new_stub, stub_changes = patch_stub_fields(stub_txt)
    if stub_changes:
        open(stub_path, "w", encoding="utf-8").write(new_stub)
        changed_dirs.add(dex_dir(root, stub_path))

    proxy_txt = open(proxy_path, encoding="utf-8").read()
    slot_changes = 0
    for name, code in AP3A_SLOTS.items():
        proxy_txt, ch = patch_proxy_method_slot(proxy_txt, name, code)
        if ch:
            slot_changes += 1
    proxy_txt, s2_changes = patch_proxy_service2(proxy_txt)
    if slot_changes or s2_changes:
        open(proxy_path, "w", encoding="utf-8").write(proxy_txt)
        changed_dirs.add(dex_dir(root, proxy_path))

    print(
        f"a15_servicemanager: stub_slots={stub_changes} proxy_slots={slot_changes} service2_wrapped={s2_changes}",
        file=sys.stderr,
    )
    for d in sorted(changed_dirs):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
