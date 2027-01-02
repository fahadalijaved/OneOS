// liboneos_bl_hook.so: 0 ms native backlight hook for S21 Ultra (SM8350, One UI 7) in ColorOS 17.
// Intercepts android::gui::DisplayBrightness::readFromParcel(const Parcel*) inside guest
// surfaceflinger via LD_PRELOAD and writes directly to /sys/class/backlight/panel0-backlight/brightness.
#define _GNU_SOURCE
#include <dlfcn.h>
#include <fcntl.h>
#include <math.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#define BL_PATH  "/sys/class/backlight/panel0-backlight/brightness"
#define LOG_PATH "/data/bl_hook.log"
#define FLAG_PATH "/data/oneos_bl_hook_active"
#define SYM_NAME "_ZN7android3gui17DisplayBrightness14readFromParcelEPKNS_6ParcelE"

typedef int (*read_parcel_fn)(void *self, const void *parcel);

static uint32_t *g_orig_stub = NULL;
static int g_bl_fd = -1;
static int g_log_fd = -1;
static atomic_int g_last_hw = -1;
static atomic_int g_log_cnt = 0;

static void hook_log(const char *msg) {
    if (g_log_fd >= 0) {
        (void)write(g_log_fd, msg, strlen(msg));
    }
}

static int hook_readFromParcel(void *self, const void *parcel) {
    read_parcel_fn orig = (read_parcel_fn)(void *)g_orig_stub;
    int ret = orig(self, parcel);
    if (ret == 0 && self != NULL && g_bl_fd >= 0) {
        const float *f = (const float *)self;
        float sdr = f[2]; // +0x08: sdrWhitePoint
        float br  = f[4]; // +0x10: displayBrightness
        int hw;
        if (isnan(br) || br <= 0.0f) {
            hw = 0;
        } else if (br <= 1.0f) {
            // OneOS's samsung_backlight_curve (OneOSPanelBacklight) maps 2..520 nits
            // (0..100% manual slider) to composer float 0.0024..0.1963, and HBM above
            // 0.1963 up to ~0.432. Map 0.1963 -> 255 (One UI 7 slider top) and HBM -> 561.
            hw = (int)(br * (255.0f / 0.196299f) + 0.5f);
            if (hw < 1) hw = 1;
            if (hw > 561) hw = 561;
        } else {
            // ColorOS level scale: 222..8191 -> 1..255, 8191..10239 -> 255..561 (HBM)
            if (br <= 222.0f) {
                hw = 1;
            } else if (br <= 8191.0f) {
                hw = (int)(1.0f + (br - 222.0f) * 254.0f / (8191.0f - 222.0f) + 0.5f);
                if (hw < 1) hw = 1;
                if (hw > 255) hw = 255;
            } else {
                hw = (int)(255.0f + (br - 8191.0f) * (561.0f - 255.0f) / (10239.0f - 8191.0f) + 0.5f);
                if (hw < 255) hw = 255;
                if (hw > 561) hw = 561;
            }
        }
        int prev = atomic_exchange(&g_last_hw, hw);
        if (hw != prev) {
            char buf[16];
            int len = snprintf(buf, sizeof(buf), "%d\n", hw);
            if (len > 0) {
                (void)pwrite(g_bl_fd, buf, (size_t)len, 0);
            }
            int c = atomic_fetch_add(&g_log_cnt, 1);
            if (c < 16) {
                char lbuf[96];
                int llen = snprintf(lbuf, sizeof(lbuf), "set: sdr=%.4f br=%.4f -> hw=%d\n", sdr, br, hw);
                if (llen > 0 && g_log_fd >= 0) {
                    (void)write(g_log_fd, lbuf, (size_t)llen);
                }
            }
        }
    }
    return ret;
}

static int is_pc_relative(uint32_t insn) {
    // Reject adr/adrp, b/bl, b.cond, cbz/cbnz, tbz/tbnz, ldr (literal)
    if ((insn & 0x1f000000u) == 0x10000000u) return 1; // adr / adrp
    if ((insn & 0x7c000000u) == 0x14000000u) return 1; // b / bl
    if ((insn & 0xfe000000u) == 0x54000000u) return 1; // b.cond
    if ((insn & 0x7e000000u) == 0x34000000u) return 1; // cbz / cbnz
    if ((insn & 0x7e000000u) == 0x36000000u) return 1; // tbz / tbnz
    if ((insn & 0x3b000000u) == 0x18000000u) return 1; // ldr literal
    return 0;
}

__attribute__((constructor))
static void oneos_bl_hook_init(void) {
    // Only hook surfaceflinger; clear LD_PRELOAD so child processes never inherit it.
    void *sym = dlsym(RTLD_DEFAULT, SYM_NAME);
    if (!sym) return;
    unsetenv("LD_PRELOAD");
    g_log_fd = open(LOG_PATH, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    g_bl_fd = open(BL_PATH, O_WRONLY | O_CLOEXEC);
    if (g_bl_fd < 0) {
        hook_log("bl_hook: cannot open " BL_PATH "\n");
        return;
    }
    uint32_t *target = (uint32_t *)sym;
    for (int i = 0; i < 4; i++) {
        if (is_pc_relative(target[i])) {
            hook_log("bl_hook: pc-relative insn in prologue, aborting hook\n");
            return;
        }
    }
    long pg = sysconf(_SC_PAGESIZE);
    if (pg <= 0) pg = 4096;
    uint32_t *stub = (uint32_t *)mmap(NULL, (size_t)pg, PROT_READ | PROT_WRITE,
                                      MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (stub == MAP_FAILED) {
        hook_log("bl_hook: mmap stub failed\n");
        return;
    }
    uintptr_t tgt_pg  = (uintptr_t)target & ~(uintptr_t)(pg - 1);
    size_t tgt_len = (((uintptr_t)target + 16 - tgt_pg) + (size_t)pg - 1) & ~(size_t)(pg - 1);

    stub[0] = target[0];
    stub[1] = target[1];
    stub[2] = target[2];
    stub[3] = target[3];
    stub[4] = 0x58000050u; // ldr x16, #8
    stub[5] = 0xd61f0200u; // br x16
    uint64_t ret_addr = (uint64_t)((uintptr_t)target + 16);
    memcpy(&stub[6], &ret_addr, sizeof(ret_addr));
    __builtin___clear_cache((char *)stub, (char *)stub + 32);
    if (mprotect(stub, (size_t)pg, PROT_READ | PROT_EXEC) != 0) {
        hook_log("bl_hook: mprotect stub RX failed\n");
        munmap(stub, (size_t)pg);
        return;
    }
    g_orig_stub = stub;

    if (mprotect((void *)tgt_pg, tgt_len, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        hook_log("bl_hook: mprotect target RWX failed\n");
        return;
    }
    uint64_t hook_addr = (uint64_t)(uintptr_t)&hook_readFromParcel;
    target[0] = 0x58000050u; // ldr x16, #8
    target[1] = 0xd61f0200u; // br x16
    memcpy(&target[2], &hook_addr, sizeof(hook_addr));
    __builtin___clear_cache((char *)target, (char *)target + 16);
    (void)mprotect((void *)tgt_pg, tgt_len, PROT_READ | PROT_EXEC);

    int ffd = open(FLAG_PATH, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (ffd >= 0) {
        (void)write(ffd, "1\n", 2);
        close(ffd);
    }
    hook_log("bl_hook: installed on DisplayBrightness::readFromParcel (0ms native)\n");
}
