"""Keep a slow-message log line from killing the guest's system_server (framework.jar, android.os.Looper).

Looper.showSlowLog() asks Looper.getThreadGroup(), which calls Process.getProcessGroup(myTid()). That native call
throws a RuntimeException when libprocessgroup cannot find the thread's group with the guest's own cgroup and task
profile files on One UI's kernel. Then system_server's main looper dies on the first slow message of the boot:
"System zygote died with fatal exception ... RuntimeException: Unknown error at android.os.Process.getProcessGroup"
(Galaxy A56 HyperOS 13e7240b 12-13, six starts out of six stuck at the logo; OriginOS 67ab3849 12-09). The group is
only written into the log line, so on that exception getThreadGroup() answers -1, as it does for isolated processes.

Usage: looper_thread_group_guard.py <smali root dir>
Prints the smali_* directory it changed (nothing when the method is already guarded).
"""
import os
import re
import sys

REL = os.path.join("android", "os", "Looper.smali")
METHOD = re.compile(r"^\.method (?P<mods>[a-z ]*)getThreadGroup\(\)I\n(?P<body>.*?)^\.end method\n", re.S | re.M)
CALL = "invoke-static {v1}, Landroid/os/Process;->getProcessGroup(I)I"
GUARDED = """    .registers 2

    const/4 v0, -0x1

    invoke-static {}, Landroid/os/Process;->isIsolated()Z

    move-result v1

    if-nez v1, :oneos_tg_ret

    :try_start_oneos_tg
    invoke-static {}, Landroid/os/Process;->myTid()I

    move-result v1

    invoke-static {v1}, Landroid/os/Process;->getProcessGroup(I)I

    move-result v0
    :try_end_oneos_tg
    .catch Ljava/lang/RuntimeException; {:try_start_oneos_tg .. :try_end_oneos_tg} :catch_oneos_tg

    :oneos_tg_ret
    return v0

    :catch_oneos_tg
    move-exception v1

    const/4 v0, -0x1

    return v0
"""


def main(root):
    hits = [os.path.join(d, f) for d, _, fs in os.walk(root) for f in fs
            if os.path.join(d, f).endswith(os.sep + REL)]
    if len(hits) != 1:
        sys.exit(f"looper_thread_group_guard: expected one android/os/Looper.smali, found {len(hits)}")
    path = hits[0]
    s = open(path, encoding="utf-8").read()
    m = METHOD.search(s)
    if not m:
        print("looper_thread_group_guard: no Looper.getThreadGroup()I: left as it is", file=sys.stderr)
        return
    body = m.group("body")
    if "catch_oneos_tg" in body:
        print("looper_thread_group_guard: already guarded", file=sys.stderr)
        return
    if "static" not in m.group("mods").split():
        sys.exit("looper_thread_group_guard: getThreadGroup is not static here: not patched")
    if body.count("getProcessGroup(I)I") != 1 or CALL not in body or ".catch" in body:
        sys.exit("looper_thread_group_guard: getThreadGroup is not the AOSP shape (one getProcessGroup(myTid())): not patched")
    if "isIsolated()Z" not in body or "myTid()I" not in body:
        sys.exit("looper_thread_group_guard: getThreadGroup has no isIsolated/myTid calls: not patched")
    new = ".method " + m.group("mods") + "getThreadGroup()I\n" + GUARDED + ".end method\n"
    open(path, "w", encoding="utf-8").write(s[:m.start()] + new + s[m.end():])
    print(os.path.relpath(path, root).split(os.sep)[0])


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
