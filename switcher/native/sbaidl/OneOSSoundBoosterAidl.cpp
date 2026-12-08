// liboneos_sbaidl.so: Samsung's SoundBoosterPlus as an AIDL audio effect, for a guest on a Qualcomm Galaxy.
//
// On a Qualcomm Galaxy (A36: SM6475) One UI's own audioserver runs Samsung's speaker processing in-process:
// libcorefx.so -> liblegacyeffects.so loads /system/lib64/libsamsungSoundbooster_plus_legacy.so (and the
// SoundBooster EQ, SoundAlive and Dolby legacy libraries) on every speaker output. The vendor effect HAL
// (audiohalservice.qti, libaudioeffecthal.qti.so) only loads AIDL effect libraries, and Samsung lists no
// SoundBooster there (audio_effects_config_sec.xml has Dolby, SoundAlive, MySpace, spatializer). A guest's
// audioserver therefore gets Dolby at most: OneOSSoundFx's SoundBoosterPlus create fails with -3 and the
// speakers play untuned (owner, A36 ColorOS 12-07: "speakers and ringtones super shit").
//
// The vendor partition has the same SoundBoosterPlus as a legacy effect library
// (/vendor/lib64/soundfx/libsamsungSoundbooster_plus.so, AELI, float processing, tuning from
// /vendor/etc/SoundBoosterParam.txt). This library wraps it as an AIDL effect (AOSP EffectImpl, effect HAL V2)
// so the session can list it in the vendor effect HAL's configuration; the guest's audioserver then creates it
// on the speaker outputs like any other effect (OneOSSoundFx, type ee8aeac0, at session 0).
//
// Probe on the A36 (sb_probe, -20 dBFS tones, speaker, float): 60 Hz -3 dB, 150 Hz +10 dB, 1 kHz -2.5 dB,
// 6 kHz +5 dB, left and right speakers tuned apart: the speaker calibration One UI plays with.
// Its EFFECT_CMD_ENABLE answers -38 (SB_init leaves the engine already active); process() runs regardless.
// Only the speaker is processed: any other output device, a call mode, or a non-stereo stream passes through.
#define LOG_TAG "OneOSSoundBooster"

#include <dlfcn.h>
#include <string.h>

#include <algorithm>
#include <memory>
#include <mutex>

#include <android-base/logging.h>

#include "effect-impl/EffectImpl.h"

using aidl::android::hardware::audio::effect::Descriptor;
using aidl::android::hardware::audio::effect::EffectContext;
using aidl::android::hardware::audio::effect::EffectImpl;
using aidl::android::hardware::audio::effect::Flags;
using aidl::android::hardware::audio::effect::IEffect;
using aidl::android::hardware::audio::effect::Parameter;
using aidl::android::hardware::audio::effect::RetCode;
using aidl::android::hardware::audio::effect::CommandId;
using aidl::android::media::audio::common::AudioDeviceDescription;
using aidl::android::media::audio::common::AudioDeviceType;
using aidl::android::media::audio::common::AudioMode;
using aidl::android::media::audio::common::AudioUuid;

namespace {

// Legacy effect API (system/audio_effect.h), laid out as the vendor library expects.
struct legacy_uuid_t {
    uint32_t timeLow;
    uint16_t timeMid, timeHiAndVersion, clockSeq;
    uint8_t node[6];
};
struct legacy_descriptor_t {
    legacy_uuid_t type, uuid;
    uint32_t apiVersion, flags;
    uint16_t cpuLoad, memoryUsage;
    char name[64], implementor[64];
};
struct legacy_buffer_t {
    size_t frameCount;
    void* raw;
};
struct legacy_provider_t {
    void *get, *rel, *cookie;
};
struct legacy_buffer_config_t {
    legacy_buffer_t buffer;
    uint32_t samplingRate, channels;
    legacy_provider_t prov;
    uint8_t format, accessMode;
    uint16_t mask;
};
struct legacy_config_t {
    legacy_buffer_config_t in, out;
};
struct legacy_itf;
typedef legacy_itf** legacy_handle_t;
struct legacy_itf {
    int32_t (*process)(legacy_handle_t, legacy_buffer_t*, legacy_buffer_t*);
    int32_t (*command)(legacy_handle_t, uint32_t, uint32_t, void*, uint32_t*, void*);
    int32_t (*get_descriptor)(legacy_handle_t, legacy_descriptor_t*);
    int32_t (*process_reverse)(legacy_handle_t, legacy_buffer_t*, legacy_buffer_t*);
};
struct legacy_library_t {
    uint32_t tag, version;
    const char *name, *implementor;
    int32_t (*create_effect)(const legacy_uuid_t*, int32_t, int32_t, legacy_handle_t*);
    int32_t (*release_effect)(legacy_handle_t);
    int32_t (*get_descriptor)(const legacy_uuid_t*, legacy_descriptor_t*);
};
enum : uint32_t {
    CMD_INIT = 0, CMD_SET_CONFIG = 1, CMD_RESET = 2, CMD_ENABLE = 3, CMD_DISABLE = 4,
    CMD_SET_DEVICE = 9, CMD_SET_VOLUME = 10, CMD_SET_AUDIO_MODE = 11,
};
constexpr uint32_t kLegacyOutSpeaker = 0x2, kLegacyOutEarpiece = 0x1, kLegacyOutHeadset = 0x4,
                   kLegacyOutHeadphone = 0x8;

constexpr legacy_uuid_t kLegacySbUuid = {0x50de45f0, 0x5d4c, 0x11e5, 0xa837, {0x08, 0x00, 0x20, 0x0c, 0x9a, 0x66}};
const char* kLegacyLib = "/vendor/lib64/soundfx/libsamsungSoundbooster_plus.so";

// type ee8aeac0-5d4b-11e5-a837-0800200c9a66 (Samsung SoundBoosterPlus), implementation as One UI's.
const AudioUuid kSbType = {static_cast<int32_t>(0xee8aeac0), 0x5d4b, 0x11e5, 0xa837, {0x08, 0x00, 0x20, 0x0c, 0x9a, 0x66}};
const AudioUuid kSbImpl = {static_cast<int32_t>(0x50de45f0), 0x5d4c, 0x11e5, 0xa837, {0x08, 0x00, 0x20, 0x0c, 0x9a, 0x66}};

legacy_library_t* legacyLibrary() {
    static std::once_flag once;
    static legacy_library_t* lib = nullptr;
    std::call_once(once, [] {
        void* so = dlopen(kLegacyLib, RTLD_NOW);
        if (!so) {
            LOG(ERROR) << "dlopen " << kLegacyLib << ": " << dlerror();
            return;
        }
        lib = static_cast<legacy_library_t*>(dlsym(so, "AELI"));
        if (!lib) LOG(ERROR) << "no AELI in " << kLegacyLib;
    });
    return lib;
}

Descriptor makeDescriptor() {
    Descriptor d;
    d.common.id.type = kSbType;
    d.common.id.uuid = kSbImpl;
    d.common.flags.type = Flags::Type::INSERT;
    d.common.flags.insert = Flags::Insert::LAST;
    d.common.flags.volume = Flags::Volume::IND;
    d.common.flags.deviceIndication = true;
    d.common.flags.audioModeIndication = true;
    d.common.cpuLoad = 0;
    d.common.memoryUsage = 0;
    d.common.name = "SoundBoosterPlus";
    d.common.implementor = "Samsung (OneOS AIDL)";
    return d;
}
const Descriptor kDescriptor = makeDescriptor();

int32_t legacyCmd(legacy_handle_t h, uint32_t code, uint32_t size, void* data) {
    int32_t reply = 0;
    uint32_t replySize = sizeof(reply);
    int32_t r = (*h)->command(h, code, size, data, &replySize, &reply);
    return r ? r : reply;
}

class SoundBoosterContext final : public EffectContext {
  public:
    SoundBoosterContext(int statusDepth, const Parameter::Common& common) : EffectContext(statusDepth, common) {
        legacy_library_t* lib = legacyLibrary();
        mStereo = mInputChannelCount == 2 && mOutputChannelCount == 2;
        if (!lib || !mStereo) {
            LOG(WARNING) << "passthrough: lib=" << (lib != nullptr) << " channels " << mInputChannelCount << "/"
                         << mOutputChannelCount;
            return;
        }
        int32_t r = lib->create_effect(&kLegacySbUuid, common.session, common.ioHandle, &mHandle);
        if (r || !mHandle) {
            LOG(ERROR) << "create_effect: " << r;
            mHandle = nullptr;
            return;
        }
        legacy_config_t cfg;
        memset(&cfg, 0, sizeof(cfg));
        cfg.in.samplingRate = cfg.out.samplingRate = common.input.base.sampleRate;
        cfg.in.channels = cfg.out.channels = 0x3;  // AUDIO_CHANNEL_OUT_STEREO
        cfg.in.format = cfg.out.format = 5;        // AUDIO_FORMAT_PCM_FLOAT
        cfg.in.accessMode = 2;                     // read
        cfg.out.accessMode = 0;                    // write
        cfg.in.mask = cfg.out.mask = 0x1e;         // rate, channels, format, access mode
        int32_t ri = legacyCmd(mHandle, CMD_INIT, 0, nullptr);
        int32_t rc = legacyCmd(mHandle, CMD_SET_CONFIG, sizeof(cfg), &cfg);
        int32_t re = legacyCmd(mHandle, CMD_ENABLE, 0, nullptr);
        sendDevice();
        LOG(INFO) << "SoundBoosterPlus session " << common.session << " io " << common.ioHandle << " "
                  << common.input.base.sampleRate << " Hz: init " << ri << " config " << rc << " enable " << re;
    }
    ~SoundBoosterContext() override {
        if (mHandle) {
            if (legacy_library_t* lib = legacyLibrary()) lib->release_effect(mHandle);
            mHandle = nullptr;
        }
    }

    RetCode setOutputDevice(const std::vector<AudioDeviceDescription>& devices) override {
        EffectContext::setOutputDevice(devices);
        sendDevice();
        return RetCode::SUCCESS;
    }
    RetCode setAudioMode(const AudioMode& mode) override {
        EffectContext::setAudioMode(mode);
        if (mHandle) {
            uint32_t m = static_cast<uint32_t>(mode);
            legacyCmd(mHandle, CMD_SET_AUDIO_MODE, sizeof(m), &m);
        }
        return RetCode::SUCCESS;
    }
    RetCode setVolumeStereo(const Parameter::VolumeStereo& v) override {
        EffectContext::setVolumeStereo(v);
        if (mHandle) {
            auto fx = [](float f) { return static_cast<uint32_t>(std::clamp(f, 0.0f, 1.0f) * (1 << 24)); };
            uint32_t vol[2] = {fx(v.left), fx(v.right)};
            uint32_t reply[2] = {0, 0};
            uint32_t replySize = sizeof(reply);
            (*mHandle)->command(mHandle, CMD_SET_VOLUME, sizeof(vol), vol, &replySize, reply);
        }
        return RetCode::SUCCESS;
    }
    void reset() {
        if (mHandle) legacyCmd(mHandle, CMD_RESET, 0, nullptr);
    }

    IEffect::Status process(float* in, float* out, int samples) {
        IEffect::Status st = {STATUS_OK, samples, samples};
        bool active = mHandle && mSpeaker && mMode != AudioMode::IN_CALL && mMode != AudioMode::IN_COMMUNICATION &&
                      mMode != AudioMode::CALL_SCREEN;
        if (!active) {
            if (out != in) memcpy(out, in, samples * sizeof(float));
            return st;
        }
        legacy_buffer_t ib = {static_cast<size_t>(samples / 2), in};
        legacy_buffer_t ob = {static_cast<size_t>(samples / 2), out};
        int32_t r = (*mHandle)->process(mHandle, &ib, &ob);
        if (r != 0 && out != in) memcpy(out, in, samples * sizeof(float));
        return st;
    }

  private:
    void sendDevice() {
        uint32_t dev = 0;
        for (const auto& d : mOutputDevice) {
            if (!d.connection.empty()) continue;
            switch (d.type) {
                case AudioDeviceType::OUT_SPEAKER:
                case AudioDeviceType::OUT_SPEAKER_SAFE:
                    dev |= kLegacyOutSpeaker;
                    break;
                case AudioDeviceType::OUT_SPEAKER_EARPIECE:
                    dev |= kLegacyOutEarpiece;
                    break;
                case AudioDeviceType::OUT_HEADSET:
                    dev |= kLegacyOutHeadset;
                    break;
                case AudioDeviceType::OUT_HEADPHONE:
                    dev |= kLegacyOutHeadphone;
                    break;
                default:
                    break;
            }
        }
        // No device yet (the guest's AudioFlinger tells it after the create): the effect is only
        // created on speaker outputs, so speaker until told otherwise.
        if (mOutputDevice.empty()) dev = kLegacyOutSpeaker;
        mSpeaker = (dev & kLegacyOutSpeaker) != 0;
        if (mHandle && dev) legacyCmd(mHandle, CMD_SET_DEVICE, sizeof(dev), &dev);
    }

    legacy_handle_t mHandle = nullptr;
    bool mStereo = false;
    bool mSpeaker = true;
};

class SoundBoosterAidl final : public EffectImpl {
  public:
    ~SoundBoosterAidl() override {
        cleanUp();
    }
    ndk::ScopedAStatus getDescriptor(Descriptor* desc) override {
        *desc = kDescriptor;
        return ndk::ScopedAStatus::ok();
    }
    ndk::ScopedAStatus setParameterSpecific(const Parameter::Specific&) override {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }
    ndk::ScopedAStatus getParameterSpecific(const Parameter::Id&, Parameter::Specific*) override {
        return ndk::ScopedAStatus::fromExceptionCode(EX_ILLEGAL_ARGUMENT);
    }
    std::string getEffectName() override { return "SoundBoosterPlus"; }
    std::shared_ptr<EffectContext> createContext(const Parameter::Common& common) override {
        if (mContext) return mContext;
        mContext = std::make_shared<SoundBoosterContext>(1 /* statusDepth */, common);
        return mContext;
    }
    RetCode releaseContext() override {
        mContext.reset();
        return RetCode::SUCCESS;
    }
    ndk::ScopedAStatus commandImpl(CommandId id) override {
        if (id == CommandId::RESET && mContext) mContext->reset();
        return EffectImpl::commandImpl(id);
    }
    IEffect::Status effectProcessImpl(float* in, float* out, int samples) override {
        if (!mContext) return {EX_NULL_POINTER, 0, 0};
        return mContext->process(in, out, samples);
    }

  private:
    std::shared_ptr<SoundBoosterContext> mContext;
};

}  // namespace

extern "C" binder_exception_t createEffect(const AudioUuid* in_impl_uuid, std::shared_ptr<IEffect>* instanceSpp) {
    if (!in_impl_uuid || *in_impl_uuid != kSbImpl || !instanceSpp) return EX_ILLEGAL_ARGUMENT;
    if (!legacyLibrary()) return EX_UNSUPPORTED_OPERATION;
    *instanceSpp = ndk::SharedRefBase::make<SoundBoosterAidl>();
    return EX_NONE;
}

extern "C" binder_exception_t queryEffect(const AudioUuid* in_impl_uuid, Descriptor* _aidl_return) {
    if (!in_impl_uuid || *in_impl_uuid != kSbImpl || !_aidl_return) return EX_ILLEGAL_ARGUMENT;
    *_aidl_return = kDescriptor;
    return EX_NONE;
}
