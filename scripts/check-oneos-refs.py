#!/usr/bin/env python3
"""Calls into OneOS helper classes (oneos/*) in a patched jar must reach methods the
jar defines (dexdump -d). Catches a patcher overwriting or renaming another's helper:
the eleventh OriginOS CN run's zygote died on NoSuchMethodError
(OneOSVivoFeatures.listed, replaced by another helper of the same name).
Usage: check-oneos-refs.py <dexdump> <jar> [...]   (exit 1 when one is missing)"""
import os, re, subprocess, sys, tempfile, zipfile, zlib

INV = re.compile(r"invoke-\w+(?:/range)? \{[^}]*\}, (L[^;]+;)\.([^:]+):(\([^)]*\)\S+)")


def main():
    if len(sys.argv) < 3:
        sys.exit("Usage: check-oneos-refs.py <dexdump> <jar> [...]")
    dexdump = sys.argv[1]
    bad = 0
    for jar in sys.argv[2:]:
        defined, calls = {}, set()
        try:
            with tempfile.TemporaryDirectory() as td, zipfile.ZipFile(jar) as z:
                for n in z.namelist():
                    if not re.fullmatch(r"classes\d*\.dex", n):
                        continue
                    p = z.extract(n, td)
                    if os.name == "posix" and dexdump.lower().endswith(".exe"):
                        p = subprocess.check_output(["wslpath", "-w", p], text=True).strip()
                    proc = subprocess.run([dexdump, "-d", p], capture_output=True)
                    if proc.returncode != 0:
                        err = proc.stderr.decode("utf-8", "replace").strip()
                        out_err = proc.stdout.decode("utf-8", "replace").strip()
                        print(
                            f"{os.path.basename(jar)}: dexdump failed on {n} (rc={proc.returncode}): {err or out_err}",
                            file=sys.stderr,
                        )
                        bad += 1
                        continue
                    out = proc.stdout.decode("utf-8", "replace")
                    cls = None
                    for line in out.splitlines():
                        m = re.match(r"\s*Class descriptor\s*:\s*'(L[^']+;)'", line)
                        if m:
                            cls = m.group(1); defined.setdefault(cls, set()); continue
                        m = re.match(r"\s*name\s*:\s*'([^']+)'", line)
                        if m and cls:
                            name = m.group(1); continue
                        m = re.match(r"\s*type\s*:\s*'(\([^']*\)\S+)'", line)
                        if m and cls:
                            defined[cls].add(name + m.group(1)); continue
                        m = INV.search(line)
                        if m:
                            calls.add((m.group(1), m.group(2) + m.group(3)))
        except (OSError, EOFError, zipfile.BadZipFile, zlib.error, subprocess.CalledProcessError) as exc:
            print(f"{os.path.basename(jar)}: {exc}", file=sys.stderr)
            bad += 1
            continue
        missing = sorted({(c, s) for c, s in calls if c in defined and s not in defined[c]
                          and (c.startswith("Loneos/") or True)})
        # Only report calls into oneos helpers or into classes a patcher could have changed
        # (a superclass method can satisfy other calls, so limit to oneos/*).
        missing = [(c, s) for c, s in missing if c.startswith("Loneos/") or "/OneOS" in c or c.startswith("LOneOS")]
        print(f"{os.path.basename(jar)}: {len(calls)} calls, {len(missing)} into oneos/* missing")
        for c, s in missing:
            print("   MISSING", c, s); bad += 1
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
