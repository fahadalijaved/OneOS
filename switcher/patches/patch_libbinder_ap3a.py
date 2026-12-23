#!/usr/bin/env python3
"""14-byte in-place ELF patcher for Android 15 QPR1+/16/17 libbinder.so (64-bit & 32-bit).

Rewires libbinder.so to load libo.so (oneos_sm_ap3a) and route its BINDER_WRITE_READ
ioctl() PLT call through libo.so's ioct1():
  1. DT_NEEDED "libm.so" -> "libo.so" (7 bytes -> 7 bytes, libo.so itself links libm.so)
  2. UND symbol "ioctl"  -> "ioct1"   (5 bytes -> 5 bytes)
  3. .gnu.version[ioctl] -> 1 (VER_NDX_GLOBAL, unversioned)

Zero section shifts, zero PT_LOAD / PT_DYNAMIC / GNU_HASH changes.
Skips cleanly (exit 0) if the library does not export BpServiceManager::getService2
(i.e. already an AP3A QPR0 libbinder.so) or is already patched.

Usage: patch_libbinder_ap3a.py <in libbinder.so> <out libbinder.so>
"""
import shutil
import struct
import sys


def parse_sections(buf):
    if buf[:4] != b"\x7fELF":
        sys.exit("patch_libbinder_ap3a: not an ELF file")
    is64 = buf[4] == 2
    if buf[4] not in (1, 2) or buf[5] != 1:
        sys.exit(f"patch_libbinder_ap3a: unsupported ELF class/endian ({buf[4]}, {buf[5]})")
    shoff = struct.unpack_from("<Q" if is64 else "<I", buf, 40 if is64 else 32)[0]
    shentsize, shnum, shstrndx = struct.unpack_from("<HHH", buf, 58 if is64 else 46)
    shstr_off = struct.unpack_from("<Q" if is64 else "<I", buf, shoff + shstrndx * shentsize + (24 if is64 else 16))[0]
    secs = {}
    for i in range(shnum):
        off = shoff + i * shentsize
        name_i = struct.unpack_from("<I", buf, off)[0]
        end = buf.index(0, shstr_off + name_i)
        name = buf[shstr_off + name_i:end].decode("ascii", "replace")
        foff = struct.unpack_from("<Q" if is64 else "<I", buf, off + (24 if is64 else 16))[0]
        fsize = struct.unpack_from("<Q" if is64 else "<I", buf, off + (32 if is64 else 20))[0]
        entsize = struct.unpack_from("<Q" if is64 else "<I", buf, off + (56 if is64 else 36))[0]
        secs[name] = (foff, fsize, entsize)
    return is64, secs


def cstr(buf, off):
    end = buf.index(0, off)
    return buf[off:end].decode("ascii", "replace")


def main(in_path, out_path):
    data = bytearray(open(in_path, "rb").read())
    is64, secs = parse_sections(data)
    for req in (".dynstr", ".dynsym", ".dynamic", ".gnu.version"):
        if req not in secs:
            sys.exit(f"patch_libbinder_ap3a: missing {req} section in {in_path}")

    str_off, str_sz, _ = secs[".dynstr"]
    sym_off, sym_sz, sym_ent = secs[".dynsym"]
    dyn_off, dyn_sz, dyn_ent = secs[".dynamic"]
    ver_off, ver_sz, _ = secs[".gnu.version"]
    if sym_ent == 0:
        sym_ent = 24 if is64 else 16
    if dyn_ent == 0:
        dyn_ent = 16 if is64 else 8

    # Check whether this libbinder.so has BpServiceManager::getService2 at shifted slot 2
    # (vs absent on AP3A QPR0, or already moved to slot 15 in a source-patched AP3A build).
    has_service2 = False
    gs2_vaddr = None
    gs2_size = 0
    ioctl_idx = None
    ioctl_name_off = None
    ioct1_idx = None
    nsyms = sym_sz // sym_ent
    for i in range(nsyms):
        off = sym_off + i * sym_ent
        st_name = struct.unpack_from("<I", data, off)[0]
        if is64:
            st_shndx = struct.unpack_from("<H", data, off + 6)[0]
            st_value, st_size = struct.unpack_from("<QQ", data, off + 8)
        else:
            st_value, st_size = struct.unpack_from("<II", data, off + 4)
            st_shndx = struct.unpack_from("<H", data, off + 14)[0]
        name = cstr(data, str_off + st_name)
        if "BpServiceManager" in name and ("getService2" in name or "checkService2" in name):
            has_service2 = True
            if "getService2" in name and st_size > 0:
                gs2_vaddr, gs2_size = st_value, st_size
        if st_shndx == 0 and name == "ioctl":
            ioctl_idx = i
            ioctl_name_off = st_name
        elif st_shndx == 0 and name == "ioct1":
            ioct1_idx = i

    if not has_service2:
        print(f"patch_libbinder_ap3a: {in_path} has no getService2/checkService2 (AP3A-native), skipped", file=sys.stderr)
        print("SKIPPED")
        return

    # On source-built AP3A-compatible trees, getService2 was moved to slot 15 (arm64: mov w1,#15 = 0x528001e1;
    # thumb: movs r1,#15 = 0x210f) and has no mov w1,#2 (0x52800041) / movs r1,#2 (0x2102).
    if gs2_vaddr is not None and ".text" in secs:
        text_foff, text_sz, _ = secs[".text"]
        # Read .text vaddr from section header to convert st_value -> file offset.
        shoff = struct.unpack_from("<Q" if is64 else "<I", data, 40 if is64 else 32)[0]
        shentsize, shnum, shstrndx = struct.unpack_from("<HHH", data, 58 if is64 else 46)
        shstr_off = struct.unpack_from("<Q" if is64 else "<I", data, shoff + shstrndx * shentsize + (24 if is64 else 16))[0]
        text_vaddr = None
        for i in range(shnum):
            soff = shoff + i * shentsize
            ni = struct.unpack_from("<I", data, soff)[0]
            if cstr(data, shstr_off + ni) == ".text":
                text_vaddr = struct.unpack_from("<Q" if is64 else "<I", data, soff + (16 if is64 else 12))[0]
                break
        if text_vaddr is not None:
            fn_vaddr = gs2_vaddr & ~1
            if text_vaddr <= fn_vaddr and fn_vaddr + gs2_size <= text_vaddr + text_sz:
                fn_off = text_foff + (fn_vaddr - text_vaddr)
                fn_bytes = bytes(data[fn_off:fn_off + gs2_size])
                if is64:
                    has_slot2 = b"\x41\x00\x80\x52" in fn_bytes   # mov w1, #2
                    has_slot15 = b"\xe1\x01\x80\x52" in fn_bytes  # mov w1, #15
                else:
                    has_slot2 = b"\x02\x21" in fn_bytes           # movs r1, #2
                    has_slot15 = b"\x0f\x21" in fn_bytes          # movs r1, #15
                if has_slot15 and not has_slot2:
                    print(f"patch_libbinder_ap3a: {in_path} already uses AP3A slot layout (getService2=15), skipped", file=sys.stderr)
                    print("SKIPPED")
                    return

    # Find DT_NEEDED libm.so (or libo.so if already patched).
    libm_str_off = None
    libo_present = False
    needed_offs = []
    for j in range(0, dyn_sz, dyn_ent):
        tag, val = struct.unpack_from("<qQ" if is64 else "<iI", data, dyn_off + j)
        if tag == 0:
            break
        if tag == 1:  # DT_NEEDED
            s = cstr(data, str_off + val)
            needed_offs.append((val, s))
            if s == "libm.so":
                libm_str_off = val
            elif s == "libo.so":
                libo_present = True

    if ioct1_idx is not None and libo_present:
        print(f"patch_libbinder_ap3a: {in_path} already patched", file=sys.stderr)
        if in_path != out_path:
            shutil.copyfile(in_path, out_path)
        print("PATCHED")
        return

    if ioctl_idx is None:
        sys.exit(f"patch_libbinder_ap3a: undefined symbol 'ioctl' not found in {in_path}")
    if libm_str_off is None:
        sys.exit(f"patch_libbinder_ap3a: DT_NEEDED 'libm.so' not found in {in_path}")

    # Verify libm.so has no .gnu.version_r entries (otherwise renaming DT_NEEDED breaks verneed).
    if ".gnu.version_r" in secs:
        vr_off, vr_sz, _ = secs[".gnu.version_r"]
        p = vr_off
        while p + 16 <= vr_off + vr_sz:
            _ver, _cnt, vn_file, _aux, vn_next = struct.unpack_from("<HHIII", data, p)
            if cstr(data, str_off + vn_file) == "libm.so":
                sys.exit(f"patch_libbinder_ap3a: libm.so has .gnu.version_r entries in {in_path}; refusing unsafe rename")
            if vn_next == 0:
                break
            p += vn_next

    # Verify neither "ioctl" nor "libm.so" is a shared suffix of another string in .dynstr.
    def is_standalone(target_off, target_len):
        # Standalone iff preceding byte in .dynstr is NUL (or start of .dynstr).
        return target_off == 0 or data[str_off + target_off - 1] == 0

    if not is_standalone(ioctl_name_off, 5):
        sys.exit(f"patch_libbinder_ap3a: 'ioctl' shares .dynstr suffix at {ioctl_name_off} in {in_path}")
    if not is_standalone(libm_str_off, 7):
        sys.exit(f"patch_libbinder_ap3a: 'libm.so' shares .dynstr suffix at {libm_str_off} in {in_path}")

    # Apply the 3 in-place edits (14 bytes total):
    # 1. DT_NEEDED "libm.so" -> "libo.so"
    data[str_off + libm_str_off:str_off + libm_str_off + 7] = b"libo.so"
    # 2. UND "ioctl" -> "ioct1"
    data[str_off + ioctl_name_off:str_off + ioctl_name_off + 5] = b"ioct1"
    # 3. .gnu.version[ioctl_idx] -> 1 (VER_NDX_GLOBAL)
    vpos = ver_off + ioctl_idx * 2
    old_ver = struct.unpack_from("<H", data, vpos)[0]
    struct.pack_into("<H", data, vpos, 1)

    open(out_path, "wb").write(data)
    print(
        f"patch_libbinder_ap3a: patched {'64' if is64 else '32'}-bit {in_path} -> {out_path} "
        f"(libm.so->libo.so @0x{libm_str_off:x}, ioctl->ioct1 @0x{ioctl_name_off:x}, sym#{ioctl_idx} ver {old_ver}->1)",
        file=sys.stderr,
    )
    print("PATCHED")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
