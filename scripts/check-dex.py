"""Offline checks on a built framework jar that ART's verifier would reject.

- try/catch ranges that cover no instructions (start == end), which the smali
  patchers produce when they drop the only call inside a try block ("bad
  exception entry: startAddr=14 endAddr=14", run 26 lost system_server to it);
- a move-result that does not directly follow an invoke or filled-new-array,
  which a patcher leaves when it drops a call but not its result (run 40:
  "copyRes1 v4<- result0 type=Undefined", LockSettingsService rejected, and
  system_server died on the missing lock_settings service).

Usage: check-dex.py <jar> [...]   (needs dexdump from the SDK build-tools)
Exits 1 and lists the methods if anything is found.
"""
import glob, os, re, subprocess, sys, tempfile, zipfile, zlib

sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/opt/android-sdk"
dexdumps = sorted(glob.glob(os.path.join(sdk, "build-tools", "*", "dexdump*")))
if not dexdumps:
    sys.exit(f"check-dex: dexdump not found under {sdk}")
dexdump = dexdumps[-1]
bad = []
for jar in sys.argv[1:]:
    try:
        with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(jar) as z:
            for name in z.namelist():
                if not re.match(r"classes\d*\.dex$", name):
                    continue
                z.extract(name, tmp)
                dex_path = os.path.join(tmp, name)
                if os.name == "posix" and dexdump.lower().endswith(".exe"):
                    dex_path = subprocess.check_output(["wslpath", "-w", dex_path], text=True).strip()
                proc = subprocess.run([dexdump, "-d", dex_path], capture_output=True)
                if proc.returncode != 0:
                    err = proc.stderr.decode("utf-8", "replace").strip()
                    out_err = proc.stdout.decode("utf-8", "replace").strip()
                    msg = f"{os.path.basename(jar)}:{name}: dexdump failed (rc={proc.returncode}): {err or out_err}"
                    print(msg, file=sys.stderr)
                    bad.append(msg)
                    continue
                out = proc.stdout.decode("utf-8", "replace")
                method = None
                prev = None
                for line in out.splitlines():
                    m = re.search(r"\|\[[0-9a-f]+\] (\S+)$", line)
                    if m:
                        method = m.group(1)
                        prev = None
                        continue
                    m = re.search(r"\|([0-9a-f]{4}): (\S+)", line)
                    if m:
                        op = m.group(2)
                        if op.startswith("move-result") and not (prev or "").startswith(("invoke-", "filled-new-array")):
                            bad.append(f"{os.path.basename(jar)}:{name}: {method} {op} at 0x{m.group(1)} after {prev or 'nothing'}")
                        prev = op
                        continue
                    m = re.match(r"\s+0x([0-9a-f]{4}) - 0x([0-9a-f]{4})\s*$", line)
                    if m and m.group(1) == m.group(2):
                        bad.append(f"{os.path.basename(jar)}:{name}: {method} empty try range 0x{m.group(1)}")
    except (OSError, EOFError, zipfile.BadZipFile, zlib.error, subprocess.CalledProcessError) as exc:
        msg = f"{os.path.basename(jar)}: {exc}"
        print(msg, file=sys.stderr)
        bad.append(msg)
for b in bad:
    print(b)
print(f"{len(bad)} empty try ranges or orphan move-results", file=sys.stderr)
sys.exit(1 if bad else 0)
