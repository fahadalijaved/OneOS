"""Proximity in calls from a Galaxy's touch-panel hover sensor (0.5.57).

A Galaxy without an IR proximity sensor the guest can see (the A36) has only Samsung's "Hover Proximity
Sensor" (com.samsung.sensor.hover_proximity), and an AOSP guest had no proximity in calls at all. That sensor reports 0 for nothing near and 5 for covered, with half-second drops to 0 at
the ear; AOSP's DisplayPowerProximityStateController takes any value under its threshold (1.0) for near, so
every call flashed the screen. OneOSProx (OneOSProx.java) reads that sensor the right way round (near at
level 3) and keeps far for a second before the screen comes back; every other sensor keeps AOSP's own test.

Changes DisplayPowerProximityStateController.loadProximitySensor (no proximity sensor found: the hover sensor,
OneOSProx.fallback), $1.onSensorChanged (the near/far test becomes
OneOSProx.positive(event, threshold)) and handleProximitySensorEvent (the 250 ms far debounce becomes
OneOSProx.negativeDelay()), and adds OneOSProx.smali beside the controller. A jar that already has it is left
as it is.

Usage: guest_prox_hover.py <smali root dir>
Prints the smali_* directories it changed.
"""
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PKG = os.path.join("com", "android", "server", "display")
HELPER = "Lcom/android/server/display/OneOSProx;"


def find(root, name):
    hits = [os.path.join(d, name) for d, _, fs in os.walk(root) if name in fs and d.endswith(os.sep + PKG)]
    if len(hits) != 1:
        sys.exit(f"expected one {name}, found {len(hits)}")
    return hits[0]


def method_span(lines, signature):
    start = next((i for i, l in enumerate(lines) if l.startswith(".method") and signature in l), None)
    if start is None:
        sys.exit(f"no method {signature}")
    end = next(i for i in range(start, len(lines)) if lines[i].startswith(".end method"))
    return start, end


def patch_listener(path):
    lines = open(path).read().split("\n")
    s, e = method_span(lines, " onSensorChanged(Landroid/hardware/SensorEvent;)V")
    body = lines[s:e]
    i0 = next((i for i, l in enumerate(body) if "Landroid/hardware/SensorEvent;->values:[F" in l), None)
    if i0 is None:
        sys.exit(f"{path}: no SensorEvent.values read")
    m = re.match(r"\s*iget-object [vp]\d+, ([vp]\d+), Landroid/hardware/SensorEvent;->values:\[F", body[i0])
    if not m:
        sys.exit(f"{path}: unexpected values read: {body[i0].strip()}")
    event = m.group(1)
    it = next((i for i in range(i0, len(body)) if "-$$Nest$fgetmProximityThreshold(" in body[i]), None)
    if it is None:
        sys.exit(f"{path}: no threshold read after the values read")
    getter = re.match(r"\s*invoke-static \{([vp]\d+)\}, (\S+)", body[it])
    owner = next(body[i].strip() for i in range(it - 1, i0, -1) if body[i].strip())
    if not getter or not owner.startswith(f"iget-object {getter.group(1)}, p0, ") or "->this$0:" not in owner:
        sys.exit(f"{path}: unexpected threshold read")
    reg = getter.group(1)
    ic = next((i for i in range(it, len(body)) if re.match(r"\s*const/4 [vp]\d+, 0x1$", body[i])), None)
    if ic is None:
        sys.exit(f"{path}: no near flag")
    flag = body[ic].split()[1].rstrip(",")
    il = next((i for i in range(ic, len(body)) if re.match(r"\s*:cond_\d+$", body[i])), None)
    if il is None or reg in (event, flag):
        sys.exit(f"{path}: unexpected near/far test")
    new = [
        "    # OneOS: near/far from OneOSProx (Samsung's hover sensor the right way round, every other sensor as AOSP).",
        f"    {owner}",
        "",
        f"    invoke-static {{{reg}}}, {getter.group(2)}",
        "",
        f"    move-result {reg}",
        "",
        f"    invoke-static {{{event}, {reg}}}, {HELPER}->positive(Landroid/hardware/SensorEvent;F)Z",
        "",
        f"    move-result {flag}",
        "",
    ]
    lines[s:e] = body[:i0] + new + body[il:]
    open(path, "w").write("\n".join(lines))


def patch_controller(path):
    text = open(path).read()
    lines = text.split("\n")
    s, e = method_span(lines, " loadProximitySensor()V")
    hits = [i for i in range(s, e) if "Lcom/android/server/display/utils/SensorUtils;->findSensor(" in lines[i]]
    if len(hits) > 1:
        # Moto's Android 17 (Hello UI 17, 12-20) looks the sensor up twice: the display config's sensor first, then
        # the one it keeps. The call whose result goes into mProximitySensor is the one to fall back from.
        def kept(i):
            k = next((j for j in range(i + 1, e) if lines[j].strip()), None)
            k2 = next((j for j in range(k + 1, e) if lines[j].strip() and not lines[j].strip().startswith(".line")), None) if k else None
            return k2 is not None and "->mProximitySensor:Landroid/hardware/Sensor;" in lines[k2] and "iput-object" in lines[k2]
        hits = [i for i in hits if kept(i)]
    if len(hits) != 1:
        sys.exit(f"{path}: expected one SensorUtils.findSensor kept as mProximitySensor in loadProximitySensor, found {len(hits)}")
    mr = next((i for i in range(hits[0] + 1, e) if lines[i].strip()), None)
    m = re.match(r"\s*move-result-object ([vp]\d+)$", lines[mr] or "")
    regs = re.match(r"\s*invoke-static \{([vp]\d+), ([vp]\d+), ([vp]\d+)\}", lines[hits[0]])
    if not m or not regs:
        sys.exit(f"{path}: unexpected findSensor call")
    found, spare = m.group(1), next(r for r in regs.groups()[1:] if r != m.group(1))
    lines[mr + 1:mr + 1] = [
        "",
        "    # OneOS: no proximity sensor found -> Samsung's hover sensor (OneOSProx.fallback).",
        f"    iget-object {spare}, p0, Lcom/android/server/display/DisplayPowerProximityStateController;->mSensorManager:Landroid/hardware/SensorManager;",
        "",
        f"    invoke-static {{{spare}, {found}}}, {HELPER}->fallback(Landroid/hardware/SensorManager;Landroid/hardware/Sensor;)Landroid/hardware/Sensor;",
        "",
        f"    move-result-object {found}",
    ]
    s, e = method_span(lines, " handleProximitySensorEvent(JZ)V")
    hits = [i for i in range(s, e) if re.match(r"\s*const-wide/16 [vp]\d+, 0xfa$", lines[i])]
    if not hits:
        # Moto's Android 17 (12-20): the far debounce is a config field, read as an int and widened.
        cfg = [i for i in range(s, e)
               if "->mProximityNegativeDebounceDelayConfig:I" in lines[i] and lines[i].strip().startswith("iget ")]
        if len(cfg) == 1:
            src = lines[cfg[0]].split()[1].rstrip(",")
            w = next((j for j in range(cfg[0] + 1, e) if lines[j].strip()), None)
            m2 = re.match(r"\s*int-to-long ([vp]\d+), " + re.escape(src) + r"$", lines[w] or "")
            if m2:
                lines[w:w + 1] = [
                    "    # OneOS: far debounce from OneOSProx (a second for Samsung's hover sensor, 250 ms otherwise).",
                    f"    invoke-static {{}}, {HELPER}->negativeDelay()J",
                    "",
                    f"    move-result-wide {m2.group(1)}",
                ]
                open(path, "w").write("\n".join(lines))
                return
    if len(hits) != 1:
        sys.exit(f"{path}: expected one 250 ms debounce in handleProximitySensorEvent, found {len(hits)}")
    reg = lines[hits[0]].split()[1].rstrip(",")
    lines[hits[0]:hits[0] + 1] = [
        "    # OneOS: far debounce from OneOSProx (a second for Samsung's hover sensor, 250 ms otherwise).",
        f"    invoke-static {{}}, {HELPER}->negativeDelay()J",
        "",
        f"    move-result-wide {reg}",
    ]
    open(path, "w").write("\n".join(lines))


def main(root):
    listener = find(root, "DisplayPowerProximityStateController$1.smali")
    controller = find(root, "DisplayPowerProximityStateController.smali")
    if HELPER in open(listener).read():
        print("guest_prox_hover: already in this jar", file=sys.stderr)
        return
    patch_listener(listener)
    patch_controller(controller)
    dest = os.path.dirname(controller)
    shutil.copyfile(os.path.join(HERE, "OneOSProx.smali"), os.path.join(dest, "OneOSProx.smali"))
    dirs = {os.path.relpath(p, root).split(os.sep)[0] for p in (listener, controller)}
    print(" ".join(sorted(dirs)))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
