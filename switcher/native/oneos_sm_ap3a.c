/*
 * libo.so (oneos_sm_ap3a): transparent Binder ioctl() translator for running
 * Android 15 QPR1+ / 16 / 17 / 18 guests (AOSP or prebuilt OEM GSIs) on an
 * Android 15 QPR0 (AP3A, One UI 7) host servicemanager.
 *
 * Hooked into guest libbinder.so (64-bit and 32-bit) via a 14-byte in-place ELF
 * edit (DT_NEEDED libm.so -> libo.so, UND ioctl@LIBC -> unversioned ioct1).
 * libo.so itself links libm.so so transitive math symbols stay intact.
 *
 * Wire behavior:
 *   - Non-BINDER_WRITE_READ or handle != 0: direct syscall(__NR_ioctl), zero alloc.
 *   - Handle 0 with interface token "android.os.IServiceManager":
 *       Guest (QPR1+/16/17) -> Host (AP3A) code map:
 *         1 (getService)               -> 1
 *         2 (getService2)              -> 1 + wrap BR_REPLY IBinder into Service::ServiceWithMetadata
 *         3 (checkService)             -> 2
 *         4 (checkService2)            -> 2 + wrap BR_REPLY IBinder into Service::ServiceWithMetadata
 *         5..16 (addService..DebugInfo)-> 3..14
 *   - Wrapped BR_REPLY allocates a single heap buffer holding the AIDL Service union
 *     and shifted binder offsets (+16 bytes), tracks heap_ptr -> orig_kernel_ptr, and
 *     translates BC_FREE_BUFFER(heap_ptr) back to BC_FREE_BUFFER(orig_kernel_ptr).
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/syscall.h>
#include <unistd.h>
#include <linux/android/binder.h>

static int dbg_on(void) {
    static int cached = -1;
    if (cached < 0) cached = (getenv("ONEOS_SM_DEBUG") != NULL);
    return cached;
}

/* Detect guest IServiceManager layout once from libbinder.so's exported symbols:
 *   Layout 2 (Android 16/17/18): exports BpServiceManager::checkService2(...Service*)
 *     1=getService, 2=getService2*, 3=checkService, 4=checkService2*, 5..16 -> 3..14
 *   Layout 1 (Android 15 QPR1/QPR2): exports BpServiceManager::checkService(...Service*) without checkService2
 *     1=getService, 2=getService2*, 3=checkService*, 4..15 -> 3..14
 *   Layout 0: AP3A-native (no translation)
 */
static int detect_layout(void) {
    static int layout = -1;
    if (layout >= 0) return layout;
    if (dlsym(RTLD_DEFAULT,
              "_ZN7android2os16BpServiceManager13checkService2ERKNSt3__112basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEEPNS0_7ServiceE") != NULL) {
        layout = 2;
    } else if (dlsym(RTLD_DEFAULT,
                     "_ZN7android2os16BpServiceManager12checkServiceERKNSt3__112basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEEPNS0_7ServiceE") != NULL) {
        layout = 1;
    } else if (dlsym(RTLD_DEFAULT,
                     "_ZN7android2os16BpServiceManager11getService2ERKNSt3__112basic_stringIcNS2_11char_traitsIcEENS2_9allocatorIcEEEEPNS0_7ServiceE") != NULL) {
        layout = 1;
    } else {
        layout = 0;
    }
    if (dbg_on()) fprintf(stderr, "[libo] detected ISM layout=%d\n", layout);
    return layout;
}

static inline uint32_t translate_sm_code(uint32_t code, int *wrap_reply) {
    *wrap_reply = 0;
    int lay = detect_layout();
    if (lay == 2) {
        /* Android 16 / 17 / 18 */
        switch (code) {
            case 1: return 1;                  /* getService */
            case 2: *wrap_reply = 1; return 1; /* getService2 -> getService + wrap */
            case 3: return 2;                  /* checkService (IBinder) */
            case 4: *wrap_reply = 1; return 2; /* checkService2 -> checkService + wrap */
            case 5: case 6: case 7: case 8:
            case 9: case 10: case 11: case 12:
            case 13: case 14: case 15: case 16:
                return code - 2;               /* addService..getServiceDebugInfo -> 3..14 */
            default:
                return code;
        }
    } else if (lay == 1) {
        /* Android 15 QPR1 / QPR2 */
        switch (code) {
            case 1: return 1;                  /* getService */
            case 2: *wrap_reply = 1; return 1; /* getService2 -> getService + wrap */
            case 3: *wrap_reply = 1; return 2; /* checkService (Service) -> checkService + wrap */
            case 4: case 5: case 6: case 7:
            case 8: case 9: case 10: case 11:
            case 12: case 13: case 14: case 15:
                return code - 1;               /* addService..getServiceDebugInfo -> 3..14 */
            default:
                return code;
        }
    }
    return code;
}

/* UTF-16LE "android.os.IServiceManager" (26 chars = 52 bytes). */
static const uint16_t kIsmDesc[26] = {
    'a','n','d','r','o','i','d','.','o','s','.','I',
    'S','e','r','v','i','c','e','M','a','n','a','g','e','r'
};

static int is_ism_parcel(const void *buf, size_t len) {
    /* Kernel Parcel::writeInterfaceToken:
     *   [0..3]  strict_mode_policy
     *   [4..7]  work_source_uid
     *   [8..11] kHeader (SYSPROPS_HEADER / 'SYSH')
     *   [12..15] int32 str16_len == 26
     *   [16..67] UTF-16LE "android.os.IServiceManager"
     */
    if (!buf || len < 70) return 0;
    const uint8_t *p = (const uint8_t *)buf;
    int32_t slen = 0;
    memcpy(&slen, p + 12, 4);
    if (slen != 26) return 0;
    return memcmp(p + 16, kIsmDesc, sizeof(kIsmDesc)) == 0;
}

/* Map wrapped heap reply buffers back to kernel mmap'd binder buffers for BC_FREE_BUFFER. */
#define BUF_MAP_CAP 256
typedef struct {
    binder_uintptr_t fake_ptr;
    binder_uintptr_t orig_ptr;
} buf_entry_t;

static pthread_mutex_t g_buf_mu = PTHREAD_MUTEX_INITIALIZER;
static buf_entry_t g_buf_map[BUF_MAP_CAP];

static int buf_map_put(binder_uintptr_t fake_ptr, binder_uintptr_t orig_ptr) {
    pthread_mutex_lock(&g_buf_mu);
    for (int i = 0; i < BUF_MAP_CAP; i++) {
        if (g_buf_map[i].fake_ptr == 0) {
            g_buf_map[i].fake_ptr = fake_ptr;
            g_buf_map[i].orig_ptr = orig_ptr;
            pthread_mutex_unlock(&g_buf_mu);
            return 1;
        }
    }
    pthread_mutex_unlock(&g_buf_mu);
    return 0;
}

static int buf_map_take(binder_uintptr_t fake_ptr, binder_uintptr_t *orig_out) {
    if (fake_ptr == 0) return 0;
    pthread_mutex_lock(&g_buf_mu);
    for (int i = 0; i < BUF_MAP_CAP; i++) {
        if (g_buf_map[i].fake_ptr == fake_ptr) {
            *orig_out = g_buf_map[i].orig_ptr;
            g_buf_map[i].fake_ptr = 0;
            g_buf_map[i].orig_ptr = 0;
            pthread_mutex_unlock(&g_buf_mu);
            return 1;
        }
    }
    pthread_mutex_unlock(&g_buf_mu);
    return 0;
}

static int buf_map_has(binder_uintptr_t fake_ptr) {
    if (fake_ptr == 0) return 0;
    pthread_mutex_lock(&g_buf_mu);
    for (int i = 0; i < BUF_MAP_CAP; i++) {
        if (g_buf_map[i].fake_ptr == fake_ptr) {
            pthread_mutex_unlock(&g_buf_mu);
            return 1;
        }
    }
    pthread_mutex_unlock(&g_buf_mu);
    return 0;
}

/* Per-thread nested transaction stack (handles BR_TRANSACTION reentrancy safely). */
#define TX_STACK_CAP 64
static __thread uint8_t tls_tx_stack[TX_STACK_CAP];
static __thread int tls_tx_depth = 0;
static __thread int tls_wrap_active = 0;

static inline void tx_push(uint8_t wrap) {
    if (tls_tx_depth < TX_STACK_CAP) {
        tls_tx_stack[tls_tx_depth] = wrap;
    }
    tls_tx_depth++;
    if (wrap) tls_wrap_active++;
}

static inline uint8_t tx_pop(void) {
    if (tls_tx_depth <= 0) return 0;
    tls_tx_depth--;
    uint8_t wrap = (tls_tx_depth < TX_STACK_CAP) ? tls_tx_stack[tls_tx_depth] : 0;
    if (wrap && tls_wrap_active > 0) tls_wrap_active--;
    return wrap;
}

static inline int raw_ioctl(int fd, unsigned long req, void *arg) {
    return (int)syscall(__NR_ioctl, fd, req, arg);
}

static void wrap_br_reply(struct binder_transaction_data *tr) {
    if (tr->data_size < 4 || tr->data.ptr.buffer == 0) return;
    const uint8_t *orig_data = (const uint8_t *)(uintptr_t)tr->data.ptr.buffer;
    int32_t status = 0;
    memcpy(&status, orig_data, 4);
    if (status != 0) return; /* Exception parcel: pass through unchanged. */

    size_t payload_len = (size_t)tr->data_size - 4;
    size_t new_data_size = 24 + payload_len;
    size_t offs_size = (size_t)tr->offsets_size;
    size_t aligned_data = (new_data_size + 7u) & ~7u;

    uint8_t *blk = (uint8_t *)malloc(aligned_data + offs_size);
    if (!blk) return;

    int32_t hdr[5];
    hdr[0] = 0;                              /* AIDL Status::EX_NONE */
    hdr[1] = 1;                              /* Service parcelable non-null */
    hdr[2] = 0;                              /* Service::Tag::serviceWithMetadata */
    hdr[3] = 1;                              /* ServiceWithMetadata parcelable non-null */
    hdr[4] = (int32_t)(4 + payload_len + 4); /* ServiceWithMetadata parcelable size */
    memcpy(blk, hdr, 20);
    if (payload_len > 0) {
        memcpy(blk + 20, orig_data + 4, payload_len);
    }
    int32_t is_lazy = 0;
    memcpy(blk + 20 + payload_len, &is_lazy, 4);

    binder_uintptr_t new_offs_ptr = 0;
    if (offs_size > 0 && tr->data.ptr.offsets != 0) {
        const binder_size_t *orig_offs = (const binder_size_t *)(uintptr_t)tr->data.ptr.offsets;
        binder_size_t *new_offs = (binder_size_t *)(blk + aligned_data);
        size_t n = offs_size / sizeof(binder_size_t);
        for (size_t i = 0; i < n; i++) {
            new_offs[i] = orig_offs[i] + 16;
        }
        new_offs_ptr = (binder_uintptr_t)(uintptr_t)new_offs;
    }

    binder_uintptr_t fake_ptr = (binder_uintptr_t)(uintptr_t)blk;
    if (!buf_map_put(fake_ptr, tr->data.ptr.buffer)) {
        free(blk);
        return;
    }

    tr->data.ptr.buffer = fake_ptr;
    tr->data_size = (binder_size_t)new_data_size;
    tr->data.ptr.offsets = new_offs_ptr;
    tr->offsets_size = (binder_size_t)offs_size;
}

static void process_read_buffer(struct binder_write_read *bwr) {
    if (bwr->read_consumed == 0 || bwr->read_buffer == 0) return;
    if (tls_tx_depth <= 0) return;

    uint8_t *buf = (uint8_t *)(uintptr_t)bwr->read_buffer;
    size_t pos = 0;
    size_t end = (size_t)bwr->read_consumed;
    while (pos + 4 <= end) {
        uint32_t cmd = 0;
        memcpy(&cmd, buf + pos, 4);
        size_t sz = _IOC_SIZE(cmd);
        if (pos + 4 + sz > end) break;
        if (cmd == BR_REPLY && sz >= sizeof(struct binder_transaction_data)) {
            uint8_t wrap = tx_pop();
            if (wrap) {
                struct binder_transaction_data tr;
                memcpy(&tr, buf + pos + 4, sizeof(tr));
                if (dbg_on()) {
                    const uint32_t *rw = (const uint32_t *)(uintptr_t)tr.data.ptr.buffer;
                    fprintf(stderr, "[libo] REPLY wrap dsz=%llu osz=%llu rw0=%08x rw1=%08x\n",
                            (unsigned long long)tr.data_size, (unsigned long long)tr.offsets_size,
                            tr.data_size >= 4 ? rw[0] : 0, tr.data_size >= 8 ? rw[1] : 0);
                }
                wrap_br_reply(&tr);
                memcpy(buf + pos + 4, &tr, sizeof(tr));
            }
        } else if (cmd == BR_FAILED_REPLY || cmd == BR_DEAD_REPLY) {
            (void)tx_pop();
        }
        pos += 4 + sz;
    }
}

/* Exported as 5-byte "ioct1" to replace libbinder.so's "ioctl@LIBC" PLT slot in-place. */
__attribute__((visibility("default")))
int ioct1(int fd, int req, ...) {
    va_list ap;
    va_start(ap, req);
    void *arg = va_arg(ap, void *);
    va_end(ap);

    if ((unsigned long)(uint32_t)req != (unsigned long)BINDER_WRITE_READ || !arg) {
        return raw_ioctl(fd, (unsigned long)(uint32_t)req, arg);
    }
    if (dbg_on()) {
        struct binder_write_read *dbwr = (struct binder_write_read *)arg;
        fprintf(stderr, "[libo] BWR wsize=%llu rsize=%llu\n",
                (unsigned long long)dbwr->write_size, (unsigned long long)dbwr->read_size);
    }

    struct binder_write_read *bwr = (struct binder_write_read *)arg;
    size_t wsize = (size_t)bwr->write_size;
    const uint8_t *wbuf = (const uint8_t *)(uintptr_t)bwr->write_buffer;

    /* Fast scan: check if write_buffer has any handle-0 ISM transaction or tracked BC_FREE_BUFFER. */
    int need_rewrite = 0;
    int pushed_count = 0;
    if (wsize >= 4 && wbuf) {
        size_t pos = 0;
        while (pos + 4 <= wsize) {
            uint32_t cmd = 0;
            memcpy(&cmd, wbuf + pos, 4);
            size_t sz = _IOC_SIZE(cmd);
            if (pos + 4 + sz > wsize) break;
            if ((cmd == BC_TRANSACTION || cmd == BC_TRANSACTION_SG) &&
                sz >= sizeof(struct binder_transaction_data)) {
                struct binder_transaction_data tr;
                memcpy(&tr, wbuf + pos + 4, sizeof(tr));
                if (dbg_on() && tr.target.handle == 0) {
                    const uint32_t *dw = (const uint32_t *)(uintptr_t)tr.data.ptr.buffer;
                    fprintf(stderr, "[libo] TX h=0 code=%u flags=0x%x dsz=%llu ism=%d dw=[%08x %08x %08x %08x %08x]\n",
                            tr.code, tr.flags, (unsigned long long)tr.data_size,
                            is_ism_parcel((const void *)(uintptr_t)tr.data.ptr.buffer, (size_t)tr.data_size),
                            tr.data_size >= 4 ? dw[0] : 0, tr.data_size >= 8 ? dw[1] : 0,
                            tr.data_size >= 12 ? dw[2] : 0, tr.data_size >= 16 ? dw[3] : 0,
                            tr.data_size >= 20 ? dw[4] : 0);
                }
                if (!(tr.flags & TF_ONE_WAY)) {
                    int wrap = 0;
                    if (tr.target.handle == 0 && tr.code >= 2 && tr.code <= 16 &&
                        is_ism_parcel((const void *)(uintptr_t)tr.data.ptr.buffer,
                                      (size_t)tr.data_size)) {
                        (void)translate_sm_code(tr.code, &wrap);
                        need_rewrite = 1;
                    }
                    tx_push((uint8_t)wrap);
                    pushed_count++;
                } else if (tr.target.handle == 0 && tr.code >= 2 && tr.code <= 16 &&
                           is_ism_parcel((const void *)(uintptr_t)tr.data.ptr.buffer,
                                         (size_t)tr.data_size)) {
                    need_rewrite = 1;
                }
            } else if (cmd == BC_FREE_BUFFER && sz == sizeof(binder_uintptr_t)) {
                binder_uintptr_t ptr = 0;
                memcpy(&ptr, wbuf + pos + 4, sizeof(ptr));
                if (buf_map_has(ptr)) need_rewrite = 1;
            }
            pos += 4 + sz;
        }
    }

    if (!need_rewrite) {
        int rc = raw_ioctl(fd, (unsigned long)(uint32_t)req, arg);
        if (rc < 0) {
            while (pushed_count-- > 0) (void)tx_pop();
            return rc;
        }
        if (tls_tx_depth > 0) process_read_buffer(bwr);
        return rc;
    }

    /* Copy write_buffer into a scratch buffer so caller's const buffer is never modified. */
    uint8_t stack_buf[512];
    uint8_t *wcopy = (wsize <= sizeof(stack_buf)) ? stack_buf : (uint8_t *)malloc(wsize);
    if (!wcopy) {
        while (pushed_count-- > 0) (void)tx_pop();
        errno = ENOMEM;
        return -1;
    }
    memcpy(wcopy, wbuf, wsize);

    void *to_free[16];
    int n_free = 0;
    size_t pos = 0;
    while (pos + 4 <= wsize) {
        uint32_t cmd = 0;
        memcpy(&cmd, wcopy + pos, 4);
        size_t sz = _IOC_SIZE(cmd);
        if (pos + 4 + sz > wsize) break;
        if ((cmd == BC_TRANSACTION || cmd == BC_TRANSACTION_SG) &&
            sz >= sizeof(struct binder_transaction_data)) {
            struct binder_transaction_data tr;
            memcpy(&tr, wcopy + pos + 4, sizeof(tr));
            if (tr.target.handle == 0 && tr.code >= 2 && tr.code <= 16 &&
                is_ism_parcel((const void *)(uintptr_t)tr.data.ptr.buffer,
                              (size_t)tr.data_size)) {
                int wrap = 0;
                tr.code = translate_sm_code(tr.code, &wrap);
                memcpy(wcopy + pos + 4, &tr, sizeof(tr));
            }
        } else if (cmd == BC_FREE_BUFFER && sz == sizeof(binder_uintptr_t)) {
            binder_uintptr_t fake_ptr = 0, orig_ptr = 0;
            memcpy(&fake_ptr, wcopy + pos + 4, sizeof(fake_ptr));
            if (buf_map_take(fake_ptr, &orig_ptr)) {
                memcpy(wcopy + pos + 4, &orig_ptr, sizeof(orig_ptr));
                if (n_free < 16) to_free[n_free++] = (void *)(uintptr_t)fake_ptr;
            }
        }
        pos += 4 + sz;
    }

    struct binder_write_read local_bwr = *bwr;
    local_bwr.write_buffer = (binder_uintptr_t)(uintptr_t)wcopy;

    int rc = raw_ioctl(fd, (unsigned long)(uint32_t)req, &local_bwr);
    int saved_errno = errno;

    bwr->write_consumed = local_bwr.write_consumed;
    bwr->read_consumed = local_bwr.read_consumed;

    if (wcopy != stack_buf) free(wcopy);
    for (int i = 0; i < n_free; i++) free(to_free[i]);

    if (rc < 0) {
        while (pushed_count-- > 0) (void)tx_pop();
        errno = saved_errno;
        return rc;
    }
    if (tls_tx_depth > 0) process_read_buffer(bwr);
    return rc;
}
