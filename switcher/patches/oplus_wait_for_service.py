"""Make ColorOS's oplus-services stop waiting forever for OPPO-only services.

In the container on a Samsung vendor there are no OPPO HALs and none of the
OPPO daemons ColorOS's init would start. ServiceManager.waitForService() has no
timeout, so e.g. OplusEngineerFwService.onBootPhase() blocked system_server's
main thread until the watchdog killed it. Swap waitForService for
checkService (same signature, returns null at once when the service is
absent), except for services the host does provide. Most callers already
handle null; a caller that uses the binder unchecked (connectDefrag called
linkToDeath on it) gets a null check that returns from the method.

Usage: oplus_wait_for_service.py <smali root dir> [--only NAME,...]
With --only, only calls for those services are changed (services.jar: its
StorageManagerService waits for OPPO's DefragService too).
Prints the smali_* directories (dex files) it changed, one per line.
"""
import os
import re
import sys

WAIT = "Landroid/os/ServiceManager;->waitForService(Ljava/lang/String;)Landroid/os/IBinder;"
CHECK = "Landroid/os/ServiceManager;->checkService(Ljava/lang/String;)Landroid/os/IBinder;"
# Services that do exist in the container: installd is the host's; cotaservice
# (cotad) is a ColorOS daemon guest_start.sh starts (with checkService,
# OplusOperatorManagerService got a null cotaservice and crashed on it).
# DefragService is not kept: oplus_defrag starts but its init fails in the
# container and it never registers.
KEEP = {"installd", "cotaservice"}


def _strip_inline_comment(s):
    in_str = False
    escaped = False
    for idx, ch in enumerate(s):
        if escaped:
            escaped = False
            continue
        if in_str:
            if ch == "\\":
                escaped = True
            elif ch == '"':
                in_str = False
        elif ch == '"':
            in_str = True
        elif ch == "#":
            return s[:idx].rstrip()
    return s


def _param_reg_count(method_line):
    if "(" not in method_line or ")" not in method_line:
        return None
    head, rest = method_line.split("(", 1)
    params_str = rest.split(")", 1)[0]
    tokens = head.split()
    mods = set(tokens[1:-1]) if len(tokens) >= 2 else set()
    regs = 0 if "static" in mods else 1
    idx = 0
    while idx < len(params_str):
        ch = params_str[idx]
        if ch == "[":
            while idx < len(params_str) and params_str[idx] == "[":
                idx += 1
            if idx >= len(params_str):
                return None
            if params_str[idx] == "L":
                semi = params_str.find(";", idx)
                if semi < 0:
                    return None
                idx = semi + 1
            else:
                idx += 1
            regs += 1
        elif ch == "L":
            semi = params_str.find(";", idx)
            if semi < 0:
                return None
            idx = semi + 1
            regs += 1
        elif ch in ("J", "D"):
            idx += 1
            regs += 2
        else:
            idx += 1
            regs += 1
    return regs


def _reg_in_use(s, reg, locals_count):
    s = _strip_inline_comment(s)
    if not s:
        return False
    if re.search(rf"[{{ ,]{re.escape(reg)}[,}} ]", s + " "):
        return True
    m_reg = re.fullmatch(r"([vp])(\d+)", reg)
    if not m_reg:
        return False
    m_rng = re.search(r"/range\s*\{\s*([vp])(\d+)\s*\.\.\s*([vp])(\d+)\s*\}", s)
    if not m_rng:
        return False
    rb, ri = m_reg.group(1), int(m_reg.group(2))
    sb, si, eb, ei = m_rng.group(1), int(m_rng.group(2)), m_rng.group(3), int(m_rng.group(4))
    if sb == eb:
        return rb == sb and si <= ri <= ei
    if sb == "v" and eb == "p" and locals_count is not None:
        r_abs = ri if rb == "v" else locals_count + ri
        return si <= r_abs <= locals_count + ei
    return False


def guard_null(lines, i, label):
    """Unless the binder from the call at lines[i] is null-checked before its
    first use, make the (void) method return when it is null."""
    k = i + 1
    while k < len(lines):
        s = lines[k].strip()
        if s == ".end method":
            return False
        if s.startswith("move-result-object"):
            break
        if s and not s.startswith(".") and not s.startswith(":") and not s.startswith("#"):
            return False
        k += 1
    else:
        return False
    parts = lines[k].split()
    if len(parts) < 2:
        return False
    reg = parts[1]
    at = k + 1
    while at < len(lines) and (lines[at].strip() == "" or lines[at].lstrip().startswith(".local")):
        at += 1
    m_idx = next((idx for idx in range(i - 1, -1, -1) if lines[idx].startswith(".method ")), None)
    locals_count = None
    if m_idx is not None:
        for idx in range(m_idx + 1, i):
            st = lines[idx].strip()
            ml = re.match(r"\.locals\s+(\d+)", st)
            if ml:
                locals_count = int(ml.group(1))
                break
            mr = re.match(r"\.registers\s+(\d+)", st)
            if mr:
                p_regs = _param_reg_count(lines[m_idx])
                if p_regs is not None:
                    locals_count = max(0, int(mr.group(1)) - p_regs)
                break
    for s in (l.strip() for l in lines[at:]):
        if s == ".end method":
            return False
        if not s or s.startswith(".") or s.startswith(":") or s.startswith("#"):
            continue
        s_code = _strip_inline_comment(s)
        if not s_code:
            continue
        if re.match(rf"if-(eqz|nez) {re.escape(reg)},", s_code):
            return False
        if _reg_in_use(s_code, reg, locals_count):
            break
    m = lines[m_idx] if m_idx is not None else next(l for l in reversed(lines[:i]) if l.startswith(".method "))
    if not _strip_inline_comment(m).endswith(")V"):
        sys.exit(f"unchecked binder in a non-void method: {m}")
    lines[at:at] = [f"    if-nez {reg}, :{label}", "", "    return-void", "", f"    :{label}", ""]
    return True


def main(root, only=None):
    changed_dirs = set()
    for dirpath, _, files in os.walk(root):
        for name in files:
            if not name.endswith(".smali"):
                continue
            path = os.path.join(dirpath, name)
            with open(path, encoding="utf-8") as f:
                lines = f.read().split("\n")
            dirty = False
            for i, line in enumerate(lines):
                if WAIT not in line:
                    continue
                m_inv = re.search(r'invoke-static(?:/range)?\s*\{([^}]+)\},\s*' + re.escape(WAIT), line)
                arg_reg = None
                if m_inv:
                    arg_reg = m_inv.group(1).strip().split(",")[0].split("..")[0].strip()
                # Name of the service: the nearest const-string into arg_reg above the call.
                target = None
                for j in range(i - 1, max(i - 15, -1), -1):
                    lj = lines[j].strip()
                    if lj.startswith(".method "):
                        break
                    if arg_reg:
                        m = re.match(r'const-string(?:/jumbo)?\s+' + re.escape(arg_reg) + r',\s*"(.*)"', lj)
                        if m:
                            target = m.group(1)
                            break
                        m_mv = re.match(r'move(?:-object)?(?:/from16|/16)?\s+' + re.escape(arg_reg) + r',\s*(\S+)', lj)
                        if m_mv:
                            arg_reg = m_mv.group(1)
                            continue
                        if re.match(r'(?:const\S*|iget\S*|sget\S*|aget\S*|new-instance|move-result\S*)\s+' + re.escape(arg_reg) + r'(?:,|\s|$)', lj):
                            break
                    else:
                        m = re.search(r'const-string(?:/jumbo)? \S+, "(.*)"', lj)
                        if m:
                            target = m.group(1)
                            break
                if target in KEEP or (only is not None and target not in only):
                    continue
                lines[i] = line.replace(WAIT, CHECK)
                dirty = True
                guarded = guard_null(lines, i, f"oneos_have_binder_{i}")
                print(f"{os.path.relpath(path, root)}: {target}"
                      + (" (null check added)" if guarded else ""), file=sys.stderr)
            if dirty:
                with open(path, "w", encoding="utf-8", newline="\n") as f:
                    f.write("\n".join(lines))
                changed_dirs.add(os.path.relpath(path, root).split(os.sep)[0])
    for d in sorted(changed_dirs):
        print(d)


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[2] == "--only":
        main(sys.argv[1], set(sys.argv[3].split(",")))
    else:
        main(sys.argv[1])
