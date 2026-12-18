#!/usr/bin/env python3
"""One UI SamsungDeviceHealthManagerService (SDHMS) for a guest on another Galaxy.

Device Care's battery usage (screen on/off time, app use) is SemDeviceHealthManager.getBatteryStats, served by SDHMS.
guest_prepare.sh hid SDHMS in One UI guests (0.5.22), because the image's SDHMS crash-looped on another phone, and the
battery page stayed at 0 (A36 One UI 9.5 beta 3, S22/S22U). The crashes, A36 12-17 (1500 in 15 minutes, lag):
- SIOP: the S26 Ultra's thermal tables name limiters for hardware the phone lacks. NPUStateMax: SemDvfsManager has no
  NPU frequency table (null array); a multistage limiter: a CPU table of size -3. The component parser now skips a
  limiter it cannot build (logged as "SDHMS:OneOS: SIOP component skipped") instead of killing the process, and the
  limiter lists ignore the skipped ones. A phone whose tables all build sees no change.
- update_engine is not in the guest: binding its callback threw IllegalStateException a minute after every start;
  the bind is now skipped with a log line (only OTA progress was watched).
The A36's own One UI 9.0 SDHMS was tried first and is no answer: it reads SemUidPowerInfo.displayTopActivityTime,
gone from One UI 9.5's framework, and crashed in its battery stats update.

usage: oneui_sdhms_guest.py <apktool decoded SDHMS directory>
Then rebuild the dex (apktool b) and put it into the image's APK with scripts/apk-swap-entry.py, which keeps the APK
Signing Block: Android reads the certificate of a system-partition app without verifying the digests.
"""

import re
import sys
from pathlib import Path

MARK = "oneos"


def die(msg):
    sys.exit("oneui_sdhms_guest.py: " + msg)


def smali_files(root):
    return [p for d in sorted(root.glob("smali*")) for p in d.rglob("*.smali")]


def method_spans(text):
    for m in re.finditer(r"(?m)^\.method [^\n]*\n.*?^\.end method\n", text, re.S):
        yield m.start(), m.end()


def patch_siop_component_parser(root):
    """The SiopExpression method that builds one limiter ("value" -> PID, "multistage" -> multistage, else PID
    limiter): wrap it, return null on an exception."""
    f = next((p for p in smali_files(root) if p.name == "SiopExpression.smali" and "/sdhms/settings/" in p.as_posix()), None)
    if f is None:
        die("SiopExpression.smali not found")
    t = f.read_text()
    hits = []
    for a, b in method_spans(t):
        m = t[a:b]
        if ('const-string v0, "value"' in m and '"multistage"' in m and
                re.match(r"\.method private static \w+\(Landroid/content/Context;Landroid/os/Handler;Lorg/w3c/dom/Element;"
                         r"\[Lcom/sec/android/sdhms/thermal/siop/Temperature;I\)L[\w/$]+;\n", m)):
            hits.append((a, b))
    if len(hits) != 1:
        die("SIOP component parser: %d candidates" % len(hits))
    a, b = hits[0]
    m = t[a:b]
    if ":catch_" + MARK in m:
        return f, False
    ret = re.match(r"\.method [^\n]*\)(L[\w/$]+;)\n", m).group(1)
    loc = re.search(r"(?m)^    \.locals (\d+)\n", m)
    if not loc or int(loc.group(1)) > 13:
        die("SIOP component parser: unexpected .locals")
    m = m[:loc.start()] + "    .locals %d\n" % max(3, int(loc.group(1))) + m[loc.end():]
    first = m.index('    const-string v0, "value"')
    end = m.rindex(".end method")
    m = (m[:first] + "    :try_start_" + MARK + "\n" + m[first:end].rstrip("\n") + "\n" +
         "    :try_end_" + MARK + "\n"
         "    .catch Ljava/lang/Exception; {:try_start_" + MARK + " .. :try_end_" + MARK + "} :catch_" + MARK + "\n\n"
         "    :catch_" + MARK + "\n"
         "    move-exception v0\n"
         '    const-string v1, "SDHMS:OneOS"\n'
         '    const-string v2, "SIOP component skipped: this phone has no matching hardware table"\n'
         "    invoke-static {v1, v2, v0}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I\n"
         "    const/4 v0, 0x0\n"
         "    return-object v0\n" + m[end:])
    f.write_text(t[:a] + m + t[b:])
    return f, ret


def patch_limiter_lists(root, limiter):
    """Every method <X>.<n>(<limiter>)V whose body starts with invoke-virtual {p1, p0}, <limiter>-><m>(<X>)V (the
    limiter group's add) returns on null; so does each SiopExpression lambda that check-casts to the limiter."""
    changed = []
    add_re = re.compile(r"\.method public (\w+)\(" + re.escape(limiter) + r"\)V\n    \.locals \d+\n(?:\n|    \.line \d+\n)*"
                        r"    invoke-virtual \{p1, p0\}, " + re.escape(limiter) + r"->\w+\(L[\w/$]+;\)V\n")
    for f in smali_files(root):
        t = f.read_text()
        if limiter not in t:
            continue
        new = t
        for m in list(add_re.finditer(t))[::-1]:
            head = re.match(r"\.method [^\n]*\n    \.locals \d+\n", m.group(0)).group(0)
            if "cond_" + MARK + "_limiter" in new[m.start():m.start() + 400]:
                continue
            new = (new[:m.start()] + head + "\n    if-nez p1, :cond_" + MARK + "_limiter\n\n    return-void\n\n"
                   "    :cond_" + MARK + "_limiter\n" + new[m.start() + len(head):])
        if "SiopExpression$$ExternalSyntheticLambda" in f.name:
            cc = "    check-cast p1, " + limiter + "\n"
            if cc in new and ":skip_" + MARK not in new:
                body = new[new.index(cc):]
                ret = body.index("    return-void\n")
                new = new.replace(cc + body[len(cc):ret], "    if-eqz p1, :skip_" + MARK + "\n\n" + cc + body[len(cc):ret] +
                                  "\n    :skip_" + MARK + "\n", 1)
        if new != t:
            f.write_text(new)
            changed.append(f)
    if not any("SiopExpression$$" not in p.name for p in changed):
        die("limiter group add method not found for " + limiter)
    return changed


def patch_update_engine(root):
    """new UpdateEngine() + bind(callback) in one method: skipped when update_engine is not running."""
    pat = re.compile(r"(?m)^    new-instance (\w+), Landroid/os/UpdateEngine;\n(?:\n|    \.line \d+\n)*"
                     r"    invoke-direct \{\1\}, Landroid/os/UpdateEngine;-><init>\(\)V\n(?:\n|    \.line \d+\n)*"
                     r"    invoke-virtual \{\1, \w+\}, Landroid/os/UpdateEngine;->bind\(Landroid/os/UpdateEngineCallback;\)Z\n")
    changed = []
    for f in smali_files(root):
        t = f.read_text()
        if "Landroid/os/UpdateEngine;-><init>()V" not in t:
            continue
        out, last = [], 0
        for a, b in method_spans(t):
            m = t[a:b]
            mm = pat.search(m)
            if not mm or ":catch_" + MARK + "_ue" in m:
                continue
            if not re.search(r"\)V\n", m.split("\n", 1)[0] + "\n"):
                die("update_engine bind in a non-void method: " + f.name)
            loc = re.search(r"(?m)^    \.locals (\d+)\n", m)
            n = max(2, int(loc.group(1)))
            m = m[:loc.start()] + "    .locals %d\n" % n + m[loc.end():]
            mm = pat.search(m)
            # the try starts at the method's first instruction (the callback is built just before)
            first = re.search(r"(?m)^    (?![.:#])\S", m[loc.start():]).start() + loc.start()
            end = mm.end()
            m = (m[:first] + "    :try_start_" + MARK + "_ue\n" + m[first:end] + "    :try_end_" + MARK + "_ue\n"
                 "    .catch Ljava/lang/RuntimeException; {:try_start_" + MARK + "_ue .. :try_end_" + MARK + "_ue} :catch_" + MARK + "_ue\n" +
                 m[end:m.rindex(".end method")].rstrip("\n") + "\n\n"
                 "    :catch_" + MARK + "_ue\n"
                 "    move-exception v0\n"
                 '    const-string v0, "SDHMS:OneOS"\n'
                 '    const-string v1, "update_engine is not in this system: OTA progress not watched"\n'
                 "    invoke-static {v0, v1}, Landroid/util/Log;->w(Ljava/lang/String;Ljava/lang/String;)I\n"
                 "    return-void\n.end method\n")
            out.append(t[last:a] + m)
            last = b
        if out:
            f.write_text("".join(out) + t[last:])
            changed.append(f)
    if not changed:
        die("UpdateEngine bind not found")
    return changed


def main():
    if len(sys.argv) != 2:
        die("usage: oneui_sdhms_guest.py <apktool decoded SDHMS directory>")
    root = Path(sys.argv[1])
    f, limiter = patch_siop_component_parser(root)
    if limiter is False:
        print("already patched")
        return
    print("SIOP component parser:", f.relative_to(root))
    for p in patch_limiter_lists(root, limiter):
        print("limiter list null skip:", p.relative_to(root))
    for p in patch_update_engine(root):
        print("update_engine bind:", p.relative_to(root))


if __name__ == "__main__":
    main()
