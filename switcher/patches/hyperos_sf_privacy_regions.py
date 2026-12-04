#!/usr/bin/env python3
"""HyperOS's SurfaceFlinger sends privacy regions to the Qualcomm composer.

Xiaomi's libsurfaceflinger.so keeps each layer's privacy state (privacyShieldType, the privacy shield
units of notification views) and draws a pixel mask for Xiaomi's panel. The QTI path to the composer is
whole in it (QtiOutputExtension::qtiSetPrivacyRegions), but OutputLayer::qtiWritePrivacyRegionsToHWC is
empty and nothing calls it, so Samsung's privacy panel never got a region: on the S26 Ultra HyperOS's
privacy for notifications and for an app in a split window did nothing (docs/hyperos-privacy-display.md).

The patch puts a small function into the unused bytes after .plt (source hyperos_sf_privacy_regions.c,
built by scripts/build-sf-privacy-cave.sh into hyperos_sf_privacy_regions.hex), makes the executable
segment cover it, and replaces one call in OutputLayer::writeStateToHWC (of writeCompositionTypeToHWC)
with a call of the cave, which makes that call and then sends the layer's regions. The cave does nothing
unless the layer is private and vendor.display.enable_privacy_layers is 2. The cave keeps the last frame's
notification area (the area is sent a little ahead of moving cards) in 320 bytes that the last segment's
memory size gains after .bss.

Input: the library hyperos_sf_group.py wrote, of the one build this was read on (HyperOS OS4.0.5.0.XFRMIXM
Global), by sha256. Every byte it replaces is checked first; anything else is refused.

Usage: hyperos_sf_privacy_regions.py <libsurfaceflinger_patched.so of hyperos_sf_group.py> <out> [cave.hex]
"""
import hashlib
import os
import struct
import sys

SHA256 = "39b2c7555a7b14a5e78f8617eccfd10a569778390ddd8aa49c465b4ef5559f6a"
CAVE = 0xCD5000            # file offset = address; zero bytes between .plt's end and the next segment
CAVE_END = 0xCD7000        # the cave must end before this (the next segment starts at 0xCD8000)
CALL = 0x623C40            # writeStateToHWC: bl OutputLayer::writeCompositionTypeToHWC (PLT 0xccd270)
CALL_OLD = "8ca51a94"
PHDR = 64 + 2 * 56         # the third program header: the R+E PT_LOAD
PHDR_OLD = (1, 5, 0x37C000, 0x37C000, 0x37C000, 0x958B78, 0x958B78, 0x4000)
BSS_PHDR = 64 + 4 * 56     # the fifth program header: the last PT_LOAD (.data, .bss), the library's end
BSS_PHDR_OLD = (1, 6, 0xD38000, 0xD38000, 0xD38000, 0x7B0C, 0x117A8, 0x4000)
STATE = 0xD497C0           # the cave's state (scripts/build-sf-privacy-cave.sh STATE): 320 zero bytes
STATE_END = 0xD49900       # after .bss's end (0xD497A8), inside the page the loader maps for it anyway


def bl(at, to):
    off = to - at
    assert off % 4 == 0 and -(1 << 27) <= off < (1 << 27)
    return struct.pack("<I", 0x94000000 | ((off >> 2) & 0x3FFFFFF))


def main():
    src, out = sys.argv[1], sys.argv[2]
    hexfile = sys.argv[3] if len(sys.argv) > 3 else os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                                               "hyperos_sf_privacy_regions.hex")
    cave = bytes.fromhex("".join(l.strip() for l in open(hexfile) if not l.startswith("#")))
    if not cave or CAVE + len(cave) > CAVE_END:
        sys.exit("cave of %d bytes does not fit" % len(cave))
    data = bytearray(open(src, "rb").read())
    have = hashlib.sha256(data).hexdigest()
    if have != SHA256:
        sys.exit("not the library this patch was made for (sha256 %s)" % have)
    if data[CALL:CALL + 4] != bytes.fromhex(CALL_OLD) or bytes.fromhex(CALL_OLD) != bl(CALL, 0xCCD270):
        sys.exit("unexpected bytes at %#x: %s" % (CALL, data[CALL:CALL + 4].hex()))
    if struct.unpack_from("<IIQQQQQQ", data, PHDR) != PHDR_OLD:
        sys.exit("unexpected program header: %r" % (struct.unpack_from("<IIQQQQQQ", data, PHDR),))
    if struct.unpack_from("<IIQQQQQQ", data, BSS_PHDR) != BSS_PHDR_OLD:
        sys.exit("unexpected last program header: %r" % (struct.unpack_from("<IIQQQQQQ", data, BSS_PHDR),))
    if not BSS_PHDR_OLD[3] + BSS_PHDR_OLD[6] <= STATE < STATE_END <= (BSS_PHDR_OLD[3] + BSS_PHDR_OLD[6] + 0xFFF) & ~0xFFF:
        sys.exit("the cave's state is not in the page after .bss")
    end = PHDR_OLD[2] + PHDR_OLD[5]
    if any(data[end:0xCD8000]):
        sys.exit("the bytes after .plt are not empty")
    data[CAVE:CAVE + len(cave)] = cave
    size = CAVE + len(cave) - PHDR_OLD[2]
    struct.pack_into("<QQ", data, PHDR + 32, size, size)
    struct.pack_into("<Q", data, BSS_PHDR + 40, STATE_END - BSS_PHDR_OLD[3])
    data[CALL:CALL + 4] = bl(CALL, CAVE)
    open(out, "wb").write(data)
    print("wrote %s (privacy regions: cave of %d bytes at %#x, sha256 %s)" % (
        out, len(cave), CAVE, hashlib.sha256(data).hexdigest()))


if __name__ == "__main__":
    main()
