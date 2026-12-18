#!/usr/bin/env python3
"""Device names and pictures for the guest's About > Model card (Evolution X), one row per OneOS phone profile.

  scripts/make-devpics.py <SamDecryptor app dir>

Reads the profiles' model prefixes (app-android/core/model/.../Profiles.kt), SamDecryptor's catalog
(src/main/assets/catalog/devices.tsv: market names) and its device pictures (src/main/res/drawable-nodpi/dev_<key>.*,
DevicePictureKeys.kt aliases). Writes switcher/assets/oneos_devices.tsv (key, market name, picture file) and
switcher/assets/oneos_devpics.tar (the pictures named there). key = the profile's model prefix in lower case without
"SM-" and dashes (SM-A366 -> a366, SC-51G -> sc51g); guest_props/guest_prepare pick the longest key the phone's
ro.product.model starts with the same way.
"""
import re, sys, tarfile, io
from pathlib import Path

repo = Path(__file__).resolve().parent.parent
sd = Path(sys.argv[1])
profiles = (repo / "app-android/core/model/src/main/kotlin/com/fahadali/oneos/core/model/Profiles.kt").read_text()
prefixes = sorted(set(re.findall(r'modelPrefix = "([^"]+)"', profiles)))
pics = {p.stem[4:]: p for p in (sd / "src/main/res/drawable-nodpi").glob("dev_*.*")}
alias = dict(re.findall(r'put\("([a-z0-9]{4})", "([a-z0-9]{4})"\)',
                        next(sd.glob("src/main/java/**/DevicePictureKeys.kt")).read_text()))
rows = []
for line in (sd / "src/main/assets/catalog/devices.tsv").read_text().splitlines():
    f = line.split("\t")
    if line.startswith("#") or len(f) < 6 or f[0] == "id":
        continue
    rows.append((f[3], f[5].split()))

def norm(s):
    return s.upper().removeprefix("SM-").replace("-", "")

def pic_for(code):
    k = code[:4].lower()
    for c in (k, alias.get(k)):
        if c and c in pics:
            return pics[c]
    return None

# Not in SamDecryptor's catalog (Japanese carrier codes) or named there for another market: name, picture key.
MANUAL = {
    "SC51G": ("Galaxy S26", "s942"), "SCG14": ("Galaxy S22 Ultra", "s908"), "SCG19": ("Galaxy S23", "s911"), "SC51D": ("Galaxy S23", "s911"),
    "SCG20": ("Galaxy S23 Ultra", "s918"), "SCG31": ("Galaxy S25", "s931"), "M366": ("Galaxy M36 5G", None),
    "M476": ("Galaxy M47 5G", "a366"),
    "SCG13": ("Galaxy S22", "s901"), "SC51C": ("Galaxy S22", "s901"), "SC52C": ("Galaxy S22 Ultra", "s908"),
}
out, used = [], {}
for pre in prefixes:
    bare = norm(pre)
    hit = [(n, codes) for n, codes in rows if any(c.startswith(bare) for c in codes)]
    name = hit[0][0] if hit else ""
    pic = pic_for(bare) if not bare.startswith("SC") else None
    for _, codes in hit:
        for c in codes:
            pic = pic or pic_for(c)
    if bare in MANUAL:
        name = MANUAL[bare][0]
        pic = pics.get(MANUAL[bare][1]) or pic
    if not name or not pic:
        print(f"!!! {pre}: name={name!r} picture={pic}", file=sys.stderr)
    if not name:
        continue
    out.append((bare.lower(), name, pic.name if pic else ""))
    if pic:
        used[pic.name] = pic
(repo / "switcher/assets/oneos_devices.tsv").write_text("".join(f"{k}\t{n}\t{p}\n" for k, n, p in out))
with tarfile.open(repo / "switcher/assets/oneos_devpics.tar", "w", format=tarfile.USTAR_FORMAT) as t:
    for n in sorted(used):
        data = used[n].read_bytes()
        ti = tarfile.TarInfo(n); ti.size = len(data); ti.mode = 0o644; ti.mtime = 0; ti.uid = ti.gid = 0
        t.addfile(ti, io.BytesIO(data))
print(f"{len(out)} rows, {len(used)} pictures")
