#!/usr/bin/env python3
"""Pull single files out of a OneOS guest image without downloading or unpacking the whole image.

The images on the mirrors are gzip'd raw ext4 file systems (MysticGSI output). gzip cannot seek, so this reads the
image as a stream: decompressed on the fly, keeping only the blocks it needs (in a sparse cache file), and stopping a
pass as soon as every block it still wants has gone by. Pass 1 takes the superblock, the group descriptors and the
used part of every inode table (packed near the start with flex_bg); pass 2 takes every directory's blocks and,
once the paths resolve, the files' own blocks if they come later in the stream; a short extra pass only runs when
something needed lay behind (an extent index block after its leaves, a file before its directory).
Nothing of the image is kept but those blocks: no 7-15 GB download on disk, no raw image.

Usage: scripts/image-pull.py <source> <out dir> <path in image> [<path> ...]
  source: hf:<path in the fahadalijaved/OneOS-mirror dataset> (e.g. hf:images/OneOS_OneUI9.5b2_S26Ultra.img.gz),
          an https URL, or a local .img.gz or raw .img (a local raw image is read directly).
  paths:  as inside the image, e.g. system/lib64/libvkmanager.so (system-as-root: the image's root holds system/).
          A wildcard in the last part (system/framework/*.jar) pulls every match; a path ending in / writes
          that directory's names to <out dir>/<path with / as _>.ls instead (/ itself: root.ls; no file data read).
  --full-names: write each file as <out dir>/_<path with / as _> (no clash between same-named files).
Each file is written to <out dir>/<basename>, with its sha256 printed. <out dir>/.cache* is the block cache: a
second run with the same out dir and source reuses it (pass 1 is skipped).
"""
import fnmatch, hashlib, json, os, struct, sys, urllib.request, zlib

CHUNK = 4 << 20


def open_source(src):
    if src.startswith('hf:'):
        from huggingface_hub import hf_hub_url, get_token
        url = hf_hub_url('fahadalijaved/OneOS-mirror', src[3:], repo_type='dataset')
        tok = get_token()
        return urllib.request.urlopen(urllib.request.Request(url, headers={'Authorization': 'Bearer ' + tok} if tok else {}), timeout=120)
    if src.startswith('https://') or src.startswith('http://'):
        return urllib.request.urlopen(src, timeout=120)
    return open(src, 'rb')


def stream(src):
    """Yields (offset, bytes) of the decompressed image."""
    f = open_source(src)
    first = f.read(CHUNK)
    pos = 0
    if first[:2] != b'\x1f\x8b':
        while first:
            yield pos, first
            pos += len(first)
            first = f.read(CHUNK)
        return
    d = zlib.decompressobj(16 + zlib.MAX_WBITS)
    data = first
    while data:
        out = d.decompress(data)
        while d.unused_data:  # a multi-member gzip (pigz -i and the like)
            rest = d.unused_data
            d = zlib.decompressobj(16 + zlib.MAX_WBITS)
            out += d.decompress(rest)
        if out:
            yield pos, out
            pos += len(out)
        data = f.read(CHUNK)


class Image:
    def __init__(self, src, outdir):
        self.src, self.outdir = src, outdir
        os.makedirs(outdir, exist_ok=True)
        self.cache_path = os.path.join(outdir, '.cache.img')
        self.meta_path = os.path.join(outdir, '.cache.json')
        self.have = set()
        if os.path.exists(self.meta_path) and os.path.exists(self.cache_path):
            m = json.load(open(self.meta_path))
            if m.get('src') == src:
                for a, b in m['runs']:
                    self.have.update(range(a, b))
        self.cache = open(self.cache_path, 'r+b' if os.path.exists(self.cache_path) else 'w+b')
        self.bs = 4096
        self.passes = 0

    def save(self):
        runs, s = [], sorted(self.have)
        for b in s:
            if runs and runs[-1][1] == b:
                runs[-1][1] = b + 1
            else:
                runs.append([b, b + 1])
        json.dump({'src': self.src, 'runs': runs}, open(self.meta_path, 'w'))

    def read(self, off, n):
        self.cache.seek(off)
        return self.cache.read(n).ljust(n, b'\0')

    def block(self, b):
        return self.read(b * self.bs, self.bs)

    def fetch(self, want, more=None):
        """One pass: keeps the blocks in want (a set, grown by more() as blocks arrive); stops once none is ahead."""
        want = set(want) - self.have
        if not want:
            return
        self.passes += 1
        bs = self.bs
        top = max(want)
        print('pass %d: %d blocks wanted, up to %.2f GB' % (self.passes, len(want), (top + 1) * bs / 1e9), flush=True)
        carry, cpos = b'', 0
        for pos, data in stream(self.src):
            if carry:
                data, pos = carry + data, cpos
            n = len(data) // bs * bs
            carry, cpos = data[n:], pos + n
            b0 = pos // bs
            got = False
            for i in range(n // bs):
                b = b0 + i
                if b in want:
                    os.pwrite(self.cache.fileno(), data[i * bs:(i + 1) * bs], b * bs)
                    self.have.add(b)
                    want.discard(b)
                    got = True
            if got and more:
                self.cache.flush()
                want |= set(more()) - self.have
            if not want:
                break
            top = max(want)
            if top < b0:  # everything still wanted lay behind: another pass
                break
        self.cache.flush()
        self.save()

    # --- ext4 ---
    def setup(self):
        self.bs = 4096
        if 0 not in self.have:
            self.fetch({0})
        s = self.read(1024, 1024)
        if struct.unpack_from('<H', s, 56)[0] != 0xEF53:
            raise SystemExit('not an ext4 image')
        self.bs = 1024 << struct.unpack_from('<I', s, 24)[0]
        self.inodes = struct.unpack_from('<I', s, 0)[0]
        blocks = struct.unpack_from('<I', s, 4)[0]
        first = struct.unpack_from('<I', s, 20)[0]
        bpg = struct.unpack_from('<I', s, 32)[0]
        self.ipg = struct.unpack_from('<I', s, 40)[0]
        self.isz = struct.unpack_from('<H', s, 88)[0]
        incompat = struct.unpack_from('<I', s, 96)[0]
        dsz = struct.unpack_from('<H', s, 254)[0] if incompat & 0x80 else 32
        ngroups = (blocks - first + bpg - 1) // bpg
        gdt_block = first + 1
        gdt_blocks = (ngroups * dsz + self.bs - 1) // self.bs
        self.fetch(set(range(gdt_block, gdt_block + gdt_blocks)))
        gdt = self.read(gdt_block * self.bs, ngroups * dsz)
        self.itable, want = [], set()
        for g in range(ngroups):
            o = g * dsz
            lo = struct.unpack_from('<I', gdt, o + 8)[0]
            hi = struct.unpack_from('<I', gdt, o + 0x28)[0] if dsz >= 64 else 0
            start = hi << 32 | lo
            unused = struct.unpack_from('<H', gdt, o + 0x1C)[0] | ((struct.unpack_from('<H', gdt, o + 0x32)[0] << 16) if dsz >= 64 else 0)
            used = max(0, self.ipg - unused)
            self.itable.append(start)
            want.update(range(start, start + (used * self.isz + self.bs - 1) // self.bs))
        print('ext4: block %d, %d groups, %d inodes of %d bytes' % (self.bs, ngroups, self.inodes, self.isz), flush=True)
        self.fetch(want)

    def inode(self, n):
        g, i = divmod(n - 1, self.ipg)
        raw = self.read(self.itable[g] * self.bs + i * self.isz, self.isz)
        mode = struct.unpack_from('<H', raw, 0)[0]
        size = struct.unpack_from('<I', raw, 4)[0] | struct.unpack_from('<I', raw, 108)[0] << 32
        flags = struct.unpack_from('<I', raw, 32)[0]
        return mode, size, flags, raw[40:100]

    def extents(self, iblock, missing):
        """[(logical, physical, length)]; index blocks not yet read go to missing."""
        out = []

        def walk(node):
            magic, entries, _, depth = struct.unpack_from('<HHHH', node, 0)
            if magic != 0xF30A:
                return
            for e in range(entries):
                o = 12 + 12 * e
                if depth == 0:
                    lblk, ln, hi, lo = struct.unpack_from('<IHHI', node, o)
                    if ln > 32768:  # unwritten extent: reads as zeros
                        continue
                    out.append((lblk, hi << 32 | lo, ln))
                else:
                    _, lo, hi = struct.unpack_from('<IIH', node, o)
                    b = hi << 32 | lo
                    if b in self.have:
                        walk(self.block(b))
                    else:
                        missing.add(b)
        walk(iblock)
        return out

    def blocks_of(self, n, missing):
        mode, size, flags, iblock = self.inode(n)
        if flags & 0x10000000:  # inline data
            return mode, size, flags, iblock, []
        return mode, size, flags, iblock, self.extents(iblock, missing)

    def content(self, n):
        mode, size, flags, iblock, ext = self.blocks_of(n, set())
        if flags & 0x10000000:
            return iblock[:size]
        buf = bytearray(size)
        for lblk, pblk, ln in ext:
            for k in range(ln):
                o = (lblk + k) * self.bs
                if o >= size:
                    break
                buf[o:o + self.bs] = self.block(pblk + k)[:size - o]
        return bytes(buf)

    def dir_entries(self, n):
        mode, size, flags, iblock = self.inode(n)
        data = iblock[4:size] if flags & 0x10000000 else self.content(n)
        i, ents = 0, {}
        while i + 8 <= len(data):
            ino, rec, nl, ft = struct.unpack_from('<IHBB', data, i)
            if rec < 8:
                i = (i // self.bs + 1) * self.bs
                continue
            if ino:
                ents[data[i + 8:i + 8 + nl].decode('utf-8', 'replace')] = ino
            i += rec
        return ents

    def dirs_and_blocks(self):
        """Every directory inode and the blocks it needs (from the cached inode tables)."""
        need, missing = set(), set()
        for g, start in enumerate(self.itable):
            for i in range(self.ipg):
                n = g * self.ipg + i + 1
                if n > self.inodes or start * self.bs + (i + 1) * self.isz > (max(self.have) + 1) * self.bs:
                    break
                b = start + i * self.isz // self.bs
                if b not in self.have:
                    break
                mode, size, flags, iblock = self.inode(n)
                if mode & 0xF000 != 0x4000 or flags & 0x10000000:
                    continue
                for lblk, pblk, ln in self.extents(iblock, missing):
                    need.update(range(pblk, pblk + ln))
        return need | missing

    def resolve(self, path, missing):
        n = 2
        for part in [p for p in path.split('/') if p]:
            mode, size, flags, iblock, ext = self.blocks_of(n, missing)
            if mode & 0xF000 == 0xA000:  # symlink (fast only)
                raise SystemExit('%s: symlink on the way, give the real path' % path)
            if mode & 0xF000 != 0x4000:
                return None
            if missing or any(not all(b in self.have for b in range(p, p + l)) for _, p, l in ext):
                for _, p, l in ext:
                    missing.update(b for b in range(p, p + l) if b not in self.have)
                return None
            ents = self.dir_entries(n)
            if part not in ents:
                raise SystemExit('%s: no %s in the image' % (path, part))
            n = ents[part]
        return n


def main():
    if len(sys.argv) < 4:
        raise SystemExit(__doc__)
    full = '--full-names' in sys.argv
    args = [a for a in sys.argv[1:] if a != '--full-names']
    src, outdir, paths = args[0], args[1], args[2:]
    img = Image(src, outdir)
    img.setup()
    targets = {}

    pending = [p for p in paths if '*' in p.rsplit('/', 1)[-1] or p.endswith('/')]
    paths[:] = [p for p in paths if p not in pending]
    listed = {}

    def expand():
        """Wildcards and listings, once their directory and its blocks are in the cache."""
        more = set()
        for p in list(pending):
            d = p.rstrip('/') if p.endswith('/') else p.rsplit('/', 1)[0]
            miss = set()
            try:
                n = img.resolve(d, miss)
            except SystemExit as e:
                print(e, flush=True)
                pending.remove(p)
                continue
            if not n:
                more |= miss
                continue
            m2 = set()
            ext = img.blocks_of(n, m2)[4]
            need = {b for _, pb, ln in ext for b in range(pb, pb + ln)} | m2
            if need - img.have:
                more |= need - img.have
                continue
            names = sorted(e for e in img.dir_entries(n) if e not in ('.', '..'))
            pending.remove(p)
            if p.endswith('/'):
                listed[p] = names
            else:
                pat = p.rsplit('/', 1)[1]
                paths.extend(d + '/' + e for e in names if fnmatch.fnmatchcase(e, pat) and d + '/' + e not in paths)
        return more

    def wanted_now():
        more = expand() if pending else set()
        for p in paths:
            if p in targets:
                continue
            miss = set()
            try:
                n = img.resolve(p, miss)
            except SystemExit as e:
                print(e, flush=True)
                targets[p] = None
                continue
            more |= miss
            if n:
                targets[p] = n
                m2 = set()
                for _, pb, ln in img.blocks_of(n, m2)[4]:
                    more.update(range(pb, pb + ln))
                more |= m2
        for p, n in targets.items():
            if n:
                m2 = set()
                for _, pb, ln in img.blocks_of(n, m2)[4]:
                    more.update(b for b in range(pb, pb + ln) if b not in img.have)
                more |= m2
        return more - img.have

    first = wanted_now()
    if pending or any(p not in targets for p in paths):
        first |= img.dirs_and_blocks()
    for _ in range(8):
        want = (first | wanted_now()) - img.have
        first = set()
        if not want:
            break
        img.fetch(want, wanted_now)
    for p in pending:
        print('NOT FOUND', p)
    for p, names in listed.items():
        out = os.path.join(outdir, (p.strip('/').replace('/', '_') or 'root') + '.ls')
        open(out, 'w').write(''.join(e + '\n' for e in names))
        print('%d names  %s -> %s' % (len(names), p, out))
    for p in paths:
        n = targets.get(p)
        if not n:
            print('NOT FOUND', p)
            continue
        data = img.content(n)
        out = os.path.join(outdir, '_' + p.strip('/').replace('/', '_') if full else os.path.basename(p))
        open(out, 'wb').write(data)
        print('%s  %s (%d bytes) -> %s' % (hashlib.sha256(data).hexdigest(), p, len(data), out))
    print('passes: %d' % img.passes)


if __name__ == '__main__':
    main()
