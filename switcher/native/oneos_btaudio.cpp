// oneos_btaudio: Bluetooth audio for a guest on a Galaxy that serves only
// Samsung's Bluetooth audio HAL.
//
// The SM8750 and older Galaxies (S25, S24, S23, Z Fold7, Z Flip7/5, A5x) register
// only vendor.samsung.hardware.bluetooth.audio.ISehBluetoothAudioProviderFactory,
// not Android's android.hardware.bluetooth.audio.IBluetoothAudioProviderFactory,
// so a guest's Bluetooth stack finds no audio HAL: devices connect and the sound
// stays on the phone speaker (0.4.32 reports: S24 Ultra, S25 Ultra, A57).
//
// Samsung's interface is Android's version 2 under other names (read from One
// UI's libbluetooth_jni.so, which has the Seh client stubs): the same
// transaction codes (factory 1-2, provider 1-6, port 1-7), the same SessionType,
// PcmConfiguration, PresentationPosition and LatencyMode, and the same
// android.hardware.audio.common metadata. Two differences: the port has an 8th
// method, sehGetAudioConfiguration, and the codec unions (CodecConfiguration.
// CodecSpecific, CodecCapabilities.Capabilities) have Samsung's SSC at tag 6,
// so Android's vendor (6) and opus (7) are Samsung's 7 and 8.
//
// This process registers Android's factory and forwards every call to
// Samsung's with the parcel copied as it is, under the other interface name:
//   factory 1 getProviderCapabilities: SSC entries dropped, tags 7/8 -> 6/7
//   factory 2 openProvider: the provider wrapped
//   provider 2 startSession: the guest's port wrapped (as Samsung's port, VINTF
//     stability so the vendor HAL may call it), codec tags 6/7 -> 7/8
//   provider 5 updateAudioConfiguration: codec tags 6/7 -> 7/8
//   port 8 sehGetAudioConfiguration: the configuration of the last start or update
// It answers version 2 for Android's interfaces, so the guest's stack never asks
// for the version 4 methods Samsung does not have.
//
// The guest's stack asks servicemanager AServiceManager_isDeclared() before it
// looks for the factory, so the session also declares the instance in the
// device manifest (oneos_switch.sh, ONEOS_GUEST_BT_AUDIO_BRIDGE).
//
// Usage: oneos_btaudio            serve (until killed)
//        oneos_btaudio --hidl     bridge Samsung's HIDL 2.0/2.1 factory (/dev/hwbinder) to AIDL v2
//        oneos_btaudio --declared NAME   print 1 if servicemanager has NAME declared
//        oneos_btaudio --check     print what this phone has
//        oneos_btaudio --loop      a test bridge from Android's factory to itself (.../oneostest)
//        oneos_btaudio --client NAME   the first calls a guest's stack makes, against NAME
#include <android/binder_ibinder.h>
#include <android/binder_parcel.h>
#include <android/binder_status.h>
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/android/binder.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

#include <condition_variable>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace {

const char* kTag = "OneOSBtAudio";
const char* kAospFactoryName = "android.hardware.bluetooth.audio.IBluetoothAudioProviderFactory/default";
const char* kSehFactoryName = "vendor.samsung.hardware.bluetooth.audio.ISehBluetoothAudioProviderFactory/default";

const char* kAospFactory = "android.hardware.bluetooth.audio.IBluetoothAudioProviderFactory";
const char* kAospProvider = "android.hardware.bluetooth.audio.IBluetoothAudioProvider";
const char* kAospPort = "android.hardware.bluetooth.audio.IBluetoothAudioPort";
const char* kSehFactory = "vendor.samsung.hardware.bluetooth.audio.ISehBluetoothAudioProviderFactory";
const char* kSehProvider = "vendor.samsung.hardware.bluetooth.audio.ISehBluetoothAudioProvider";
const char* kSehPort = "vendor.samsung.hardware.bluetooth.audio.ISehBluetoothAudioPort";

// --loop (a test on a phone that has Android's HAL): the "Samsung" side is
// Android's own factory, codec tags are left as they are, and the bridge
// registers as .../oneostest, which nothing but --client uses.
bool gLoop = false;
bool gWatchReplacements = false;
const char* kLoopName = "android.hardware.bluetooth.audio.IBluetoothAudioProviderFactory/oneostest";

// android.hardware.bluetooth.audio version 2 (aidl_api/.../2/.hash): Samsung's
// interface matches it, so the guest's stack is told this one.
const int32_t kAospVersion = 2;
const char* kAospHash = "b82d5b9f717bbf63bef774ee8f72572065ca61ce";
// What One UI's BnSehBluetoothAudioPort answers.
const int32_t kSehPortVersion = 2;

const transaction_code_t kGetInterfaceVersion = FIRST_CALL_TRANSACTION + 16777214;
const transaction_code_t kGetInterfaceHash = FIRST_CALL_TRANSACTION + 16777213;

void logf(const char* fmt, ...) {
    va_list a, b;
    va_start(a, fmt);
    va_copy(b, a);
    __android_log_vprint(ANDROID_LOG_INFO, kTag, fmt, a);
    vfprintf(stderr, fmt, b);
    fputc('\n', stderr);
    va_end(b);
    va_end(a);
}

// Not in the NDK headers (LL-NDK / platform), but exported by every
// libbinder_ndk.so since Android 12.
struct Platform {
    AIBinder* (*checkService)(const char*) = nullptr;
    binder_exception_t (*addService)(AIBinder*, const char*) = nullptr;
    bool (*isDeclared)(const char*) = nullptr;
    void* (*registerForServiceNotifications)(const char*, void (*)(const char*, AIBinder*, void*), void*) = nullptr;
    void (*markVintf)(AIBinder*) = nullptr;
    bool (*setThreads)(uint32_t) = nullptr;
    void (*startPool)() = nullptr;
    void (*joinPool)() = nullptr;
    bool load() {
        void* h = dlopen("libbinder_ndk.so", RTLD_NOW);
        if (!h) return false;
        checkService = reinterpret_cast<decltype(checkService)>(dlsym(h, "AServiceManager_checkService"));
        addService = reinterpret_cast<decltype(addService)>(dlsym(h, "AServiceManager_addService"));
        isDeclared = reinterpret_cast<decltype(isDeclared)>(dlsym(h, "AServiceManager_isDeclared"));
        registerForServiceNotifications = reinterpret_cast<decltype(registerForServiceNotifications)>(
                dlsym(h, "AServiceManager_registerForServiceNotifications"));
        markVintf = reinterpret_cast<decltype(markVintf)>(dlsym(h, "AIBinder_markVintfStability"));
        setThreads = reinterpret_cast<decltype(setThreads)>(dlsym(h, "ABinderProcess_setThreadPoolMaxThreadCount"));
        startPool = reinterpret_cast<decltype(startPool)>(dlsym(h, "ABinderProcess_startThreadPool"));
        joinPool = reinterpret_cast<decltype(joinPool)>(dlsym(h, "ABinderProcess_joinThreadPool"));
        return checkService && addService && isDeclared && markVintf && setThreads && startPool && joinPool;
    }
} P;

struct FactoryWatch {
    std::mutex mutex;
    std::condition_variable changed;
    bool replaced = false;
};

void onFactoryRegistration(const char*, AIBinder* registered, void* cookie) {
    auto* watch = static_cast<FactoryWatch*>(cookie);
    // The bridge is local. A remote binder means another process took the name.
    // Do not call servicemanager here: its notification lock is held in callback.
    const bool remote = AIBinder_isRemote(registered);
    AIBinder_decStrong(registered);  // the callback transfers ownership
    if (remote) {
        {
            std::lock_guard<std::mutex> lock(watch->mutex);
            watch->replaced = true;
        }
        watch->changed.notify_one();
    }
}

AIBinder_Class* gAospFactoryCls;
AIBinder_Class* gAospProviderCls;
AIBinder_Class* gAospPortCls;  // client side: the guest's port
AIBinder_Class* gSehFactoryCls;  // client side
AIBinder_Class* gSehProviderCls;  // client side
AIBinder_Class* gSehPortCls;

AIBinder* gSehFactory;

// The configuration of a session, as Samsung's parcel (for sehGetAudioConfiguration).
struct Session {
    std::mutex m;
    AParcel* config = nullptr;  // owned
    ~Session() {
        if (config) AParcel_delete(config);
    }
};

struct ProviderData {
    AIBinder* seh;  // strong ref held
    int32_t type = -1;  // the SessionType it was opened for (1 software A2DP, 2 offload A2DP, ...)
    std::shared_ptr<Session> session = std::make_shared<Session>();
};

struct PortData {
    AIBinder* aosp;  // the guest's IBluetoothAudioPort, strong ref held
    std::shared_ptr<Session> session;
};

// Android's codec tags -> Samsung's (CodecSpecific / Capabilities unions).
int32_t codecTagToSeh(int32_t t) { return !gLoop && t >= 6 ? t + 1 : t; }

binder_status_t writeOkStatus(AParcel* out) {
    AStatus* ok = AStatus_newOk();
    binder_status_t st = AParcel_writeStatusHeader(out, ok);
    AStatus_delete(ok);
    return st;
}

binder_status_t copyRest(const AParcel* in, AParcel* to, int32_t from) {
    int32_t end = AParcel_getDataSize(in);
    if (end <= from) return STATUS_OK;
    return AParcel_appendFrom(in, to, from, end - from);
}

// Sends `code` to `target` with the argument bytes of `in` from `from` on and
// copies the whole reply (status header included) into `out`.
binder_status_t forward(AIBinder* target, transaction_code_t code, const AParcel* in, int32_t from, AParcel* out) {
    AParcel* req = nullptr;
    binder_status_t st = AIBinder_prepareTransaction(target, &req);
    if (st != STATUS_OK) return st;
    st = copyRest(in, req, from);
    if (st != STATUS_OK) {
        AParcel_delete(req);
        return st;
    }
    AParcel* rep = nullptr;
    st = AIBinder_transact(target, code, &req, &rep, 0);
    if (st != STATUS_OK) return st;
    st = AParcel_appendFrom(rep, out, 0, AParcel_getDataSize(rep));
    AParcel_delete(rep);
    return st;
}

// Reads the header of a parcelable or union written as a value: the non-null
// marker, and for a union its tag, the member's marker and the member's size
// (a parcelable member starts with its size, which counts itself). Fills the
// extent of the whole value. One shape for an argument, a vector element and a
// union member: [1] [tag] [1] [size] fields...
struct Value {
    int32_t start = 0, end = 0;
    int32_t tag = -1;
    int32_t member = -1;  // where the member's size is, or -1 (null)
};
binder_status_t readUnionValue(const AParcel* p, Value* v) {
    v->start = AParcel_getDataPosition(p);
    int32_t marker = 0, inner = 0, size = 0;
    if (AParcel_readInt32(p, &marker) != STATUS_OK) return STATUS_BAD_VALUE;
    if (marker == 0) {  // null
        v->end = AParcel_getDataPosition(p);
        return STATUS_OK;
    }
    if (AParcel_readInt32(p, &v->tag) != STATUS_OK || AParcel_readInt32(p, &inner) != STATUS_OK) return STATUS_BAD_VALUE;
    if (inner == 0) {  // a null member
        v->end = AParcel_getDataPosition(p);
        return STATUS_OK;
    }
    v->member = AParcel_getDataPosition(p);
    if (AParcel_readInt32(p, &size) != STATUS_OK || size < 4) return STATUS_BAD_VALUE;
    v->end = v->member + size;
    if (v->end > AParcel_getDataSize(p)) return STATUS_BAD_VALUE;
    return AParcel_setDataPosition(p, v->end);
}

// Copies an AudioConfiguration from `in` (at its current position, which it
// leaves after the value) to `to`, Android's codec tags made Samsung's.
binder_status_t copyAudioConfiguration(const AParcel* in, AParcel* to) {
    Value v;
    binder_status_t st = readUnionValue(in, &v);
    if (st != STATUS_OK) return st;
    int32_t start = v.start, end = v.end, ps = v.member;
    // a2dpConfig: CodecConfiguration {size, codecType, encodedAudioBitrate,
    // peerMtu, isScmstEnabled, CodecSpecific config: [1] [tag] ...}
    if (v.tag == 1 && ps >= 0 && end - ps >= 28) {
        int32_t tagPos = ps + 24;
        AParcel_setDataPosition(in, tagPos);
        int32_t inner = 0;
        AParcel_readInt32(in, &inner);
        int32_t mapped = codecTagToSeh(inner);
        st = AParcel_appendFrom(in, to, start, tagPos - start);
        if (st == STATUS_OK) st = AParcel_writeInt32(to, mapped);
        if (st == STATUS_OK) st = AParcel_appendFrom(in, to, tagPos + 4, end - tagPos - 4);
    } else {
        st = AParcel_appendFrom(in, to, start, end - start);
    }
    AParcel_setDataPosition(in, end);
    return st;
}

void saveConfig(const std::shared_ptr<Session>& s, const AParcel* in, int32_t from) {
    AParcel* p = AParcel_create();
    AParcel_setDataPosition(in, from);
    if (copyAudioConfiguration(in, p) != STATUS_OK) {
        AParcel_delete(p);
        return;
    }
    std::lock_guard<std::mutex> l(s->m);
    if (s->config) AParcel_delete(s->config);
    s->config = p;
}

void* onCreatePass(void* args) { return args; }
void onDestroyNothing(void*) {}
binder_status_t onTransactNone(AIBinder*, transaction_code_t, const AParcel*, AParcel*) {
    return STATUS_UNKNOWN_TRANSACTION;
}

binder_status_t answerMeta(transaction_code_t code, AParcel* out, int32_t version, const char* hash) {
    binder_status_t st = writeOkStatus(out);
    if (st != STATUS_OK) return st;
    if (code == kGetInterfaceVersion) return AParcel_writeInt32(out, version);
    return AParcel_writeString(out, hash, strlen(hash));
}

// ---- Samsung's port, served to the vendor HAL for the guest's port ----

void portDestroy(void* d) {
    auto* pd = static_cast<PortData*>(d);
    AIBinder_decStrong(pd->aosp);
    delete pd;
}

binder_status_t portTransact(AIBinder* self, transaction_code_t code, const AParcel* in, AParcel* out) {
    auto* pd = static_cast<PortData*>(AIBinder_getUserData(self));
    if (code == kGetInterfaceVersion || code == kGetInterfaceHash)
        return answerMeta(code, out, kSehPortVersion, "notfrozen");
    if (code == FIRST_CALL_TRANSACTION + 7) {  // sehGetAudioConfiguration
        std::lock_guard<std::mutex> l(pd->session->m);
        if (!pd->session->config) return STATUS_FAILED_TRANSACTION;
        binder_status_t st = writeOkStatus(out);
        if (st != STATUS_OK) return st;
        return AParcel_appendFrom(pd->session->config, out, 0, AParcel_getDataSize(pd->session->config));
    }
    if (code < FIRST_CALL_TRANSACTION || code > FIRST_CALL_TRANSACTION + 6) return STATUS_UNKNOWN_TRANSACTION;
    return forward(pd->aosp, code, in, AParcel_getDataPosition(in), out);
}

// ---- Android's provider, served to the guest ----

void providerDestroy(void* d) {
    auto* pd = static_cast<ProviderData*>(d);
    AIBinder_decStrong(pd->seh);
    delete pd;
}

binder_status_t providerTransact(AIBinder* self, transaction_code_t code, const AParcel* in, AParcel* out) {
    auto* pd = static_cast<ProviderData*>(AIBinder_getUserData(self));
    if (code == kGetInterfaceVersion || code == kGetInterfaceHash)
        return answerMeta(code, out, kAospVersion, kAospHash);
    switch (code - FIRST_CALL_TRANSACTION) {
        case 2:  // streamStarted
        case 3:  // streamSuspended
            logf("%s (session type %d)", code - FIRST_CALL_TRANSACTION == 2 ? "streamStarted" : "streamSuspended", pd->type);
            return forward(pd->seh, code, in, AParcel_getDataPosition(in), out);
        case 0:  // endSession
        case 5:  // setLowLatencyModeAllowed
            return forward(pd->seh, code, in, AParcel_getDataPosition(in), out);
        case 1: {  // startSession(port, AudioConfiguration, LatencyMode[])
            AIBinder* guestPort = nullptr;
            binder_status_t st = AParcel_readStrongBinder(in, &guestPort);
            if (st != STATUS_OK || !guestPort) return st != STATUS_OK ? st : STATUS_UNEXPECTED_NULL;
            if (!AIBinder_associateClass(guestPort, gAospPortCls)) {
                AIBinder_decStrong(guestPort);
                return STATUS_BAD_TYPE;
            }
            auto* portData = new PortData{guestPort, pd->session};  // takes the ref
            AIBinder* sehPort = AIBinder_new(gSehPortCls, portData);
            P.markVintf(sehPort);
            int32_t cfgPos = AParcel_getDataPosition(in);
            saveConfig(pd->session, in, cfgPos);
            AParcel_setDataPosition(in, cfgPos);

            AParcel* req = nullptr;
            st = AIBinder_prepareTransaction(pd->seh, &req);
            if (st == STATUS_OK) st = AParcel_writeStrongBinder(req, sehPort);
            AIBinder_decStrong(sehPort);  // the parcel holds it now
            if (st == STATUS_OK) st = copyAudioConfiguration(in, req);
            if (st == STATUS_OK) st = copyRest(in, req, AParcel_getDataPosition(in));
            if (st != STATUS_OK) {
                if (req) AParcel_delete(req);
                return st;
            }
            AParcel* rep = nullptr;
            st = AIBinder_transact(pd->seh, code, &req, &rep, 0);
            if (st != STATUS_OK) {
                logf("startSession: Samsung's provider failed: %d", st);
                return st;
            }
            st = AParcel_appendFrom(rep, out, 0, AParcel_getDataSize(rep));
            AParcel_delete(rep);
            logf("startSession forwarded (session type %d)", pd->type);
            return st;
        }
        case 4: {  // updateAudioConfiguration(AudioConfiguration)
            int32_t cfgPos = AParcel_getDataPosition(in);
            saveConfig(pd->session, in, cfgPos);
            AParcel_setDataPosition(in, cfgPos);
            AParcel* req = nullptr;
            binder_status_t st = AIBinder_prepareTransaction(pd->seh, &req);
            if (st == STATUS_OK) st = copyAudioConfiguration(in, req);
            if (st != STATUS_OK) {
                if (req) AParcel_delete(req);
                return st;
            }
            AParcel* rep = nullptr;
            st = AIBinder_transact(pd->seh, code, &req, &rep, 0);
            if (st != STATUS_OK) return st;
            st = AParcel_appendFrom(rep, out, 0, AParcel_getDataSize(rep));
            AParcel_delete(rep);
            return st;
        }
        default:
            return STATUS_UNKNOWN_TRANSACTION;
    }
}

// ---- Android's factory, served to the guest ----

// getProviderCapabilities reply: Samsung's AudioCapabilities[] made Android's:
// SSC codec entries dropped, codec tags 7/8 -> 6/7, unknown union members dropped.
binder_status_t translateCapabilities(const AParcel* rep, AParcel* out) {
    AStatus* status = nullptr;
    binder_status_t st = AParcel_readStatusHeader(rep, &status);
    if (st != STATUS_OK) return st;
    bool ok = AStatus_isOk(status);
    AStatus_delete(status);
    if (!ok) return AParcel_appendFrom(rep, out, 0, AParcel_getDataSize(rep));
    int32_t n = 0;
    if (AParcel_readInt32(rep, &n) != STATUS_OK) return STATUS_BAD_VALUE;
    struct Elem { int32_t start, end, tagPos, tag; };
    std::vector<Elem> keep;
    for (int32_t i = 0; i < n; i++) {
        Value v;
        if (readUnionValue(rep, &v) != STATUS_OK) return STATUS_BAD_VALUE;
        if (v.tag > 2) continue;  // not one of Android's
        int32_t end = v.end, ps = v.member;
        Elem e{v.start, end, -1, 0};
        // a2dpCapabilities: CodecCapabilities {size, codecType, Capabilities: [1] [tag] ...}
        if (v.tag == 1 && ps >= 0 && end - ps >= 16) {
            e.tagPos = ps + 12;
            AParcel_setDataPosition(rep, e.tagPos);
            AParcel_readInt32(rep, &e.tag);
            AParcel_setDataPosition(rep, end);
            if (!gLoop) {
                if (e.tag == 6) continue;  // Samsung's SSC
                if (e.tag > 6) e.tag -= 1;
            }
        }
        keep.push_back(e);
    }
    st = writeOkStatus(out);
    if (st == STATUS_OK) st = AParcel_writeInt32(out, static_cast<int32_t>(keep.size()));
    for (const Elem& e : keep) {
        if (st != STATUS_OK) break;
        if (e.tagPos < 0) {
            st = AParcel_appendFrom(rep, out, e.start, e.end - e.start);
            continue;
        }
        st = AParcel_appendFrom(rep, out, e.start, e.tagPos - e.start);
        if (st == STATUS_OK) st = AParcel_writeInt32(out, e.tag);
        if (st == STATUS_OK) st = AParcel_appendFrom(rep, out, e.tagPos + 4, e.end - e.tagPos - 4);
    }
    if (n != static_cast<int32_t>(keep.size()))
        logf("capabilities: %d of Samsung's %d entries passed on", static_cast<int>(keep.size()), n);
    return st;
}

// A strong reference, released at the end of the scope.
struct Ref {
    AIBinder* b;
    ~Ref() {
        if (b) AIBinder_decStrong(b);
    }
};

// Samsung's factory, fetched again after its process (the audio HAL) died.
// The caller gets its own reference.
std::mutex gFactoryLock;
AIBinder* sehFactory() {
    std::lock_guard<std::mutex> l(gFactoryLock);
    if (!AIBinder_isAlive(gSehFactory)) {
        AIBinder* f = P.checkService(kSehFactoryName);
        if (f && AIBinder_associateClass(f, gSehFactoryCls)) {
            AIBinder_decStrong(gSehFactory);
            gSehFactory = f;
            logf("Samsung's factory fetched again (its process restarted)");
        } else if (f) {
            AIBinder_decStrong(f);
        }
    }
    AIBinder_incStrong(gSehFactory);  // the dead one if none came back: the call fails as it would have
    return gSehFactory;
}

binder_status_t factoryTransact(AIBinder*, transaction_code_t code, const AParcel* in, AParcel* out) {
    if (code == kGetInterfaceVersion || code == kGetInterfaceHash)
        return answerMeta(code, out, kAospVersion, kAospHash);
    Ref sehRef{sehFactory()};
    AIBinder* seh = sehRef.b;
    if (code == FIRST_CALL_TRANSACTION) {  // getProviderCapabilities(SessionType)
        AParcel* req = nullptr;
        binder_status_t st = AIBinder_prepareTransaction(seh, &req);
        if (st != STATUS_OK) return st;
        st = copyRest(in, req, AParcel_getDataPosition(in));
        if (st != STATUS_OK) {
            AParcel_delete(req);
            return st;
        }
        AParcel* rep = nullptr;
        st = AIBinder_transact(seh, code, &req, &rep, 0);
        if (st != STATUS_OK) return st;
        st = translateCapabilities(rep, out);
        AParcel_delete(rep);
        return st;
    }
    if (code == FIRST_CALL_TRANSACTION + 1) {  // openProvider(SessionType)
        int32_t sessionType = -1;
        int32_t pos = AParcel_getDataPosition(in);
        AParcel_readInt32(in, &sessionType);
        AParcel* req = nullptr;
        binder_status_t st = AIBinder_prepareTransaction(seh, &req);
        if (st != STATUS_OK) return st;
        st = copyRest(in, req, pos);
        if (st != STATUS_OK) {
            AParcel_delete(req);
            return st;
        }
        AParcel* rep = nullptr;
        st = AIBinder_transact(seh, code, &req, &rep, 0);
        if (st != STATUS_OK) return st;
        AStatus* status = nullptr;
        st = AParcel_readStatusHeader(rep, &status);
        if (st != STATUS_OK) {
            AParcel_delete(rep);
            return st;
        }
        if (!AStatus_isOk(status)) {
            const char* why = AStatus_getDescription(status);
            logf("openProvider(session type %d): Samsung's factory refused: %s", sessionType, why);
            AStatus_deleteDescription(why);
            AStatus_delete(status);
            st = AParcel_appendFrom(rep, out, 0, AParcel_getDataSize(rep));
            AParcel_delete(rep);
            return st;
        }
        AStatus_delete(status);
        AIBinder* prov = nullptr;
        st = AParcel_readStrongBinder(rep, &prov);
        AParcel_delete(rep);
        if (st != STATUS_OK) return st;
        AIBinder* mine = nullptr;
        if (prov) {
            if (!AIBinder_associateClass(prov, gSehProviderCls)) {
                AIBinder_decStrong(prov);
                return STATUS_BAD_TYPE;
            }
            auto* data = new ProviderData{prov};
            data->type = sessionType;
            mine = AIBinder_new(gAospProviderCls, data);
        }
        logf("openProvider(session type %d): %s", sessionType, prov ? "Samsung's provider" : "none");
        st = writeOkStatus(out);
        if (st == STATUS_OK) st = AParcel_writeStrongBinder(out, mine);
        if (mine) AIBinder_decStrong(mine);
        return st;
    }
    return STATUS_UNKNOWN_TRANSACTION;
}

void defineClasses() {
    gAospFactoryCls = AIBinder_Class_define(kAospFactory, onCreatePass, onDestroyNothing, factoryTransact);
    gAospProviderCls = AIBinder_Class_define(kAospProvider, onCreatePass, providerDestroy, providerTransact);
    gAospPortCls = AIBinder_Class_define(kAospPort, onCreatePass, onDestroyNothing, onTransactNone);
    gSehFactoryCls = AIBinder_Class_define(gLoop ? kAospFactory : kSehFactory, onCreatePass, onDestroyNothing, onTransactNone);
    gSehProviderCls = AIBinder_Class_define(gLoop ? kAospProvider : kSehProvider, onCreatePass, onDestroyNothing, onTransactNone);
    gSehPortCls = AIBinder_Class_define(gLoop ? kAospPort : kSehPort, onCreatePass, portDestroy, portTransact);
}

// --client NAME: what a guest's stack does first, against NAME.
int client(const char* name) {
    AIBinder* f = P.checkService(name);
    if (!f) {
        printf("no %s\n", name);
        return 1;
    }
    AIBinder_Class* fc = AIBinder_Class_define(kAospFactory, onCreatePass, onDestroyNothing, onTransactNone);
    AIBinder_Class* pc = AIBinder_Class_define(kAospProvider, onCreatePass, onDestroyNothing, onTransactNone);
    if (!AIBinder_associateClass(f, fc)) {
        printf("%s is not %s\n", name, kAospFactory);
        return 1;
    }
    auto call = [](AIBinder* b, transaction_code_t code, int32_t arg, bool hasArg, AParcel** rep) {
        AParcel* req = nullptr;
        binder_status_t st = AIBinder_prepareTransaction(b, &req);
        if (st == STATUS_OK && hasArg) st = AParcel_writeInt32(req, arg);
        if (st == STATUS_OK) st = AIBinder_transact(b, code, &req, rep, 0);
        if (st != STATUS_OK) return st;
        AStatus* s = nullptr;
        st = AParcel_readStatusHeader(*rep, &s);
        if (st == STATUS_OK && !AStatus_isOk(s)) st = STATUS_FAILED_TRANSACTION;
        AStatus_delete(s);
        return st;
    };
    AParcel* rep = nullptr;
    int32_t v = -1;
    if (call(f, kGetInterfaceVersion, 0, false, &rep) == STATUS_OK) AParcel_readInt32(rep, &v);
    if (rep) AParcel_delete(rep), rep = nullptr;
    printf("factory version %d\n", v);
    for (int32_t type : {1, 2}) {
        int32_t n = -1, tags[8] = {0};
        binder_status_t st = call(f, FIRST_CALL_TRANSACTION, type, true, &rep);
        if (st == STATUS_OK) {
            AParcel_readInt32(rep, &n);
            for (int32_t i = 0; i < n && i < 8; i++) {
                Value v;
                if (readUnionValue(rep, &v) != STATUS_OK) break;
                tags[i] = v.tag;
                if (v.tag == 1 && v.member >= 0) {  // the codec's tag, as 10 + tag
                    int32_t t = -1;
                    AParcel_setDataPosition(rep, v.member + 12);
                    AParcel_readInt32(rep, &t);
                    tags[i] = 10 + t;
                    AParcel_setDataPosition(rep, v.end);
                }
            }
        }
        if (rep) AParcel_delete(rep), rep = nullptr;
        printf("capabilities(session %d): status %d, %d entries, tags", type, st, n);
        for (int32_t i = 0; i < n && i < 8; i++) printf(" %d", tags[i]);
        printf("\n");
        AIBinder* prov = nullptr;
        st = call(f, FIRST_CALL_TRANSACTION + 1, type, true, &rep);
        if (st == STATUS_OK) AParcel_readStrongBinder(rep, &prov);
        if (rep) AParcel_delete(rep), rep = nullptr;
        int32_t pv = -1;
        if (prov && AIBinder_associateClass(prov, pc) && call(prov, kGetInterfaceVersion, 0, false, &rep) == STATUS_OK)
            AParcel_readInt32(rep, &pv);
        if (rep) AParcel_delete(rep), rep = nullptr;
        printf("openProvider(session %d): status %d, provider %s, version %d\n", type, st, prov ? "yes" : "no", pv);
        if (prov) AIBinder_decStrong(prov);
    }
    AIBinder_decStrong(f);
    return 0;
}

namespace hidl_bridge {

const char* kHidlSvcMgrDesc = "android.hidl.manager@1.0::IServiceManager";
const char* kHidlBaseDesc = "android.hidl.base@1.0::IBase";
const char* kSehHidlFactoryDesc = "vendor.samsung.hardware.bluetooth.audio@2.0::ISehBluetoothAudioProvidersFactory";
const char* kSehHidlProviderDesc = "vendor.samsung.hardware.bluetooth.audio@2.0::ISehBluetoothAudioProvider";
const char* kSehHidlPortDesc = "vendor.samsung.hardware.bluetooth.audio@2.0::ISehBluetoothAudioPort";

inline size_t align8(size_t v) { return (v + 7) & ~size_t(7); }

struct HidlStringWire {
    uint64_t buffer;
    uint32_t size;
    uint32_t owns_buffer;
};
static_assert(sizeof(HidlStringWire) == 16, "HidlStringWire");

struct HidlVecWire {
    uint64_t buffer;
    uint32_t size;
    uint32_t owns_buffer;
};
static_assert(sizeof(HidlVecWire) == 16, "HidlVecWire");

struct HidlHandleWire {
    uint64_t native_handle;
    uint64_t owns_handle;
};
static_assert(sizeof(HidlHandleWire) == 16, "HidlHandleWire");

struct GrantorDescriptorHidl {
    uint32_t flags;
    uint32_t fdIndex;
    uint32_t offset;
    uint32_t _pad;
    uint64_t extent;
};
static_assert(sizeof(GrantorDescriptorHidl) == 24, "GrantorDescriptorHidl");

struct MQDescriptorHidl {
    HidlVecWire grantors;
    HidlHandleWire handle;
};
static_assert(sizeof(MQDescriptorHidl) == 32, "MQDescriptorHidl");

struct NativeHandleHeader {
    int32_t version;
    int32_t numFds;
    int32_t numInts;
};
static_assert(sizeof(NativeHandleHeader) == 12, "NativeHandleHeader");

struct SehAudioConfigHidl {
    uint8_t discriminator;
    uint8_t pad0[3];
    uint32_t pcmSampleRate;
    uint8_t pcmChannelMode;
    uint8_t pcmBitsPerSample;
    uint8_t pad1[22];
};
static_assert(sizeof(SehAudioConfigHidl) == 32, "SehAudioConfigHidl");

struct HidlTimeSpec {
    uint64_t tvSec;
    uint64_t tvNSec;
};
static_assert(sizeof(HidlTimeSpec) == 16, "HidlTimeSpec");

class HwParcelOut {
public:
    std::vector<uint8_t> data;
    std::vector<binder_size_t> offsets;
    std::vector<std::unique_ptr<std::vector<uint8_t>>> storage;
    binder_size_t buffers_size = 0;

    void padTo4() {
        while (data.size() & 3) data.push_back(0);
    }

    void writeRaw(const void* p, size_t n) {
        const uint8_t* b = static_cast<const uint8_t*>(p);
        data.insert(data.end(), b, b + n);
        padTo4();
    }

    void writeInt32(int32_t v) { writeRaw(&v, sizeof(v)); }
    void writeUint64(uint64_t v) { writeRaw(&v, sizeof(v)); }
    void writeUint8(uint8_t v) {
        uint8_t tmp[4] = {v, 0, 0, 0};
        data.insert(data.end(), tmp, tmp + 4);
    }

    void writeInterfaceToken(const char* iface) { writeRaw(iface, strlen(iface) + 1); }

    binder_size_t writeBufferObj(const void* buf, size_t len, bool has_parent = false,
                                 binder_size_t parent = 0, binder_size_t parent_off = 0) {
        auto copy = std::make_unique<std::vector<uint8_t>>(len);
        if (len > 0 && buf) memcpy(copy->data(), buf, len);
        binder_buffer_object obj{};
        obj.hdr.type = BINDER_TYPE_PTR;
        obj.flags = has_parent ? BINDER_BUFFER_FLAG_HAS_PARENT : 0;
        obj.buffer = len > 0 ? reinterpret_cast<binder_uintptr_t>(copy->data()) : 0;
        obj.length = len;
        obj.parent = parent;
        obj.parent_offset = parent_off;

        storage.push_back(std::move(copy));
        buffers_size += align8(len);

        padTo4();
        binder_size_t obj_idx = static_cast<binder_size_t>(offsets.size());
        offsets.push_back(static_cast<binder_size_t>(data.size()));
        const uint8_t* raw = reinterpret_cast<const uint8_t*>(&obj);
        data.insert(data.end(), raw, raw + sizeof(obj));
        return obj_idx;
    }

    void writeHidlString(const char* s) {
        size_t slen = strlen(s);
        HidlStringWire hdr{};
        hdr.size = static_cast<uint32_t>(slen);
        binder_size_t parent_idx = writeBufferObj(&hdr, sizeof(hdr));
        writeBufferObj(s, slen + 1, true, parent_idx, 0);
    }

    void writeHidlStringVec(const std::vector<std::string>& items) {
        HidlVecWire vec{};
        vec.size = static_cast<uint32_t>(items.size());
        binder_size_t vec_idx = writeBufferObj(&vec, sizeof(vec));

        std::vector<HidlStringWire> elems(items.size());
        for (size_t i = 0; i < items.size(); ++i) {
            elems[i].size = static_cast<uint32_t>(items[i].size());
        }
        binder_size_t arr_idx = writeBufferObj(elems.data(), elems.size() * sizeof(HidlStringWire),
                                               true, vec_idx, 0);
        for (size_t i = 0; i < items.size(); ++i) {
            writeBufferObj(items[i].c_str(), items[i].size() + 1, true, arr_idx,
                           static_cast<binder_size_t>(i * sizeof(HidlStringWire)));
        }
    }

    void writeLocalBinder(uintptr_t token) {
        flat_binder_object obj{};
        obj.hdr.type = BINDER_TYPE_BINDER;
        obj.flags = 0x7f | FLAT_BINDER_FLAG_ACCEPTS_FDS;
        obj.binder = static_cast<binder_uintptr_t>(token);
        obj.cookie = static_cast<binder_uintptr_t>(token);
        padTo4();
        offsets.push_back(static_cast<binder_size_t>(data.size()));
        const uint8_t* raw = reinterpret_cast<const uint8_t*>(&obj);
        data.insert(data.end(), raw, raw + sizeof(obj));
    }
};

struct SehPortCallback {
    AIBinder* aidl_port = nullptr;
    std::mutex mtx;
    ~SehPortCallback() {
        if (aidl_port) AIBinder_decStrong(aidl_port);
    }
};

std::mutex g_port_map_mtx;
std::unordered_map<uintptr_t, std::shared_ptr<SehPortCallback>> g_port_map;
uintptr_t g_next_port_token = 1;

uintptr_t registerPortCallback(const std::shared_ptr<SehPortCallback>& cb) {
    std::lock_guard<std::mutex> lk(g_port_map_mtx);
    uintptr_t token = g_next_port_token++;
    g_port_map[token] = cb;
    return token;
}

void unregisterPortCallback(uintptr_t token) {
    if (!token) return;
    std::lock_guard<std::mutex> lk(g_port_map_mtx);
    g_port_map.erase(token);
}

std::shared_ptr<SehPortCallback> lookupPortCallback(uintptr_t token) {
    std::lock_guard<std::mutex> lk(g_port_map_mtx);
    auto it = g_port_map.find(token);
    return it == g_port_map.end() ? nullptr : it->second;
}

class HwBinder {
public:
    bool init() {
        fd_ = open("/dev/hwbinder", O_RDWR | O_CLOEXEC);
        if (fd_ < 0) {
            logf("open(/dev/hwbinder) failed: %s", strerror(errno));
            return false;
        }
        int vers = 0;
        if (ioctl(fd_, BINDER_VERSION, &vers) < 0 || vers != BINDER_CURRENT_PROTOCOL_VERSION) {
            logf("BINDER_VERSION mismatch: got %d expected %d (%s)", vers,
                 BINDER_CURRENT_PROTOCOL_VERSION, strerror(errno));
            return false;
        }
        mmap_size_ = 1024 * 1024;
        mmap_base_ = mmap(nullptr, mmap_size_, PROT_READ, MAP_PRIVATE, fd_, 0);
        if (mmap_base_ == MAP_FAILED) {
            logf("mmap(/dev/hwbinder) failed: %s", strerror(errno));
            mmap_base_ = nullptr;
            return false;
        }
        uint32_t max_threads = 4;
        if (ioctl(fd_, BINDER_SET_MAX_THREADS, &max_threads) < 0) {
            logf("BINDER_SET_MAX_THREADS failed: %s", strerror(errno));
        }
        return true;
    }

    void startLooperPool() {
        for (int i = 0; i < 2; ++i) {
            std::thread([this]() { looperThread(true); }).detach();
        }
    }

    void acquireHandle(uint32_t handle) {
        struct {
            uint32_t cmd;
            uint32_t target;
        } __attribute__((packed)) msg = {BC_ACQUIRE, handle};
        binder_write_read bwr{};
        bwr.write_buffer = reinterpret_cast<binder_uintptr_t>(&msg);
        bwr.write_size = sizeof(msg);
        std::lock_guard<std::mutex> lk(io_mtx_);
        ioctl(fd_, BINDER_WRITE_READ, &bwr);
    }

    void releaseHandle(uint32_t handle) {
        struct {
            uint32_t cmd;
            uint32_t target;
        } __attribute__((packed)) msg = {BC_RELEASE, handle};
        binder_write_read bwr{};
        bwr.write_buffer = reinterpret_cast<binder_uintptr_t>(&msg);
        bwr.write_size = sizeof(msg);
        std::lock_guard<std::mutex> lk(io_mtx_);
        ioctl(fd_, BINDER_WRITE_READ, &bwr);
    }

    void freeBuffer(binder_uintptr_t ptr) {
        if (!ptr) return;
        struct {
            uint32_t cmd;
            binder_uintptr_t ptr;
        } __attribute__((packed)) msg = {BC_FREE_BUFFER, ptr};
        binder_write_read bwr{};
        bwr.write_buffer = reinterpret_cast<binder_uintptr_t>(&msg);
        bwr.write_size = sizeof(msg);
        ioctl(fd_, BINDER_WRITE_READ, &bwr);
    }

    struct ReplyBuf {
        HwBinder* owner = nullptr;
        const binder_transaction_data* tr = nullptr;
        std::vector<uint8_t> raw_read_buf;
        binder_uintptr_t to_free = 0;
        ~ReplyBuf() {
            if (owner && to_free) owner->freeBuffer(to_free);
        }
    };

    bool transact(uint32_t handle, uint32_t code, const HwParcelOut& in, ReplyBuf& reply_out) {
        struct {
            uint32_t cmd;
            binder_transaction_data_sg sg;
        } __attribute__((packed)) wmsg{};

        wmsg.cmd = BC_TRANSACTION_SG;
        wmsg.sg.transaction_data.target.handle = handle;
        wmsg.sg.transaction_data.code = code;
        wmsg.sg.transaction_data.flags = TF_ACCEPT_FDS;
        wmsg.sg.transaction_data.data_size = in.data.size();
        wmsg.sg.transaction_data.offsets_size = in.offsets.size() * sizeof(binder_size_t);
        wmsg.sg.transaction_data.data.ptr.buffer =
            in.data.empty() ? 0 : reinterpret_cast<binder_uintptr_t>(in.data.data());
        wmsg.sg.transaction_data.data.ptr.offsets =
            in.offsets.empty() ? 0 : reinterpret_cast<binder_uintptr_t>(in.offsets.data());
        wmsg.sg.buffers_size = in.buffers_size;

        reply_out.owner = this;
        reply_out.raw_read_buf.resize(4096);

        bool first = true;
        while (true) {
            binder_write_read bwr{};
            if (first) {
                bwr.write_buffer = reinterpret_cast<binder_uintptr_t>(&wmsg);
                bwr.write_size = sizeof(wmsg);
                first = false;
            }
            bwr.read_buffer = reinterpret_cast<binder_uintptr_t>(reply_out.raw_read_buf.data());
            bwr.read_size = reply_out.raw_read_buf.size();

            if (ioctl(fd_, BINDER_WRITE_READ, &bwr) < 0) {
                if (errno == EINTR) continue;
                logf("hwbinder transact ioctl failed: %s", strerror(errno));
                return false;
            }

            size_t off = 0;
            const uint8_t* rb = reply_out.raw_read_buf.data();
            while (off + 4 <= bwr.read_consumed) {
                uint32_t cmd;
                memcpy(&cmd, rb + off, 4);
                off += 4;
                switch (cmd) {
                    case BR_NOOP:
                    case BR_TRANSACTION_COMPLETE:
                        break;
                    case BR_SPAWN_LOOPER:
                        std::thread([this]() { looperThread(false); }).detach();
                        break;
                    case BR_INCREFS:
                    case BR_ACQUIRE:
                    case BR_RELEASE:
                    case BR_DECREFS:
                        off += sizeof(binder_ptr_cookie);
                        break;
                    case BR_DEAD_REPLY:
                        logf("hwbinder BR_DEAD_REPLY handle=%u code=%u", handle, code);
                        return false;
                    case BR_FAILED_REPLY:
                        logf("hwbinder BR_FAILED_REPLY handle=%u code=%u", handle, code);
                        return false;
                    case BR_REPLY: {
                        if (off + sizeof(binder_transaction_data) > bwr.read_consumed) return false;
                        const auto* tr = reinterpret_cast<const binder_transaction_data*>(rb + off);
                        off += sizeof(binder_transaction_data);
                        reply_out.tr = tr;
                        reply_out.to_free = tr->data.ptr.buffer;
                        return true;
                    }
                    case BR_TRANSACTION: {
                        if (off + sizeof(binder_transaction_data) > bwr.read_consumed) return false;
                        const auto* tr = reinterpret_cast<const binder_transaction_data*>(rb + off);
                        off += sizeof(binder_transaction_data);
                        handleIncomingTransaction(tr);
                        break;
                    }
                    default:
                        logf("hwbinder unexpected cmd=0x%08x while waiting reply", cmd);
                        return false;
                }
            }
        }
    }

private:
    void looperThread(bool first_reg) {
        uint32_t reg_cmd = first_reg ? BC_ENTER_LOOPER : BC_REGISTER_LOOPER;
        std::vector<uint8_t> rbuf(4096);
        bool send_reg = true;
        while (true) {
            binder_write_read bwr{};
            if (send_reg) {
                bwr.write_buffer = reinterpret_cast<binder_uintptr_t>(&reg_cmd);
                bwr.write_size = sizeof(reg_cmd);
                send_reg = false;
            }
            bwr.read_buffer = reinterpret_cast<binder_uintptr_t>(rbuf.data());
            bwr.read_size = rbuf.size();
            if (ioctl(fd_, BINDER_WRITE_READ, &bwr) < 0) {
                if (errno == EINTR) continue;
                logf("hwbinder looper ioctl failed: %s", strerror(errno));
                break;
            }
            size_t off = 0;
            while (off + 4 <= bwr.read_consumed) {
                uint32_t cmd;
                memcpy(&cmd, rbuf.data() + off, 4);
                off += 4;
                switch (cmd) {
                    case BR_NOOP:
                    case BR_TRANSACTION_COMPLETE:
                        break;
                    case BR_SPAWN_LOOPER:
                        std::thread([this]() { looperThread(false); }).detach();
                        break;
                    case BR_INCREFS:
                    case BR_ACQUIRE:
                    case BR_RELEASE:
                    case BR_DECREFS:
                        off += sizeof(binder_ptr_cookie);
                        break;
                    case BR_TRANSACTION: {
                        if (off + sizeof(binder_transaction_data) > bwr.read_consumed) break;
                        const auto* tr = reinterpret_cast<const binder_transaction_data*>(rbuf.data() + off);
                        off += sizeof(binder_transaction_data);
                        handleIncomingTransaction(tr);
                        break;
                    }
                    default:
                        logf("hwbinder looper unhandled cmd=0x%08x", cmd);
                        break;
                }
            }
        }
    }

    void sendReply(const HwParcelOut& out) {
        struct {
            uint32_t cmd;
            binder_transaction_data_sg sg;
        } __attribute__((packed)) msg{};
        msg.cmd = BC_REPLY_SG;
        msg.sg.transaction_data.flags = TF_ACCEPT_FDS;
        msg.sg.transaction_data.data_size = out.data.size();
        msg.sg.transaction_data.offsets_size = out.offsets.size() * sizeof(binder_size_t);
        msg.sg.transaction_data.data.ptr.buffer =
            out.data.empty() ? 0 : reinterpret_cast<binder_uintptr_t>(out.data.data());
        msg.sg.transaction_data.data.ptr.offsets =
            out.offsets.empty() ? 0 : reinterpret_cast<binder_uintptr_t>(out.offsets.data());
        msg.sg.buffers_size = out.buffers_size;

        binder_write_read bwr{};
        bwr.write_buffer = reinterpret_cast<binder_uintptr_t>(&msg);
        bwr.write_size = sizeof(msg);
        ioctl(fd_, BINDER_WRITE_READ, &bwr);
    }

    void handleIncomingTransaction(const binder_transaction_data* tr) {
        std::shared_ptr<SehPortCallback> cb = lookupPortCallback(static_cast<uintptr_t>(tr->cookie));
        HwParcelOut reply;
        bool oneway = (tr->flags & TF_ONE_WAY) != 0;

        if (tr->code == 256067662u) {  // interfaceChain
            reply.writeInt32(0);
            reply.writeHidlStringVec({kSehHidlPortDesc, kHidlBaseDesc});
        } else if (tr->code == 2561360039u) {  // interfaceDescriptor
            reply.writeInt32(0);
            reply.writeHidlString(kSehHidlPortDesc);
        } else if (tr->code == 256921159u) {  // ping
            reply.writeInt32(0);
        } else if (tr->code == 1) {  // sehStartStream
            int32_t st = callAidlPortSimple(cb.get(), 2 /* startStream */, true, false);
            logf("ISehBluetoothAudioPort::sehStartStream -> %d", st);
            reply.writeInt32(st == 0 ? 0 : -1);
        } else if (tr->code == 2) {  // sehSuspendStream
            int32_t st = callAidlPortSimple(cb.get(), 4 /* suspendStream */, false, false);
            logf("ISehBluetoothAudioPort::sehSuspendStream -> %d", st);
            reply.writeInt32(st == 0 ? 0 : -1);
        } else if (tr->code == 3) {  // sehStopStream
            int32_t st = callAidlPortSimple(cb.get(), 3 /* stopStream */, false, false);
            logf("ISehBluetoothAudioPort::sehStopStream -> %d", st);
            reply.writeInt32(st == 0 ? 0 : -1);
        } else if (tr->code == 4) {  // sehGetPresentationPosition
            uint64_t delayNs = 0, octets = 0;
            HidlTimeSpec ts{0, 0};
            uint8_t btStatus = 0;
            callAidlGetPresentationPosition(cb.get(), btStatus, delayNs, octets, ts);
            reply.writeInt32(0);
            reply.writeUint8(btStatus);
            reply.writeUint64(delayNs);
            reply.writeUint64(octets);
            reply.writeBufferObj(&ts, sizeof(ts));
        } else if (tr->code == 5) {  // sehUpdateMetadata
            reply.writeInt32(0);
        } else {
            reply.writeInt32(-38);
        }

        freeBuffer(tr->data.ptr.buffer);
        if (!oneway) sendReply(reply);
    }

    int32_t callAidlPortSimple(SehPortCallback* cb, uint32_t code, bool has_bool, bool bool_val) {
        if (!cb) return -1;
        AIBinder* port = nullptr;
        {
            std::lock_guard<std::mutex> lk(cb->mtx);
            if (!cb->aidl_port) return -1;
            port = cb->aidl_port;
            AIBinder_incStrong(port);
        }
        AParcel *in = nullptr, *out = nullptr;
        binder_status_t st = AIBinder_prepareTransaction(port, &in);
        if (st == STATUS_OK && has_bool) st = AParcel_writeBool(in, bool_val);
        if (st == STATUS_OK) st = AIBinder_transact(port, code, &in, &out, 0);
        int32_t ex = -1;
        if (st == STATUS_OK && out) {
            if (AParcel_readInt32(out, &ex) != STATUS_OK) ex = -1;
        }
        if (st != STATUS_OK || ex != 0) {
            logf("callAidlPortSimple(code=%u) failed st=%d ex=%d", code, st, ex);
        }
        if (out) AParcel_delete(out);
        AIBinder_decStrong(port);
        return ex;
    }

    void callAidlGetPresentationPosition(SehPortCallback* cb, uint8_t& btStatus,
                                         uint64_t& delayNs, uint64_t& octets, HidlTimeSpec& ts) {
        btStatus = 2;  // FAILURE
        delayNs = 0;
        octets = 0;
        ts = {0, 0};
        if (!cb) return;
        AIBinder* port = nullptr;
        {
            std::lock_guard<std::mutex> lk(cb->mtx);
            if (!cb->aidl_port) return;
            port = cb->aidl_port;
            AIBinder_incStrong(port);
        }
        AParcel *in = nullptr, *out = nullptr;
        binder_status_t st = AIBinder_prepareTransaction(port, &in);
        if (st == STATUS_OK) {
            st = AIBinder_transact(port, 1 /* getPresentationPosition */, &in, &out, 0);
        }
        if (st == STATUS_OK && out) {
            int32_t ex = -1, nonNull = 0, psize = 0;
            if (AParcel_readInt32(out, &ex) == STATUS_OK && ex == 0 &&
                AParcel_readInt32(out, &nonNull) == STATUS_OK && nonNull == 1 &&
                AParcel_readInt32(out, &psize) == STATUS_OK) {
                int64_t d = 0, b = 0;
                AParcel_readInt64(out, &d);
                AParcel_readInt64(out, &b);
                int32_t tsNonNull = 0, tsSize = 0;
                int64_t sec = 0, nsec = 0;
                if (AParcel_readInt32(out, &tsNonNull) == STATUS_OK && tsNonNull == 1 &&
                    AParcel_readInt32(out, &tsSize) == STATUS_OK) {
                    AParcel_readInt64(out, &sec);
                    AParcel_readInt64(out, &nsec);
                }
                delayNs = static_cast<uint64_t>(d > 0 ? d : 0);
                octets = static_cast<uint64_t>(b > 0 ? b : 0);
                ts.tvSec = static_cast<uint64_t>(sec > 0 ? sec : 0);
                ts.tvNSec = static_cast<uint64_t>(nsec > 0 ? nsec : 0);
                btStatus = 0;  // SUCCESS
            } else {
                logf("callAidlGetPresentationPosition read failed ex=%d nonNull=%d", ex, nonNull);
            }
        } else {
            logf("callAidlGetPresentationPosition transact failed st=%d", st);
        }
        if (out) AParcel_delete(out);
        AIBinder_decStrong(port);
    }

    int fd_ = -1;
    void* mmap_base_ = nullptr;
    size_t mmap_size_ = 0;
    std::mutex io_mtx_;
};

HwBinder g_hw;
uint32_t g_seh_factory_handle = 0;
std::mutex g_factory_mtx;

bool lookupSehFactory(bool force = false) {
    std::lock_guard<std::mutex> lk(g_factory_mtx);
    if (g_seh_factory_handle != 0 && !force) return true;
    if (g_seh_factory_handle != 0) {
        g_hw.releaseHandle(g_seh_factory_handle);
        g_seh_factory_handle = 0;
    }

    HwParcelOut in;
    in.writeInterfaceToken(kHidlSvcMgrDesc);
    in.writeHidlString(kSehHidlFactoryDesc);
    in.writeHidlString("default");

    HwBinder::ReplyBuf rep;
    if (!g_hw.transact(0, 1 /* IServiceManager::get */, in, rep)) return false;
    const auto* tr = rep.tr;
    const uint8_t* buf = reinterpret_cast<const uint8_t*>(static_cast<uintptr_t>(tr->data.ptr.buffer));
    if (!buf || tr->data_size < 4 + sizeof(flat_binder_object)) return false;
    int32_t ex = 0;
    memcpy(&ex, buf, 4);
    if (ex != 0) return false;
    const auto* fbo = reinterpret_cast<const flat_binder_object*>(buf + 4);
    if (fbo->hdr.type != BINDER_TYPE_HANDLE) return false;
    g_seh_factory_handle = fbo->handle;
    g_hw.acquireHandle(g_seh_factory_handle);
    return true;
}

bool sehOpenProvider(uint8_t sessionType, uint32_t& outProviderHandle, uint8_t& outBtStatus) {
    outProviderHandle = 0;
    outBtStatus = 2;
    if (!lookupSehFactory()) return false;

    HwParcelOut in;
    in.writeInterfaceToken(kSehHidlFactoryDesc);
    in.writeUint8(sessionType);

    HwBinder::ReplyBuf rep;
    if (!g_hw.transact(g_seh_factory_handle, 1 /* sehOpenProvider */, in, rep)) {
        if (!lookupSehFactory(true) || !g_hw.transact(g_seh_factory_handle, 1, in, rep)) return false;
    }
    const auto* tr = rep.tr;
    const uint8_t* buf = reinterpret_cast<const uint8_t*>(static_cast<uintptr_t>(tr->data.ptr.buffer));
    if (!buf || tr->data_size < 8) return false;
    int32_t ex = 0;
    memcpy(&ex, buf, 4);
    outBtStatus = buf[4];
    if (ex != 0 || tr->data_size < 8 + sizeof(flat_binder_object)) return false;
    const auto* fbo = reinterpret_cast<const flat_binder_object*>(buf + 8);
    if (fbo->hdr.type != BINDER_TYPE_HANDLE || outBtStatus != 0) return false;
    outProviderHandle = fbo->handle;
    g_hw.acquireHandle(outProviderHandle);
    return true;
}

struct ParsedMQDescriptor {
    struct Grantor {
        int32_t fdIndex;
        int32_t offset;
        int64_t extent;
    };
    std::vector<Grantor> grantors;
    std::vector<int> dupFds;
    std::vector<int32_t> ints;
    int32_t quantum = 0;
    int32_t flags = 0;
};

bool sehStartSession(uint32_t providerHandle, uintptr_t portToken,
                     const SehAudioConfigHidl& cfg, uint8_t& outBtStatus,
                     ParsedMQDescriptor& outMq) {
    outBtStatus = 2;
    HwParcelOut in;
    in.writeInterfaceToken(kSehHidlProviderDesc);
    in.writeLocalBinder(portToken);
    in.writeBufferObj(&cfg, sizeof(cfg));

    HwBinder::ReplyBuf rep;
    if (!g_hw.transact(providerHandle, 1 /* sehStartSession */, in, rep)) return false;
    const auto* tr = rep.tr;
    const uint8_t* buf = reinterpret_cast<const uint8_t*>(static_cast<uintptr_t>(tr->data.ptr.buffer));
    if (!buf || tr->data_size < 8) return false;
    int32_t ex = 0;
    memcpy(&ex, buf, 4);
    outBtStatus = buf[4];
    if (ex != 0 || outBtStatus != 0 || tr->data_size < 8 + sizeof(binder_buffer_object)) {
        logf("sehStartSession failed ex=%d btStatus=%u", ex, outBtStatus);
        return false;
    }
    const auto* bbo = reinterpret_cast<const binder_buffer_object*>(buf + 8);
    if (bbo->hdr.type != BINDER_TYPE_PTR || bbo->buffer == 0 || bbo->length < sizeof(MQDescriptorHidl)) {
        return false;
    }
    const auto* mq = reinterpret_cast<const MQDescriptorHidl*>(static_cast<uintptr_t>(bbo->buffer));
    outMq.quantum = 1;  // sizeof(uint8_t)
    outMq.flags = 1;    // SynchronizedReadWrite

    if (mq->grantors.size > 0 && mq->grantors.buffer != 0 && mq->grantors.size <= 16) {
        const auto* gs = reinterpret_cast<const GrantorDescriptorHidl*>(
            static_cast<uintptr_t>(mq->grantors.buffer));
        for (uint32_t i = 0; i < mq->grantors.size; ++i) {
            outMq.grantors.push_back({static_cast<int32_t>(gs[i].fdIndex),
                                      static_cast<int32_t>(gs[i].offset),
                                      static_cast<int64_t>(gs[i].extent)});
        }
    }
    if (mq->handle.native_handle != 0) {
        const auto* nh = reinterpret_cast<const NativeHandleHeader*>(
            static_cast<uintptr_t>(mq->handle.native_handle));
        if (nh->numFds < 0 || nh->numFds > 16 || nh->numInts < 0 || nh->numInts > 64) {
            return false;
        }
        const int32_t* data = reinterpret_cast<const int32_t*>(nh + 1);
        for (int i = 0; i < nh->numFds; ++i) {
            int dfd = dup(data[i]);
            if (dfd < 0) {
                for (int fd : outMq.dupFds) close(fd);
                outMq.dupFds.clear();
                return false;
            }
            outMq.dupFds.push_back(dfd);
        }
        for (int i = 0; i < nh->numInts; ++i) {
            outMq.ints.push_back(data[nh->numFds + i]);
        }
    }
    return true;
}

void sehSimpleStatusCall(uint32_t providerHandle, uint32_t code, bool hasStatus, uint8_t stVal) {
    HwParcelOut in;
    in.writeInterfaceToken(kSehHidlProviderDesc);
    if (hasStatus) in.writeUint8(stVal);
    HwBinder::ReplyBuf rep;
    g_hw.transact(providerHandle, code, in, rep);
}

uint32_t mapSampleRateToHidlMask(int32_t hz) {
    switch (hz) {
        case 44100: return 0x01;
        case 48000: return 0x02;
        case 88200: return 0x04;
        case 96000: return 0x08;
        case 176400: return 0x10;
        case 192000: return 0x20;
        case 16000: return 0x40;
        case 24000: return 0x80;
        default: return 0x02;
    }
}

uint8_t mapBitsToHidlMask(int32_t bits) {
    switch (bits) {
        case 16: return 0x01;
        case 24: return 0x02;
        case 32: return 0x04;
        default: return 0x01;
    }
}

uint8_t mapChannelToHidlMask(int8_t ch) {
    return ch == 1 ? 0x01 : 0x02;
}

uint8_t mapAidlBtStatusToHidl(int32_t s) {
    if (s == 1) return 0;  // SUCCESS
    if (s == 2) return 1;  // UNSUPPORTED_CODEC_CONFIGURATION
    return 2;              // FAILURE
}

struct ParcelSpan {
    int32_t start = 0;
    void begin(AParcel* p) {
        AParcel_writeInt32(p, 1);
        start = AParcel_getDataPosition(p);
        AParcel_writeInt32(p, 0);
    }
    void end(AParcel* p) {
        int32_t endPos = AParcel_getDataPosition(p);
        AParcel_setDataPosition(p, start);
        AParcel_writeInt32(p, endPos - start);
        AParcel_setDataPosition(p, endPos);
    }
};

void writeAidlError(AParcel* out, binder_exception_t ex, const char* msg, int32_t serviceSpecific = 0) {
    AStatus* st = (ex == EX_SERVICE_SPECIFIC)
                      ? AStatus_fromServiceSpecificErrorWithMessage(serviceSpecific, msg)
                      : AStatus_fromExceptionCodeWithMessage(ex, msg);
    AParcel_writeStatusHeader(out, st);
    AStatus_delete(st);
}

void writePcmCapabilitiesAidl(AParcel* out, int32_t sessionType) {
    AParcel_writeInt32(out, 1);
    AParcel_writeInt32(out, 0);
    ParcelSpan pcm;
    pcm.begin(out);
    // Match primary-out 48 kHz so AudioFlinger duplicating threads do not play ringtones at 2x speed.
    const int32_t a2dp_rates[] = {48000};
    const int32_t ha_rates[] = {16000, 24000};
    const uint8_t channels[] = {1, 2};
    const uint8_t a2dp_bits[] = {16, 24, 32};
    const uint8_t ha_bits[] = {16};
    const int32_t intervals[] = {0};
    if (sessionType == 3) {
        AParcel_writeInt32Array(out, ha_rates, 2);
        AParcel_writeByteArray(out, reinterpret_cast<const int8_t*>(channels), 2);
        AParcel_writeByteArray(out, reinterpret_cast<const int8_t*>(ha_bits), 1);
    } else {
        AParcel_writeInt32Array(out, a2dp_rates, 1);
        AParcel_writeByteArray(out, reinterpret_cast<const int8_t*>(channels), 2);
        AParcel_writeByteArray(out, reinterpret_cast<const int8_t*>(a2dp_bits), 3);
    }
    AParcel_writeInt32Array(out, intervals, 1);
    pcm.end(out);
}

binder_status_t writeGrantorElement(AParcel* out, const void* arr, size_t idx) {
    const auto* vec = static_cast<const std::vector<ParsedMQDescriptor::Grantor>*>(arr);
    const auto& g = (*vec)[idx];
    ParcelSpan span;
    span.begin(out);
    AParcel_writeInt32(out, g.fdIndex);
    AParcel_writeInt32(out, g.offset);
    AParcel_writeInt64(out, g.extent);
    span.end(out);
    return STATUS_OK;
}

binder_status_t writePfdElement(AParcel* out, const void* arr, size_t idx) {
    const auto* fds = static_cast<const std::vector<int>*>(arr);
    return AParcel_writeParcelFileDescriptor(out, (*fds)[idx]);
}

void writeMQDescriptorAidl(AParcel* out, const ParsedMQDescriptor& mq) {
    ParcelSpan mqSpan;
    mqSpan.begin(out);
    AParcel_writeParcelableArray(out, &mq.grantors,
                                 static_cast<int32_t>(mq.grantors.size()),
                                 writeGrantorElement);
    ParcelSpan nhSpan;
    nhSpan.begin(out);
    AParcel_writeParcelableArray(out, &mq.dupFds,
                                 static_cast<int32_t>(mq.dupFds.size()),
                                 writePfdElement);
    AParcel_writeInt32Array(out, mq.ints.empty() ? nullptr : mq.ints.data(),
                            static_cast<int32_t>(mq.ints.size()));
    nhSpan.end(out);
    AParcel_writeInt32(out, mq.quantum);
    AParcel_writeInt32(out, mq.flags);
    mqSpan.end(out);
}

struct AidlProviderCtx {
    uint32_t sehHandle = 0;
    uint8_t sessionType = 1;
    std::shared_ptr<SehPortCallback> portCb = std::make_shared<SehPortCallback>();
    uintptr_t portToken = 0;
};

AIBinder_Class* gFactoryCls = nullptr;
AIBinder_Class* gProviderCls = nullptr;
AIBinder_Class* gPortCls = nullptr;

void providerOnDestroy(void* userData) {
    auto* ctx = static_cast<AidlProviderCtx*>(userData);
    if (!ctx) return;
    if (ctx->sehHandle) {
        sehSimpleStatusCall(ctx->sehHandle, 4 /* sehEndSession */, false, 0);
        g_hw.releaseHandle(ctx->sehHandle);
    }
    unregisterPortCallback(ctx->portToken);
    {
        std::lock_guard<std::mutex> lk(ctx->portCb->mtx);
        if (ctx->portCb->aidl_port) {
            AIBinder_decStrong(ctx->portCb->aidl_port);
            ctx->portCb->aidl_port = nullptr;
        }
    }
    delete ctx;
}

binder_status_t providerOnTransact(AIBinder* binder, transaction_code_t code,
                                   const AParcel* in, AParcel* out) {
    auto* ctx = static_cast<AidlProviderCtx*>(AIBinder_getUserData(binder));
    if (!ctx) return STATUS_UNEXPECTED_NULL;

    if (code == kGetInterfaceVersion || code == kGetInterfaceHash)
        return answerMeta(code, out, kAospVersion, kAospHash);

    switch (code) {
        case 1: {  // endSession
            logf("AIDL endSession(session=%u)", ctx->sessionType);
            if (ctx->sehHandle) sehSimpleStatusCall(ctx->sehHandle, 4 /* sehEndSession */, false, 0);
            unregisterPortCallback(ctx->portToken);
            ctx->portToken = 0;
            {
                std::lock_guard<std::mutex> lk(ctx->portCb->mtx);
                if (ctx->portCb->aidl_port) {
                    AIBinder_decStrong(ctx->portCb->aidl_port);
                    ctx->portCb->aidl_port = nullptr;
                }
            }
            AParcel_writeInt32(out, 0);
            return STATUS_OK;
        }
        case 2: {  // startSession
            if (!ctx->sehHandle) {
                // The placeholder for the hardware-offload session (see openProvider): nothing to start.
                logf("AIDL startSession(session=%u): no offload session behind this provider, refused", ctx->sessionType);
                writeAidlError(out, EX_SERVICE_SPECIFIC, "no hardware offload session", -1);
                return STATUS_OK;
            }
            AIBinder* hostIf = nullptr;
            if (AParcel_readStrongBinder(in, &hostIf) != STATUS_OK || !hostIf) {
                writeAidlError(out, EX_ILLEGAL_ARGUMENT, "null hostIf");
                return STATUS_OK;
            }
            if (!AIBinder_associateClass(hostIf, gPortCls)) {
                logf("AIBinder_associateClass(%s) failed", kAospPort);
            }
            int32_t cfgNonNull = 0, cfgTag = -1;
            AParcel_readInt32(in, &cfgNonNull);
            if (cfgNonNull == 1) AParcel_readInt32(in, &cfgTag);

            int32_t sampleRate = 48000, intervalUs = 0;
            int8_t chMode = 2, bitsByte = 16;
            if (cfgTag == 0) {
                int32_t pNonNull = 0, pSize = 0;
                AParcel_readInt32(in, &pNonNull);
                if (pNonNull == 1 && AParcel_readInt32(in, &pSize) == STATUS_OK) {
                    int32_t startPos = AParcel_getDataPosition(in) - 4;
                    AParcel_readInt32(in, &sampleRate);
                    AParcel_readByte(in, &chMode);
                    AParcel_readByte(in, &bitsByte);
                    AParcel_readInt32(in, &intervalUs);
                    AParcel_setDataPosition(in, startPos + pSize);
                }
            }
            int32_t bits = static_cast<uint8_t>(bitsByte);

            {
                std::lock_guard<std::mutex> lk(ctx->portCb->mtx);
                if (ctx->portCb->aidl_port) AIBinder_decStrong(ctx->portCb->aidl_port);
                ctx->portCb->aidl_port = hostIf;
            }
            unregisterPortCallback(ctx->portToken);
            ctx->portToken = registerPortCallback(ctx->portCb);

            SehAudioConfigHidl hcfg{};
            hcfg.discriminator = 0;
            hcfg.pcmSampleRate = mapSampleRateToHidlMask(sampleRate);
            hcfg.pcmBitsPerSample = mapBitsToHidlMask(bits);
            hcfg.pcmChannelMode = mapChannelToHidlMask(chMode);

            uint8_t btStatus = 0;
            ParsedMQDescriptor mq;
            bool ok = sehStartSession(ctx->sehHandle, ctx->portToken, hcfg, btStatus, mq);
            logf("AIDL startSession(session=%u, %dHz/%dbit/ch=%d) -> ok=%d btStatus=%u",
                 ctx->sessionType, sampleRate, bits, static_cast<int>(chMode),
                 static_cast<int>(ok), btStatus);
            if (!ok) {
                unregisterPortCallback(ctx->portToken);
                ctx->portToken = 0;
                writeAidlError(out, EX_SERVICE_SPECIFIC, "sehStartSession failed", -1);
                return STATUS_OK;
            }

            AParcel_writeInt32(out, 0);
            writeMQDescriptorAidl(out, mq);
            for (int fd : mq.dupFds) close(fd);
            return STATUS_OK;
        }
        case 3: {  // streamStarted
            int32_t st = 0;
            AParcel_readInt32(in, &st);
            uint8_t hst = mapAidlBtStatusToHidl(st);
            logf("AIDL streamStarted(%d -> %u)", st, hst);
            if (ctx->sehHandle) sehSimpleStatusCall(ctx->sehHandle, 2 /* sehStreamStarted */, true, hst);
            AParcel_writeInt32(out, 0);
            return STATUS_OK;
        }
        case 4: {  // streamSuspended
            int32_t st = 0;
            AParcel_readInt32(in, &st);
            uint8_t hst = mapAidlBtStatusToHidl(st);
            logf("AIDL streamSuspended(%d -> %u)", st, hst);
            if (ctx->sehHandle) sehSimpleStatusCall(ctx->sehHandle, 3 /* sehStreamSuspended */, true, hst);
            AParcel_writeInt32(out, 0);
            return STATUS_OK;
        }
        case 5:
        case 6:
            AParcel_writeInt32(out, 0);
            return STATUS_OK;
        default:
            return STATUS_UNKNOWN_TRANSACTION;
    }
}

binder_status_t factoryOnTransact(AIBinder*, transaction_code_t code,
                                  const AParcel* in, AParcel* out) {
    if (code == kGetInterfaceVersion || code == kGetInterfaceHash)
        return answerMeta(code, out, kAospVersion, kAospHash);

    switch (code) {
        case 1: {  // getProviderCapabilities
            int32_t sessionType = 0;
            AParcel_readInt32(in, &sessionType);
            AParcel_writeInt32(out, 0);
            if (sessionType == 1 || sessionType == 3) {
                AParcel_writeInt32(out, 1);
                writePcmCapabilitiesAidl(out, sessionType);
            } else {
                AParcel_writeInt32(out, 0);
            }
            return STATUS_OK;
        }
        case 2: {  // openProvider
            int32_t sessionType = 0;
            AParcel_readInt32(in, &sessionType);
            if (sessionType == 2) {
                // A2DP_HARDWARE_OFFLOAD_ENCODING_DATAPATH. One UI 9.5's Bluetooth stack opens it at every start,
                // whatever persist.bluetooth.a2dp_offload.disabled says (BtifAvSource::Init sets its offload flag
                // to a constant 1), and aborts after three refusals: Bluetooth never turned on (S22 Ultra One UI
                // 9.5, 0.5.79 test 11: "openProvider(A2DP_HARDWARE_OFFLOAD_ENCODING_DATAPATH) failed 3 times",
                // 35 crashes). The capabilities above list no offload codec, so the stack streams on the software
                // session; this provider only has to exist. It opens nothing in Samsung's HAL and refuses a start.
                auto* ctx = new AidlProviderCtx();
                ctx->sessionType = 2;
                AIBinder* prov = AIBinder_new(gProviderCls, ctx);
                logf("openProvider(session=2) -> placeholder (no hardware offload through this bridge)");
                AParcel_writeInt32(out, 0);
                AParcel_writeStrongBinder(out, prov);
                AIBinder_decStrong(prov);
                return STATUS_OK;
            }
            if (sessionType != 1 && sessionType != 3) {
                writeAidlError(out, EX_ILLEGAL_ARGUMENT, "unsupported sessionType");
                return STATUS_OK;
            }
            uint32_t sehHandle = 0;
            uint8_t btStatus = 2;
            if (!sehOpenProvider(static_cast<uint8_t>(sessionType), sehHandle, btStatus)) {
                logf("openProvider(session=%d): Samsung HIDL factory refused (status=%u)",
                     sessionType, btStatus);
                writeAidlError(out, EX_SERVICE_SPECIFIC, "sehOpenProvider failed", -1);
                return STATUS_OK;
            }
            auto* ctx = new AidlProviderCtx();
            ctx->sehHandle = sehHandle;
            ctx->sessionType = static_cast<uint8_t>(sessionType);
            AIBinder* prov = AIBinder_new(gProviderCls, ctx);
            logf("openProvider(session=%d) -> ok (sehHandle=%u)", sessionType, sehHandle);
            AParcel_writeInt32(out, 0);
            AParcel_writeStrongBinder(out, prov);
            AIBinder_decStrong(prov);
            return STATUS_OK;
        }
        default:
            return STATUS_UNKNOWN_TRANSACTION;
    }
}

int run() {
    if (!g_hw.init()) return 1;
    g_hw.startLooperPool();
    bool found = false;
    for (int i = 0; i < 100; ++i) {
        if (lookupSehFactory()) {
            found = true;
            break;
        }
        usleep(100 * 1000);
    }
    if (!found) {
        logf("no %s: nothing to bridge", kSehHidlFactoryDesc);
        return 1;
    }
    gFactoryCls = AIBinder_Class_define(kAospFactory, onCreatePass, onDestroyNothing, factoryOnTransact);
    gProviderCls = AIBinder_Class_define(kAospProvider, onCreatePass, providerOnDestroy, providerOnTransact);
    gPortCls = AIBinder_Class_define(kAospPort, onCreatePass, onDestroyNothing, onTransactNone);
    if (!gFactoryCls || !gProviderCls || !gPortCls) {
        logf("AIBinder_Class_define failed");
        return 1;
    }
    P.setThreads(4);
    P.startPool();
    AIBinder* factory = AIBinder_new(gFactoryCls, nullptr);
    binder_exception_t ex = P.addService(factory, kAospFactoryName);
    AIBinder_decStrong(factory);
    if (ex != EX_NONE) {
        logf("could not register %s: exception %d", kAospFactoryName, ex);
        return 1;
    }
    logf("serving %s for Samsung's HIDL factory (declared: %d)", kAospFactoryName,
         P.isDeclared(kAospFactoryName) ? 1 : 0);
    P.joinPool();
    return 0;
}

}  // namespace hidl_bridge

}  // namespace

int main(int argc, char** argv) {
    if (!P.load()) {
        logf("libbinder_ndk.so lacks the service manager calls");
        return 2;
    }
    if (argc == 3 && !strcmp(argv[1], "--declared")) {
        printf("%d\n", P.isDeclared(argv[2]) ? 1 : 0);
        return 0;
    }
    if (argc == 3 && !strcmp(argv[1], "--client")) return client(argv[2]);
    if (argc == 2 && !strcmp(argv[1], "--hidl")) return hidl_bridge::run();
    for (int i = 1; i < argc; ++i) {
        if (!strcmp(argv[i], "--watch-replacements")) gWatchReplacements = true;
    }
    if (argc == 2 && !strcmp(argv[1], "--loop")) {
        gLoop = true;
        kSehFactoryName = kAospFactoryName;
        kAospFactoryName = kLoopName;
    }
    if (argc == 2 && !strcmp(argv[1], "--check")) {
        AIBinder* s = P.checkService(kSehFactoryName);
        AIBinder* a = P.checkService(kAospFactoryName);
        printf("samsung_factory=%d android_factory=%d android_declared=%d\n", s != nullptr, a != nullptr,
               P.isDeclared(kAospFactoryName) ? 1 : 0);
        if (s) AIBinder_decStrong(s);
        if (a) AIBinder_decStrong(a);
        return 0;
    }
    defineClasses();
    P.setThreads(4);
    P.startPool();
    for (int i = 0; i < 100 && !gSehFactory; i++) {
        gSehFactory = P.checkService(kSehFactoryName);
        if (!gSehFactory) usleep(100 * 1000);
    }
    if (!gSehFactory) {
        logf("no %s: nothing to bridge", kSehFactoryName);
        return 1;
    }
    if (!AIBinder_associateClass(gSehFactory, gSehFactoryCls)) {
        logf("%s is not Samsung's factory", kSehFactoryName);
        return 1;
    }
    AIBinder* factory = AIBinder_new(gAospFactoryCls, nullptr);
    binder_exception_t ex = P.addService(factory, kAospFactoryName);
    if (ex != EX_NONE) {
        logf("could not register %s: exception %d", kAospFactoryName, ex);
        return 1;
    }
    logf("serving %s for Samsung's factory (declared: %d)", kAospFactoryName, P.isDeclared(kAospFactoryName) ? 1 : 0);
    if (gWatchReplacements) {
        // Galaxy S24 Ultra with the Pixel, PixelOS, LineageOS and Infinity-X
        // images (oneos_switch.sh passes the flag there only; pull request
        // #358, ankaserdev): servicemanager tells this process when another
        // one registers the name, and only then does the bridge take it back,
        // instead of registering again every second. Where the phone's
        // libbinder_ndk lacks the notification call, or the watch is refused,
        // the once-a-second loop below runs as everywhere else.
        FactoryWatch* watch = new FactoryWatch;  // lives as long as the process
        void* notification = P.registerForServiceNotifications
                ? P.registerForServiceNotifications(kAospFactoryName, onFactoryRegistration, watch) : nullptr;
        if (notification) {
            logf("watching %s for registrations by other processes", kAospFactoryName);
            int restorations = 0;
            while (true) {
                {
                    std::unique_lock<std::mutex> lock(watch->mutex);
                    watch->changed.wait(lock, [watch] { return watch->replaced; });
                    watch->replaced = false;
                }
                ex = P.addService(factory, kAospFactoryName);
                logf("%s taken by another process: registered again (%d): exception %d", kAospFactoryName,
                     ++restorations, ex);
            }
        }
        logf("no registration notifications for %s: registering again every second", kAospFactoryName);
    }
    // Keep the name. Samsung's audio HAL also carries Qualcomm's provider for
    // Android's factory and registers it under the same name once the guest's
    // Bluetooth opens (it can, now that the session declares the name). That
    // replaces this bridge, and the guest's stack then opens its A2DP sessions
    // on Qualcomm's provider, which the audio HAL's own Bluetooth path (PAL)
    // never listens to: it waits for Samsung's sessions, so every playback start
    // fails with -38 and the sound stays on the speaker (Galaxy S23 on ColorOS,
    // report c49cdbce: "Registered AIDL 1.0 service ... status=0" 52 s after
    // this bridge, then "Rx device start failed with status -38"). 0.4.97 checked the name
    // once a second and re-registered when another process held it, but that never fired
    // (report dcb7e310, S23 on 0.4.97: the takeover 45 s in, no re-registration logged):
    // most likely this process's service lookups are answered from libbinder's own cache,
    // which still holds our binder (not proven on a phone). So register again every second without asking: servicemanager takes
    // the same binder again as a no-op, and after a takeover the name is ours within a
    // second. A log line every 10 minutes shows the bridge is alive.
    int rounds = 0, last = EX_NONE;
    while (true) {
        sleep(1);
        ex = P.addService(factory, kAospFactoryName);
        rounds++;
        if (ex != last || rounds % 600 == 0)
            logf("%s registered again (round %d): exception %d", kAospFactoryName, rounds, ex);
        last = ex;
    }
    return 0;
}
