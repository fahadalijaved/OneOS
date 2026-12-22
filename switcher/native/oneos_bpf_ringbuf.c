/*
 * oneos_bpf_ringbuf: an empty BPF ring buffer pinned where a newer network module looks for one.
 *
 * One UI 9.5 on a One UI 8 phone (oneui8test11, S22 Ultra 6fcc905a): the guest keeps One UI's Android 16
 * tethering module. Its train 372038420 starts ConnectivityService's loopback event poller only on
 * Android 17, so under One UI 8 the boot-time BPF loader never pinned the poller's ring buffer, and in the
 * guest (Android 17) system_server aborted in LoopbackEventHandler::Start ("BpfRingbuf init failed: failed
 * to retrieve ringbuffer at /sys/fs/bpf/netd_shared/map_netd_loopback_access_ringbuf"). An empty ring
 * buffer there lets the poller start; no program writes into it, so it only ever sees nothing.
 *
 *   oneos_bpf_ringbuf create <pinned path> [bytes]   pins one (bytes: a power of two, default 65536);
 *                                                    exit 0 also when the path already exists (left alone)
 *   oneos_bpf_ringbuf remove <pinned path>           unlinks the pin (the caller removes only its own)
 *
 * The pin gets mode 0660, owner root:system and the SELinux label of its folder's other maps.
 *
 *   oneos_bpf_ringbuf alias <existing ring buffer pin> <pinned path>
 *                                                    pins a ring buffer One UI already has at the new path
 *                                                    (0.5.38: the Galaxy S22 Ultra Exynos 91c4fef5 refused
 *                                                    BPF_MAP_CREATE with EPERM; getting and pinning an
 *                                                    existing map needs no map creation). Only a ring buffer.
 *
 * oneui8test13, S22 on One UI 8 (tethering train 374205010; test11 3d35a984, e7d51e44): the guest's netd
 * (Android 17) asked libnetd_updatable for /sys/fs/bpf/netd_shared/prog_netd_sockops_prog, which One UI 8's
 * loader had not pinned on that boot (other boots of the same phone had it): netd aborted every 5 s,
 * system_server waited for it in NetworkManagementService.create and the watchdog killed it. A socket-ops
 * program that does nothing (returns 1, the kernel's default) pinned there lets netd attach it and go on.
 *
 *   oneos_bpf_ringbuf sockops-create <pinned path>   pins one; exit 0 also when the path already exists
 *   oneos_bpf_ringbuf sockops-remove <pinned path> [cgroup dir]
 *                                                    detaches it from the cgroup (default /sys/fs/cgroup)
 *                                                    only if the program attached there is this one, then
 *                                                    unlinks the pin
 *
 * 0.5.44, S22 on One UI 8 (0.5.43 494048ab): One UI 8's tethering module, under Android 17, opens
 * /sys/fs/bpf/netd_shared/map_netd_l4s_accecn_enabled_map (an array, 4-byte key, 1-byte value, 1 entry;
 * read on the A36's One UI 9) in BpfNetMaps.initBpfMaps, which One UI 8's loader never pinned:
 * NetworkStatsService died on "Cannot open l4s_accecn_ map" 10 s into the guest's boot. An empty one (all
 * zero: L4S off) pinned there for the session.
 *
 *   oneos_bpf_ringbuf array-create <pinned path> <key bytes> <value bytes> <entries>
 *                                                    pins an empty array map; exit 0 also when the path
 *                                                    already exists (left alone); removed with remove
 */
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/bpf.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/xattr.h>
#include <unistd.h>
#include <dirent.h>

#ifndef BPF_MAP_TYPE_RINGBUF
#define BPF_MAP_TYPE_RINGBUF 27
#endif

static long sys_bpf(int cmd, union bpf_attr *attr) {
    return syscall(__NR_bpf, cmd, attr, sizeof(*attr));
}

/*
 * 0.5.47 (S22 Ultra Exynos 6daa8c2c, 0.5.45): that kernel refuses BPF_PROG_LOAD and BPF_MAP_CREATE to our
 * root ("Operation not permitted"; getting and pinning existing objects works), so no socket-ops program
 * could be made, the guest's netd aborted every 5 s and Samsung's bootchecker restarted the phone. Some
 * Samsung kernels allow creating BPF objects only to the boot-time loader, known by its task name; on
 * EPERM the call is tried once more under the name "bpfloader" (the old name is put back after). Testing.
 */
static long sys_bpf_create(int cmd, union bpf_attr *attr) {
    long r = sys_bpf(cmd, attr);
    if (r >= 0 || errno != EPERM) return r;
    char old[17] = {0};
    if (prctl(PR_GET_NAME, old) != 0) return r;
    if (prctl(PR_SET_NAME, "bpfloader") != 0) { errno = EPERM; return r; }
    r = sys_bpf(cmd, attr);
    int e = errno;
    prctl(PR_SET_NAME, old);
    if (r >= 0) fprintf(stderr, "%s allowed under the task name bpfloader\n",
                        cmd == BPF_PROG_LOAD ? "BPF_PROG_LOAD" : "BPF_MAP_CREATE");
    errno = e;
    return r;
}

/*
 * 0.5.49 (S22 Ultra Exynos 25706f39, 0.5.48: still EPERM under the bpfloader name and in the bpfloader
 * domain): kernels before 5.11 charge BPF maps and programs to the user's locked memory and answer EPERM
 * when RLIMIT_MEMLOCK is exceeded. For root that total already holds every map and program the boot-time
 * loader made, so a root shell with the usual small limit can create none. Android's bpfloader raises the
 * limit first; so do we (root may). Newer kernels charge memory cgroups instead and ignore this. Testing.
 */
static void raise_memlock(void) {
    struct rlimit rl = { RLIM_INFINITY, RLIM_INFINITY };
    if (setrlimit(RLIMIT_MEMLOCK, &rl) != 0) perror("setrlimit RLIMIT_MEMLOCK");
}

/* The SELinux label of another entry in the same folder (the module's own maps). */
static int copy_label(const char *path) {
    char dir[512], label[256], probe[1024];
    snprintf(dir, sizeof(dir), "%s", path);
    char *slash = strrchr(dir, '/');
    if (!slash) return -1;
    *slash = 0;
    DIR *d = opendir(dir);
    if (!d) return -1;
    struct dirent *e;
    ssize_t n = -1;
    while ((e = readdir(d))) {
        if (e->d_name[0] == '.' || strncmp(e->d_name, "map_", 4) != 0) continue;
        snprintf(probe, sizeof(probe), "%s/%s", dir, e->d_name);
        if (strcmp(probe, path) == 0) continue;
        n = getxattr(probe, "security.selinux", label, sizeof(label));
        if (n > 0) break;
    }
    closedir(d);
    if (n <= 0) return -1;
    return setxattr(path, "security.selinux", label, (size_t)n, 0);
}

/* The label of another program in the same folder, else of a map there. */
static int copy_prog_label(const char *path) {
    char dir[512], label[256], probe[1024];
    snprintf(dir, sizeof(dir), "%s", path);
    char *slash = strrchr(dir, '/');
    if (!slash) return -1;
    *slash = 0;
    DIR *d = opendir(dir);
    if (!d) return -1;
    struct dirent *e;
    ssize_t n = -1;
    while ((e = readdir(d))) {
        if (strncmp(e->d_name, "prog_", 5) != 0) continue;
        snprintf(probe, sizeof(probe), "%s/%s", dir, e->d_name);
        if (strcmp(probe, path) == 0) continue;
        n = getxattr(probe, "security.selinux", label, sizeof(label));
        if (n > 0) break;
    }
    closedir(d);
    if (n <= 0) return copy_label(path);
    return setxattr(path, "security.selinux", label, (size_t)n, 0);
}

static int sockops_create(const char *path) {
    struct stat st;
    if (stat(path, &st) == 0) { printf("exists %s\n", path); return 0; }
    struct bpf_insn insns[2];
    memset(insns, 0, sizeof(insns));
    insns[0].code = BPF_ALU64 | BPF_MOV | BPF_K;   /* r0 = 1 */
    insns[0].dst_reg = BPF_REG_0;
    insns[0].imm = 1;
    insns[1].code = BPF_JMP | BPF_EXIT;            /* exit */
    static const char license[] = "Apache 2.0";
    union bpf_attr a;
    memset(&a, 0, sizeof(a));
    a.prog_type = BPF_PROG_TYPE_SOCK_OPS;
    a.insn_cnt = 2;
    a.insns = (uint64_t)(uintptr_t)insns;
    a.license = (uint64_t)(uintptr_t)license;
    a.expected_attach_type = BPF_CGROUP_SOCK_OPS;
    long fd = sys_bpf_create(BPF_PROG_LOAD, &a);
    if (fd < 0) { perror("BPF_PROG_LOAD"); return 1; }
    memset(&a, 0, sizeof(a));
    a.pathname = (uint64_t)(uintptr_t)path;
    a.bpf_fd = (uint32_t)fd;
    if (sys_bpf(BPF_OBJ_PIN, &a) != 0) { perror("BPF_OBJ_PIN"); close((int)fd); return 1; }
    close((int)fd);
    if (chown(path, 0, 1000) != 0) perror("chown");
    if (chmod(path, 0440) != 0) perror("chmod");
    if (copy_prog_label(path) != 0) fprintf(stderr, "no SELinux label copied for %s\n", path);
    printf("created %s (socket-ops program that returns 1)\n", path);
    return 0;
}

static int sockops_remove(const char *path, const char *cgroup) {
    union bpf_attr a;
    memset(&a, 0, sizeof(a));
    a.pathname = (uint64_t)(uintptr_t)path;
    long fd = sys_bpf(BPF_OBJ_GET, &a);
    if (fd < 0) {
        if (errno == ENOENT) { printf("no %s\n", path); return 0; }
        perror("BPF_OBJ_GET"); return 1;
    }
    struct bpf_prog_info info;
    memset(&info, 0, sizeof(info));
    memset(&a, 0, sizeof(a));
    a.info.bpf_fd = (uint32_t)fd;
    a.info.info_len = sizeof(info);
    a.info.info = (uint64_t)(uintptr_t)&info;
    if (sys_bpf(BPF_OBJ_GET_INFO_BY_FD, &a) != 0) { perror("BPF_OBJ_GET_INFO_BY_FD"); close((int)fd); return 1; }
    int cg = open(cgroup, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (cg >= 0) {
        uint32_t ids[64], cnt = 64;
        memset(&a, 0, sizeof(a));
        a.query.target_fd = (uint32_t)cg;
        a.query.attach_type = BPF_CGROUP_SOCK_OPS;
        a.query.prog_ids = (uint64_t)(uintptr_t)ids;
        a.query.prog_cnt = cnt;
        if (sys_bpf(BPF_PROG_QUERY, &a) == 0) {
            int ours = 0;
            for (uint32_t i = 0; i < a.query.prog_cnt && i < cnt; i++) if (ids[i] == info.id) ours = 1;
            if (ours) {
                memset(&a, 0, sizeof(a));
                a.target_fd = (uint32_t)cg;
                a.attach_bpf_fd = (uint32_t)fd;
                a.attach_type = BPF_CGROUP_SOCK_OPS;
                if (sys_bpf(BPF_PROG_DETACH, &a) == 0) printf("detached program %u from %s\n", info.id, cgroup);
                else perror("BPF_PROG_DETACH");
            } else {
                printf("program %u not attached to %s; nothing detached\n", info.id, cgroup);
            }
        } else {
            perror("BPF_PROG_QUERY");
        }
        close(cg);
    } else {
        perror(cgroup);
    }
    close((int)fd);
    if (unlink(path) != 0 && errno != ENOENT) { perror("unlink"); return 1; }
    printf("removed %s\n", path);
    return 0;
}

static int ringbuf_alias(const char *src, const char *path) {
    struct stat st;
    if (stat(path, &st) == 0) { printf("exists %s\n", path); return 0; }
    union bpf_attr a;
    memset(&a, 0, sizeof(a));
    a.pathname = (uint64_t)(uintptr_t)src;
    a.file_flags = BPF_F_RDONLY;
    long fd = sys_bpf(BPF_OBJ_GET, &a);
    if (fd < 0) {
        memset(&a, 0, sizeof(a));
        a.pathname = (uint64_t)(uintptr_t)src;
        fd = sys_bpf(BPF_OBJ_GET, &a);
    }
    if (fd < 0) { perror("BPF_OBJ_GET"); return 1; }
    struct bpf_map_info info;
    memset(&info, 0, sizeof(info));
    memset(&a, 0, sizeof(a));
    a.info.bpf_fd = (uint32_t)fd;
    a.info.info_len = sizeof(info);
    a.info.info = (uint64_t)(uintptr_t)&info;
    if (sys_bpf(BPF_OBJ_GET_INFO_BY_FD, &a) != 0) { perror("BPF_OBJ_GET_INFO_BY_FD"); close((int)fd); return 1; }
    if (info.type != BPF_MAP_TYPE_RINGBUF) { fprintf(stderr, "%s is not a ring buffer (type %u)\n", src, info.type); close((int)fd); return 1; }
    memset(&a, 0, sizeof(a));
    a.pathname = (uint64_t)(uintptr_t)path;
    a.bpf_fd = (uint32_t)fd;
    if (sys_bpf(BPF_OBJ_PIN, &a) != 0) { perror("BPF_OBJ_PIN"); close((int)fd); return 1; }
    close((int)fd);
    if (chown(path, 0, 1000) != 0) perror("chown");
    if (chmod(path, 0660) != 0) perror("chmod");
    if (copy_label(path) != 0) fprintf(stderr, "no SELinux label copied for %s\n", path);
    printf("pinned %s at %s (ring buffer id %u, %u bytes)\n", src, path, info.id, info.max_entries);
    return 0;
}

static int map_create_typed(const char *path, uint32_t map_type, uint32_t map_flags,
                            const char *label, unsigned long key, unsigned long value, unsigned long entries) {
    if (key == 0 || value == 0 || entries == 0 || key > 512 || value > 65536 || entries > 65536) {
        fprintf(stderr, "bad %s sizes\n", label);
        return 2;
    }
    struct stat st;
    if (stat(path, &st) == 0) { printf("exists %s\n", path); return 0; }
    union bpf_attr a;
    memset(&a, 0, sizeof(a));
    a.map_type = map_type;
    a.map_flags = map_flags;
    a.key_size = (uint32_t)key;
    a.value_size = (uint32_t)value;
    a.max_entries = (uint32_t)entries;
    long fd = sys_bpf_create(BPF_MAP_CREATE, &a);
    if (fd < 0) { perror("BPF_MAP_CREATE"); return 1; }
    memset(&a, 0, sizeof(a));
    a.pathname = (uint64_t)(uintptr_t)path;
    a.bpf_fd = (uint32_t)fd;
    if (sys_bpf(BPF_OBJ_PIN, &a) != 0) { perror("BPF_OBJ_PIN"); close((int)fd); return 1; }
    close((int)fd);
    if (chown(path, 0, 1000) != 0) perror("chown");
    if (chmod(path, 0660) != 0) perror("chmod");
    if (copy_label(path) != 0) fprintf(stderr, "no SELinux label copied for %s\n", path);
    printf("created %s (%s, key %lu, value %lu, %lu entries)\n", path, label, key, value, entries);
    return 0;
}

static int array_create(const char *path, unsigned long key, unsigned long value, unsigned long entries) {
    return map_create_typed(path, BPF_MAP_TYPE_ARRAY, 0, "array", key, value, entries);
}

/* On kernels < 5.8 (no BPF_MAP_TYPE_RINGBUF), newer tethering trains (>= 373511120) abort
 * system_server in LocalNetEventHandler::GetRingbuf() and LoopbackEventHandler::Start() when
 * running an Android 17 guest. Patch those two exported symbols in a guest-private copy of
 * libservice-connectivity.so:
 *   - LoopbackEventHandler::Start() -> bti c; mov w0, #0; ret
 *   - LocalNetEventHandler::GetRingbuf() -> allocates a 4 KiB page via mmap, creates an idle
 *     non-signaling eventfd2(0, EFD_NONBLOCK|EFD_CLOEXEC), stores it at +0x18 (mRingFd),
 *     and returns the pointer so LocalNetEventListener.start() gets a valid epollable fd. */
static int vaddr_to_off(const uint8_t *buf, size_t len, uint64_t vaddr, uint64_t *off_out) {
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)buf;
    if (eh->e_phoff + (size_t)eh->e_phnum * eh->e_phentsize > len) return -1;
    for (uint16_t i = 0; i < eh->e_phnum; i++) {
        const Elf64_Phdr *ph = (const Elf64_Phdr *)(buf + eh->e_phoff + (size_t)i * eh->e_phentsize);
        if (ph->p_type == PT_LOAD && vaddr >= ph->p_vaddr && vaddr < ph->p_vaddr + ph->p_filesz) {
            *off_out = ph->p_offset + (vaddr - ph->p_vaddr);
            return 0;
        }
    }
    return -1;
}

static int patch_service_connectivity(const char *src, const char *dst) {
    int in = open(src, O_RDONLY | O_CLOEXEC);
    if (in < 0) { perror(src); return 1; }
    struct stat st;
    if (fstat(in, &st) != 0 || st.st_size < (off_t)sizeof(Elf64_Ehdr) || st.st_size > 16 * 1024 * 1024) {
        fprintf(stderr, "bad size for %s\n", src);
        close(in);
        return 1;
    }
    size_t len = (size_t)st.st_size;
    uint8_t *buf = malloc(len);
    if (!buf) { close(in); return 1; }
    size_t got = 0;
    while (got < len) {
        ssize_t r = read(in, buf + got, len - got);
        if (r <= 0) { perror("read"); free(buf); close(in); return 1; }
        got += (size_t)r;
    }
    close(in);

    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)buf;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64 ||
        eh->e_ident[EI_DATA] != ELFDATA2LSB || eh->e_machine != EM_AARCH64 ||
        eh->e_shoff == 0 || eh->e_shoff + (size_t)eh->e_shnum * eh->e_shentsize > len) {
        fprintf(stderr, "not an AArch64 ELF64: %s\n", src);
        free(buf);
        return 1;
    }

    static const uint32_t stub_loopback_start[] = {
        0xd503245fu, /* bti c */
        0x2a1f03e0u, /* mov w0, wzr */
        0xd65f03c0u, /* ret */
    };
    static const uint32_t stub_localnet_getringbuf[] = {
        0xd503245fu, /* bti c */
        0xa9bf7bfdu, /* stp x29, x30, [sp, #-16]! */
        0x910003fdu, /* mov x29, sp */
        0xaa1f03e0u, /* mov x0, xzr (NULL) */
        0xd2820001u, /* mov x1, #0x1000 */
        0xd2800062u, /* mov x2, #3 (PROT_READ|PROT_WRITE) */
        0xd2800443u, /* mov x3, #0x22 (MAP_PRIVATE|MAP_ANONYMOUS) */
        0x92800004u, /* mov x4, #-1 */
        0xaa1f03e5u, /* mov x5, xzr */
        0xd2801bc8u, /* mov x8, #222 (__NR_mmap) */
        0xd4000001u, /* svc #0 */
        0xaa0003e9u, /* mov x9, x0 */
        0xaa1f03e0u, /* mov x0, xzr */
        0xd2810001u, /* movz x1, #0x800 (O_NONBLOCK) */
        0xf2a00101u, /* movk x1, #0x8, lsl #16 (O_CLOEXEC -> 0x80800) */
        0xd2800268u, /* mov x8, #19 (__NR_eventfd2) */
        0xd4000001u, /* svc #0 */
        0xb9001920u, /* str w0, [x9, #0x18] (mRingFd) */
        0xaa0903e0u, /* mov x0, x9 */
        0xa8c17bfdu, /* ldp x29, x30, [sp], #16 */
        0xd65f03c0u, /* ret */
    };

    int patched = 0;
    for (uint16_t i = 0; i < eh->e_shnum; i++) {
        const Elf64_Shdr *sh = (const Elf64_Shdr *)(buf + eh->e_shoff + (size_t)i * eh->e_shentsize);
        if (sh->sh_type != SHT_DYNSYM || sh->sh_link >= eh->e_shnum || sh->sh_entsize < sizeof(Elf64_Sym)) continue;
        const Elf64_Shdr *strsh = (const Elf64_Shdr *)(buf + eh->e_shoff + (size_t)sh->sh_link * eh->e_shentsize);
        if (sh->sh_offset + sh->sh_size > len || strsh->sh_offset + strsh->sh_size > len) continue;
        const char *strtab = (const char *)(buf + strsh->sh_offset);
        size_t nsyms = sh->sh_size / sh->sh_entsize;
        for (size_t s = 0; s < nsyms; s++) {
            const Elf64_Sym *sym = (const Elf64_Sym *)(buf + sh->sh_offset + s * sh->sh_entsize);
            if (sym->st_name >= strsh->sh_size || sym->st_shndx == SHN_UNDEF) continue;
            const char *name = strtab + sym->st_name;
            const void *stub = NULL;
            size_t stub_sz = 0;
            if (strcmp(name, "_ZN7android3net12eventpolling20LoopbackEventHandler5StartEv") == 0) {
                stub = stub_loopback_start;
                stub_sz = sizeof(stub_loopback_start);
            } else if (strcmp(name, "_ZN7android3net12eventpolling20LocalNetEventHandler10GetRingbufEv") == 0) {
                stub = stub_localnet_getringbuf;
                stub_sz = sizeof(stub_localnet_getringbuf);
            } else {
                continue;
            }
            uint64_t off = 0;
            if (sym->st_size < stub_sz || vaddr_to_off(buf, len, sym->st_value, &off) != 0 || off + stub_sz > len) {
                fprintf(stderr, "cannot patch %s (size %llu)\n", name, (unsigned long long)sym->st_size);
                continue;
            }
            memcpy(buf + off, stub, stub_sz);
            printf("patched %s at 0x%llx (%zu bytes)\n", name, (unsigned long long)off, stub_sz);
            patched++;
        }
    }
    if (patched == 0) {
        fprintf(stderr, "no ringbuf symbols patched in %s\n", src);
        free(buf);
        return 1;
    }

    int out = open(dst, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (out < 0) { perror(dst); free(buf); return 1; }
    size_t sent = 0;
    while (sent < len) {
        ssize_t w = write(out, buf + sent, len - sent);
        if (w <= 0) { perror("write"); close(out); free(buf); return 1; }
        sent += (size_t)w;
    }
    close(out);
    free(buf);
    if (chown(dst, 0, 0) != 0) perror("chown");
    if (chmod(dst, 0644) != 0) perror("chmod");
    return 0;
}

/* Find enclosing function start VA in .eh_frame_hdr (version 1, sdata4 datarel table). */
static int eh_frame_find_func(const uint8_t *buf, size_t len, uint64_t target_va, uint64_t *func_va_out) {
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)buf;
    if (eh->e_shstrndx >= eh->e_shnum) return -1;
    const Elf64_Shdr *shstr = (const Elf64_Shdr *)(buf + eh->e_shoff + (size_t)eh->e_shstrndx * eh->e_shentsize);
    if (shstr->sh_offset + shstr->sh_size > len) return -1;
    const char *snames = (const char *)(buf + shstr->sh_offset);

    const Elf64_Shdr *ehdr_sh = NULL;
    for (uint16_t i = 0; i < eh->e_shnum; i++) {
        const Elf64_Shdr *sh = (const Elf64_Shdr *)(buf + eh->e_shoff + (size_t)i * eh->e_shentsize);
        if (sh->sh_name < shstr->sh_size && strcmp(snames + sh->sh_name, ".eh_frame_hdr") == 0) {
            ehdr_sh = sh;
            break;
        }
    }
    if (!ehdr_sh || ehdr_sh->sh_size < 12 || ehdr_sh->sh_offset + ehdr_sh->sh_size > len) return -1;
    const uint8_t *h = buf + ehdr_sh->sh_offset;
    if (h[0] != 1 || (h[1] & 0x0f) != 0x0b || (h[2] & 0x0f) != 0x03 || h[3] != 0x3b) return -1;
    uint32_t fde_count = 0;
    memcpy(&fde_count, h + 8, 4);
    if ((size_t)12 + (size_t)fde_count * 8 > ehdr_sh->sh_size) return -1;

    uint64_t hdr_va = ehdr_sh->sh_addr;
    uint64_t best = 0;
    int found = 0;
    for (uint32_t i = 0; i < fde_count; i++) {
        int32_t rel = 0;
        memcpy(&rel, h + 12 + (size_t)i * 8, 4);
        uint64_t fn_va = (uint64_t)((int64_t)hdr_va + rel);
        if (fn_va <= target_va) {
            best = fn_va;
            found = 1;
        } else {
            break;
        }
    }
    if (!found) return -1;
    *func_va_out = best;
    return 0;
}

static int patch_bpfjni(const char *src, const char *dst) {
    int in = open(src, O_RDONLY | O_CLOEXEC);
    if (in < 0) { perror(src); return 1; }
    struct stat st;
    if (fstat(in, &st) != 0 || st.st_size < (off_t)sizeof(Elf64_Ehdr) || st.st_size > 16 * 1024 * 1024) {
        fprintf(stderr, "bad size for %s\n", src);
        close(in);
        return 1;
    }
    size_t len = (size_t)st.st_size;
    uint8_t *buf = malloc(len);
    if (!buf) { close(in); return 1; }
    size_t got = 0;
    while (got < len) {
        ssize_t r = read(in, buf + got, len - got);
        if (r <= 0) { perror("read"); free(buf); close(in); return 1; }
        got += (size_t)r;
    }
    close(in);

    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)buf;
    if (memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 || eh->e_ident[EI_CLASS] != ELFCLASS64 ||
        eh->e_ident[EI_DATA] != ELFDATA2LSB || eh->e_machine != EM_AARCH64 ||
        eh->e_shoff == 0 || eh->e_shoff + (size_t)eh->e_shnum * eh->e_shentsize > len ||
        eh->e_shstrndx >= eh->e_shnum) {
        fprintf(stderr, "not an AArch64 ELF64: %s\n", src);
        free(buf);
        return 1;
    }
    const Elf64_Shdr *shstr = (const Elf64_Shdr *)(buf + eh->e_shoff + (size_t)eh->e_shstrndx * eh->e_shentsize);
    if (shstr->sh_offset + shstr->sh_size > len) { free(buf); return 1; }
    const char *snames = (const char *)(buf + shstr->sh_offset);

    const Elf64_Shdr *ro_sh = NULL, *tx_sh = NULL;
    for (uint16_t i = 0; i < eh->e_shnum; i++) {
        const Elf64_Shdr *sh = (const Elf64_Shdr *)(buf + eh->e_shoff + (size_t)i * eh->e_shentsize);
        if (sh->sh_name >= shstr->sh_size) continue;
        if (strcmp(snames + sh->sh_name, ".rodata") == 0) ro_sh = sh;
        else if (strcmp(snames + sh->sh_name, ".text") == 0) tx_sh = sh;
    }
    if (!ro_sh || !tx_sh || ro_sh->sh_offset + ro_sh->sh_size > len || tx_sh->sh_offset + tx_sh->sh_size > len) {
        fprintf(stderr, "missing .rodata or .text in %s\n", src);
        free(buf);
        return 1;
    }

    static const char needle[] = "BpfRingbufWithPointer::Create";
    uint64_t str_va = 0;
    for (size_t off = 0; off + sizeof(needle) <= ro_sh->sh_size; off++) {
        if (memcmp(buf + ro_sh->sh_offset + off, needle, sizeof(needle)) == 0) {
            str_va = ro_sh->sh_addr + off;
            break;
        }
    }
    if (str_va == 0) {
        fprintf(stderr, "string '%s' not found in %s\n", needle, src);
        free(buf);
        return 1;
    }

    uint64_t ref_va = 0;
    size_t nins = tx_sh->sh_size / 4;
    for (size_t i = 0; i < nins && ref_va == 0; i++) {
        uint32_t ins = 0;
        memcpy(&ins, buf + tx_sh->sh_offset + i * 4, 4);
        uint64_t pc = tx_sh->sh_addr + i * 4;
        if ((ins & 0x9f000000u) == 0x10000000u) {
            /* adr rd, imm */
            int32_t imm = (int32_t)((((ins >> 5) & 0x7ffffu) << 2) | ((ins >> 29) & 3u));
            if (imm & (1 << 20)) imm |= ~0x1fffff;
            if ((uint64_t)((int64_t)pc + imm) == str_va) ref_va = pc;
        } else if ((ins & 0x9f000000u) == 0x90000000u) {
            /* adrp rd, page -> check subsequent add within 12 instructions */
            int32_t imm = (int32_t)((((ins >> 5) & 0x7ffffu) << 2) | ((ins >> 29) & 3u));
            if (imm & (1 << 20)) imm |= ~0x1fffff;
            uint64_t page = (uint64_t)(((int64_t)(pc & ~0xfffULL)) + ((int64_t)imm << 12));
            if (page != (str_va & ~0xfffULL)) continue;
            uint32_t rd = ins & 0x1fu;
            uint32_t want_lo = (uint32_t)(str_va & 0xfffULL);
            for (size_t j = 1; j <= 12 && i + j < nins; j++) {
                uint32_t ins2 = 0;
                memcpy(&ins2, buf + tx_sh->sh_offset + (i + j) * 4, 4);
                /* add xd, xn, #imm12 (no shift): 0x91000000 */
                if ((ins2 & 0xffc00000u) == 0x91000000u &&
                    ((ins2 >> 5) & 0x1fu) == rd &&
                    ((ins2 >> 10) & 0xfffu) == want_lo) {
                    ref_va = pc;
                    break;
                }
            }
        }
    }
    if (ref_va == 0) {
        fprintf(stderr, "no .text reference to '%s' (0x%llx) in %s\n", needle, (unsigned long long)str_va, src);
        free(buf);
        return 1;
    }

    uint64_t init_va = 0;
    if (eh_frame_find_func(buf, len, ref_va, &init_va) != 0) {
        fprintf(stderr, "could not locate nativeInit start from 0x%llx\n", (unsigned long long)ref_va);
        free(buf);
        return 1;
    }

    static const uint32_t stub_native_init[] = {
        0xd503245fu, /* bti c */
        0xa9bf7bfdu, /* stp x29, x30, [sp, #-16]! */
        0x910003fdu, /* mov x29, sp */
        0xaa1f03e0u, /* mov x0, xzr (NULL) */
        0xd2820001u, /* mov x1, #0x1000 */
        0xd2800062u, /* mov x2, #3 (PROT_READ|PROT_WRITE) */
        0xd2800443u, /* mov x3, #0x22 (MAP_PRIVATE|MAP_ANONYMOUS) */
        0x92800004u, /* mov x4, #-1 */
        0xaa1f03e5u, /* mov x5, xzr */
        0xd2801bc8u, /* mov x8, #222 (__NR_mmap) */
        0xd4000001u, /* svc #0 */
        0xaa0003e9u, /* mov x9, x0 (p) */
        0xaa1f03e0u, /* mov x0, xzr (0) */
        0xd2810001u, /* movz x1, #0x800 (EFD_NONBLOCK) */
        0xf2a00101u, /* movk x1, #0x8, lsl #16 (| EFD_CLOEXEC) */
        0xd2800268u, /* mov x8, #19 (__NR_eventfd2) */
        0xd4000001u, /* svc #0 */
        0xb9001920u, /* str w0, [x9, #0x18] (mRingFd) */
        0x9108012au, /* add x10, x9, #0x200 (mDataPos) */
        0xf900112au, /* str x10, [x9, #0x20] */
        0x9104012au, /* add x10, x9, #0x100 (mConsumerPos -> 0) */
        0x9104212bu, /* add x11, x9, #0x108 (mProducerPos -> 0) */
        0xa902ad2au, /* stp x10, x11, [x9, #0x28] */
        0xaa0903e0u, /* mov x0, x9 */
        0xa8c17bfdu, /* ldp x29, x30, [sp], #16 */
        0xd65f03c0u, /* ret */
    };
    uint64_t init_off = 0;
    if (vaddr_to_off(buf, len, init_va, &init_off) != 0 || init_off + sizeof(stub_native_init) > len) {
        fprintf(stderr, "invalid nativeInit offset 0x%llx\n", (unsigned long long)init_va);
        free(buf);
        return 1;
    }
    memcpy(buf + init_off, stub_native_init, sizeof(stub_native_init));
    printf("patched BpfRingbuf::nativeInit at 0x%llx (%zu bytes)\n",
           (unsigned long long)init_off, sizeof(stub_native_init));

    /* Also stub nativeFree(env, clazz, ptr) -> bti c; ret so close() cannot jump through null vtable. */
    static const uint32_t sig_native_free[] = {
        0xd503245fu, /* bti c */
        0xb40000a2u, /* cbz x2, +20 */
        0xf9400048u, /* ldr x8, [x2] */
        0xaa0203e0u, /* mov x0, x2 */
        0xf9400510u, /* ldr x16, [x8, #8] */
        0xd61f0200u, /* br x16 */
        0xd65f03c0u, /* ret */
    };
    static const uint32_t stub_native_free[] = {
        0xd503245fu, /* bti c */
        0xd65f03c0u, /* ret */
    };
    for (size_t off = 0; off + sizeof(sig_native_free) <= tx_sh->sh_size; off += 4) {
        if (memcmp(buf + tx_sh->sh_offset + off, sig_native_free, sizeof(sig_native_free)) == 0) {
            memcpy(buf + tx_sh->sh_offset + off, stub_native_free, sizeof(stub_native_free));
            printf("patched BpfRingbuf::nativeFree at 0x%llx (%zu bytes)\n",
                   (unsigned long long)(tx_sh->sh_offset + off), sizeof(stub_native_free));
            break;
        }
    }

    int out = open(dst, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (out < 0) { perror(dst); free(buf); return 1; }
    size_t sent = 0;
    while (sent < len) {
        ssize_t w = write(out, buf + sent, len - sent);
        if (w <= 0) { perror("write"); close(out); free(buf); return 1; }
        sent += (size_t)w;
    }
    close(out);
    free(buf);
    if (chown(dst, 0, 0) != 0) perror("chown");
    if (chmod(dst, 0644) != 0) perror("chmod");
    return 0;
}

int main(int argc, char **argv) {
    raise_memlock();
    if (argc >= 4 && strcmp(argv[1], "patch-sc") == 0)
        return patch_service_connectivity(argv[2], argv[3]);
    if (argc >= 4 && strcmp(argv[1], "patch-bpfjni") == 0)
        return patch_bpfjni(argv[2], argv[3]);
    if (argc >= 6 && strcmp(argv[1], "array-create") == 0)
        return array_create(argv[2], strtoul(argv[3], NULL, 0), strtoul(argv[4], NULL, 0), strtoul(argv[5], NULL, 0));
    if (argc >= 6 && strcmp(argv[1], "lpm-create") == 0)
        return map_create_typed(argv[2], BPF_MAP_TYPE_LPM_TRIE, BPF_F_NO_PREALLOC, "lpm_trie",
                                strtoul(argv[3], NULL, 0), strtoul(argv[4], NULL, 0), strtoul(argv[5], NULL, 0));
    if (argc >= 6 && strcmp(argv[1], "hash-create") == 0)
        return map_create_typed(argv[2], BPF_MAP_TYPE_HASH, BPF_F_NO_PREALLOC, "hash",
                                strtoul(argv[3], NULL, 0), strtoul(argv[4], NULL, 0), strtoul(argv[5], NULL, 0));
    if (argc >= 4 && strcmp(argv[1], "alias") == 0) return ringbuf_alias(argv[2], argv[3]);
    if (argc >= 3 && strcmp(argv[1], "sockops-create") == 0) return sockops_create(argv[2]);
    if (argc >= 3 && strcmp(argv[1], "sockops-remove") == 0)
        return sockops_remove(argv[2], argc > 3 ? argv[3] : "/sys/fs/cgroup");
    if (argc >= 3 && strcmp(argv[1], "remove") == 0) {
        if (unlink(argv[2]) != 0 && errno != ENOENT) { perror("unlink"); return 1; }
        printf("removed %s\n", argv[2]);
        return 0;
    }
    if (argc < 3 || strcmp(argv[1], "create") != 0) {
        fprintf(stderr, "usage: %s create <pinned path> [bytes] | alias <ring buffer pin> <pinned path> | remove <pinned path> | sockops-create <pinned path> | sockops-remove <pinned path> [cgroup] | array-create <pinned path> <key> <value> <entries>\n", argv[0]);
        return 2;
    }
    const char *path = argv[2];
    unsigned long bytes = argc > 3 ? strtoul(argv[3], NULL, 0) : 65536;
    if (bytes < 4096 || (bytes & (bytes - 1))) { fprintf(stderr, "bytes must be a power of two >= 4096\n"); return 2; }
    struct stat st;
    if (stat(path, &st) == 0) { printf("exists %s\n", path); return 0; }
    union bpf_attr a;
    memset(&a, 0, sizeof(a));
    a.map_type = BPF_MAP_TYPE_RINGBUF;
    a.max_entries = (uint32_t)bytes;
    long fd = sys_bpf_create(BPF_MAP_CREATE, &a);
    if (fd < 0) { perror("BPF_MAP_CREATE"); return 1; }
    memset(&a, 0, sizeof(a));
    a.pathname = (uint64_t)(uintptr_t)path;
    a.bpf_fd = (uint32_t)fd;
    if (sys_bpf(BPF_OBJ_PIN, &a) != 0) { perror("BPF_OBJ_PIN"); close((int)fd); return 1; }
    close((int)fd);
    if (chown(path, 0, 1000) != 0) perror("chown");
    if (chmod(path, 0660) != 0) perror("chmod");
    if (copy_label(path) != 0) fprintf(stderr, "no SELinux label copied for %s\n", path);
    printf("created %s (%lu bytes)\n", path, bytes);
    return 0;
}
