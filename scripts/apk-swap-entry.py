#!/usr/bin/env python3
# apk_swap_entry.py IN.apk ENTRY NEWFILE OUT.apk: replace one STORED entry, keep the APK Signing Block verbatim.
import struct, sys, zlib
src, name, newf, dst = sys.argv[1:5]
d = open(src, 'rb').read(); new = open(newf, 'rb').read()
eocd = d.rfind(b'PK\x05\x06'); cd_size, cd_off = struct.unpack_from('<II', d, eocd + 12)
sb_start = cd_off
if d[cd_off - 16:cd_off] == b'APK Sig Block 42':
    sb_size = struct.unpack_from('<Q', d, cd_off - 24)[0]; sb_start = cd_off - sb_size - 8
entries = []; p = cd_off
while p < cd_off + cd_size:
    (sig, vm, vn, fl, meth, t, dt, crc, cs, us, nl, el, cl, dsk, ia, ea, lho) = struct.unpack_from('<IHHHHHHIIIHHHHHII', d, p)
    n = d[p + 46:p + 46 + nl].decode(); entries.append([lho, n, p, 46 + nl + el + cl]); p += 46 + nl + el + cl
entries.sort()
out = bytearray(); newoff = {}
for i, (lho, n, cdp, cdl) in enumerate(entries):
    end = entries[i + 1][0] if i + 1 < len(entries) else sb_start
    nl, el = struct.unpack_from('<HH', d, lho + 26)
    hdr = bytearray(d[lho:lho + 30 + nl + el])
    if n == name:
        assert struct.unpack_from('<H', d, lho + 8)[0] == 0, 'entry must be STORED'
        assert not (struct.unpack_from('<H', d, lho + 6)[0] & 8), 'no data descriptor'
        # keep 4-byte alignment of the data
        pad = (-(len(out) + 30 + nl)) % 4
        hdr = hdr[:30 + nl] + b'\0' * pad; struct.pack_into('<H', hdr, 28, pad)
        crc = zlib.crc32(new); struct.pack_into('<III', hdr, 14, crc, len(new), len(new))
        newoff[n] = (len(out), crc, len(new)); out += hdr + new
    else:
        newoff[n] = (len(out), None, None); out += d[lho:end]
sb = d[sb_start:cd_off]; new_cd_off = len(out) + len(sb); out += sb
cd = bytearray()
for lho, n, cdp, cdl in sorted(entries, key=lambda e: e[2]):
    rec = bytearray(d[cdp:cdp + cdl]); o, crc, size = newoff[n]
    struct.pack_into('<I', rec, 42, o)
    if crc is not None: struct.pack_into('<III', rec, 16, crc, size, size)
    cd += rec
out += cd; e = bytearray(d[eocd:]); struct.pack_into('<II', e, 12, len(cd), new_cd_off); out += e
open(dst, 'wb').write(out)
print('ok', len(d), '->', len(out))
