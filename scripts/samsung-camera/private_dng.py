#!/usr/bin/env python3
"""One UI's libdng_sdk.so for the camera's encoder, next to the guest's own.

One UI 9.5's libsimba.media.samsung.so (the camera's image codec node, SecImageCodecNode) imports
dng_gain_table_map::GetStream(dng_host&, dng_stream&, bool, unsigned int) from libdng_sdk.so. Samsung's
libdng_sdk.so has it; an AOSP guest's own libdng_sdk.so (same name, so the library closure never took One
UI's) does not: dlopen of libsimba failed ("cannot locate symbol
_ZN18dng_gain_table_map9GetStreamER8dng_hostR10dng_streambj"), the node did not load ("load
nativeNode(id: 1000200) fail") and the camera closed at every photo (S26 Ultra, One UI 9.5, HyperOS 4 Global,
2026-11-29; with the phone's own 17.5 camera as with the 9.0 one).

The guest's library stays for the guest (its framework's DNG code was built against it). The camera gets One
UI's under a private name: this writes

  <out>/libdng_sam.so                One UI's libdng_sdk.so with its SONAME renamed
  <out>/libsimba.media.samsung.so    One UI's, its NEEDED libdng_sdk.so renamed to libdng_sam.so

Both names have the same length, so only the string changes (every "libdng_sdk.so\\0" in the two files; the
dynamic string table is found and checked, anything else with that text is a message). libs.txt lists both as
bundle files ("apex" kind: bound from the tar, not from One UI's /system/lib64). libsimba's own lookups reach
libdng_sam.so first (a direct dependency), the guest's libdng_sdk.so stays for everything else.

Usage: private_dng.py <One UI libsimba.media.samsung.so> <One UI libdng_sdk.so> <out dir>
Exit 3 and nothing written when libsimba does not need libdng_sdk.so.
"""
import os
import sys

OLD = b"libdng_sdk.so\x00"
NEW = b"libdng_sam.so\x00"


def dynstr(data, path):
    """(offset, size) of .dynstr, from the section headers of a 64-bit little-endian ELF."""
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        sys.exit(f"private_dng: {path} is not a 64-bit little-endian ELF")
    shoff = int.from_bytes(data[0x28:0x30], "little")
    shentsize = int.from_bytes(data[0x3A:0x3C], "little")
    shnum = int.from_bytes(data[0x3C:0x3E], "little")
    shstrndx = int.from_bytes(data[0x3E:0x40], "little")

    def sh(i):
        b = data[shoff + i * shentsize: shoff + (i + 1) * shentsize]
        return (int.from_bytes(b[0:4], "little"), int.from_bytes(b[0x18:0x20], "little"), int.from_bytes(b[0x20:0x28], "little"))

    _, stroff, _ = sh(shstrndx)
    for i in range(shnum):
        name, off, size = sh(i)
        end = data.index(b"\x00", stroff + name)
        if data[stroff + name:end] == b".dynstr":
            return off, size
    sys.exit(f"private_dng: no .dynstr in {path}")


def rename(src, dst):
    data = bytearray(open(src, "rb").read())
    off, size = dynstr(data, src)
    table = bytes(data[off:off + size])
    # A whole entry: the name starts the table or follows a NUL (no other string may end with it).
    hits = [i for i in range(len(table)) if table.startswith(OLD, i) and (i == 0 or table[i - 1] == 0)]
    if len(hits) != 1:
        return len(hits)
    if table.count(OLD[:-1]) != 1:
        sys.exit(f"private_dng: {src} has the name inside another dynamic string")
    data[off + hits[0]: off + hits[0] + len(OLD)] = NEW
    open(dst, "wb").write(data)
    return 1


def main(simba, dng, out):
    os.makedirs(out, exist_ok=True)
    tmp = os.path.join(out, ".libsimba.tmp")
    n = rename(simba, tmp)
    if n == 0:
        os.path.exists(tmp) and os.remove(tmp)
        print("private_dng: libsimba does not need libdng_sdk.so; nothing to do", file=sys.stderr)
        return 3
    if n != 1:
        sys.exit(f"private_dng: {simba} names libdng_sdk.so {n} times in .dynstr")
    if rename(dng, os.path.join(out, "libdng_sam.so")) != 1:
        os.remove(tmp)
        sys.exit(f"private_dng: {dng} does not name itself libdng_sdk.so exactly once in .dynstr")
    os.replace(tmp, os.path.join(out, "libsimba.media.samsung.so"))
    print("private_dng: libsimba.media.samsung.so -> libdng_sam.so (One UI's libdng_sdk.so)", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2], sys.argv[3]))
