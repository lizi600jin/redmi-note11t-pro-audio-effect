// =============================================================================
// xaga_spk_eq Native 64-bit HIDL AudioEffect Library (libspkeq.so)
// Standard Android hardware/audio_effect.h v3.0 C ABI
// Chains strictly AFTER Dolby DAP (EFFECT_FLAG_INSERT_LAST)
// =============================================================================
#include "spkeq_dsp.hpp"

#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#include <vector>

#define LOG_TAG "SpkEqNative"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define ALOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// -----------------------------------------------------------------------------
// Self-contained Android HIDL AudioEffect C ABI (hardware/audio_effect.h v3.0)
// -----------------------------------------------------------------------------
extern "C" {

#define AUDIO_EFFECT_LIBRARY_TAG 0x41454C54u // 'AELT'
#define EFFECT_LIBRARY_API_VERSION 0x00030000u
#define EFFECT_CONTROL_API_VERSION 0x00020000u
#define EFFECT_STRING_LEN_MAX 64

#define EFFECT_FLAG_TYPE_INSERT   (0u << 0)
#define EFFECT_FLAG_INSERT_LAST   (2u << 3)
#define EFFECT_FLAG_VOLUME_IND    (2u << 6)
#define EFFECT_FLAG_DEVICE_IND    (1u << 9)

#define AUDIO_FORMAT_PCM_16_BIT   1u
#define AUDIO_FORMAT_PCM_FLOAT    5u

#define AUDIO_CHANNEL_OUT_STEREO  0x03u

#define EFFECT_BUFFER_ACCESS_WRITE      1u
#define EFFECT_BUFFER_ACCESS_ACCUMULATE 2u

#define EFFECT_CONFIG_BUFFER      0x0001u
#define EFFECT_CONFIG_SMP_RATE    0x0002u
#define EFFECT_CONFIG_CHANNELS    0x0004u
#define EFFECT_CONFIG_FORMAT      0x0008u
#define EFFECT_CONFIG_ACC_MODE    0x0010u

enum {
    EFFECT_CMD_INIT = 0,
    EFFECT_CMD_SET_CONFIG = 1,
    EFFECT_CMD_RESET = 2,
    EFFECT_CMD_ENABLE = 3,
    EFFECT_CMD_DISABLE = 4,
    EFFECT_CMD_SET_PARAM = 5,
    EFFECT_CMD_SET_PARAM_DEFERRED = 6,
    EFFECT_CMD_SET_PARAM_COMMIT = 7,
    EFFECT_CMD_GET_PARAM = 8,
    EFFECT_CMD_SET_DEVICE = 9,
    EFFECT_CMD_SET_VOLUME = 10,
    EFFECT_CMD_SET_AUDIO_MODE = 11,
    EFFECT_CMD_SET_CONFIG_REVERSE = 12,
    EFFECT_CMD_SET_INPUT_DEVICE = 13,
    EFFECT_CMD_GET_CONFIG = 14,
    EFFECT_CMD_GET_CONFIG_REVERSE = 15,
    EFFECT_CMD_GET_FEATURE_SUPPORTED_CONFIGS = 16,
    EFFECT_CMD_GET_FEATURE_CONFIG = 17,
    EFFECT_CMD_SET_FEATURE_CONFIG = 18,
    EFFECT_CMD_SET_AUDIO_SOURCE = 19,
    EFFECT_CMD_OFFLOAD = 20,
    EFFECT_CMD_DUMP = 21,
};

typedef struct effect_uuid_s {
    uint32_t timeLow;
    uint16_t timeMid;
    uint16_t timeHiAndVersion;
    uint16_t clockSeq;
    uint8_t  node[6];
} effect_uuid_t;

typedef struct effect_descriptor_s {
    effect_uuid_t type;
    effect_uuid_t uuid;
    uint32_t apiVersion;
    uint32_t flags;
    uint16_t cpuLoad;
    uint16_t memoryUsage;
    char name[EFFECT_STRING_LEN_MAX];
    char implementor[EFFECT_STRING_LEN_MAX];
} effect_descriptor_t;

typedef struct audio_buffer_s {
    size_t frameCount;
    union {
        void*    raw;
        float*   f32;
        int32_t* s32;
        int16_t* s16;
        uint8_t* u8;
    };
} audio_buffer_t;

typedef struct buffer_provider_s {
    int32_t (*getBuffer)(void* cookie, audio_buffer_t* buffer);
    int32_t (*releaseBuffer)(void* cookie, audio_buffer_t* buffer);
    void* cookie;
} buffer_provider_t;

typedef struct buffer_config_s {
    audio_buffer_t buffer;
    uint32_t samplingRate;
    uint32_t channels;
    buffer_provider_t bufferProvider;
    uint8_t format;
    uint8_t accessMode;
    uint16_t mask;
} buffer_config_t;

typedef struct effect_config_s {
    buffer_config_t inputCfg;
    buffer_config_t outputCfg;
} effect_config_t;

typedef struct effect_interface_s** effect_handle_t;

struct effect_interface_s {
    int32_t (*process)(effect_handle_t self, audio_buffer_t* inBuffer, audio_buffer_t* outBuffer);
    int32_t (*command)(effect_handle_t self, uint32_t cmdCode, uint32_t cmdSize,
                       void* pCmdData, uint32_t* replySize, void* pReplyData);
    int32_t (*get_descriptor)(effect_handle_t self, effect_descriptor_t* pDescriptor);
    int32_t (*process_reverse)(effect_handle_t self, audio_buffer_t* inBuffer, audio_buffer_t* outBuffer);
};

typedef struct audio_effect_library_s {
    uint32_t tag;
    uint32_t version;
    const char* name;
    const char* implementor;
    int32_t (*create_effect)(const effect_uuid_t* uuid, int32_t sessionId,
                             int32_t ioId, effect_handle_t* pHandle);
    int32_t (*release_effect)(effect_handle_t handle);
    int32_t (*get_descriptor)(const effect_uuid_t* uuid, effect_descriptor_t* pDescriptor);
} audio_effect_library_t;

} // extern "C"

namespace {

static const effect_descriptor_t kDescriptor = {
    // type: e5a71400-5b2e-11ef-8a01-0242ac130003
    { spkeq::SPKEQ_TYPE_TIME_LOW, spkeq::SPKEQ_UUID_TIME_MID,
      spkeq::SPKEQ_UUID_TIME_HI, spkeq::SPKEQ_UUID_CLOCK_SEQ,
      { spkeq::SPKEQ_UUID_NODE[0], spkeq::SPKEQ_UUID_NODE[1],
        spkeq::SPKEQ_UUID_NODE[2], spkeq::SPKEQ_UUID_NODE[3],
        spkeq::SPKEQ_UUID_NODE[4], spkeq::SPKEQ_UUID_NODE[5] } },
    // uuid: e5a71401-5b2e-11ef-8a01-0242ac130003
    { spkeq::SPKEQ_IMPL_TIME_LOW, spkeq::SPKEQ_UUID_TIME_MID,
      spkeq::SPKEQ_UUID_TIME_HI, spkeq::SPKEQ_UUID_CLOCK_SEQ,
      { spkeq::SPKEQ_UUID_NODE[0], spkeq::SPKEQ_UUID_NODE[1],
        spkeq::SPKEQ_UUID_NODE[2], spkeq::SPKEQ_UUID_NODE[3],
        spkeq::SPKEQ_UUID_NODE[4], spkeq::SPKEQ_UUID_NODE[5] } },
    EFFECT_CONTROL_API_VERSION,
    EFFECT_FLAG_TYPE_INSERT | EFFECT_FLAG_INSERT_LAST | EFFECT_FLAG_VOLUME_IND | EFFECT_FLAG_DEVICE_IND,
    12, // cpuLoad (0.12 MIPS nominal)
    2,  // memoryUsage (KB)
    "SpkEq Native IIR",
    "xaga_spk_eq"
};

struct SpkEqContext {
    const struct effect_interface_s* itfe;
    effect_config_t config;
    bool enabled;
    spkeq::SpkEqEngine engine;
    int64_t lastStatNs;
    time_t lastMtime;
    long lastMtimeNs;
    uint32_t loadedSeq;
    std::vector<float> tmpIn;
    std::vector<float> tmpOut;
};

static inline int64_t monoNs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
}

static void maybeReloadParams(SpkEqContext* ctx, bool force) {
    int64_t now = monoNs();
    if (!force && (now - ctx->lastStatNs) < 120000000LL) { // poll at most ~8 Hz
        return;
    }
    ctx->lastStatNs = now;

    struct stat st;
    if (stat(spkeq::SPKEQ_PARAMS_PATH, &st) != 0) return;
    if (!force && st.st_mtime == ctx->lastMtime && st.st_mtim.tv_nsec == ctx->lastMtimeNs) {
        return;
    }
    if ((size_t)st.st_size != sizeof(spkeq::SpkEqParamBlock)) return;

    int fd = open(spkeq::SPKEQ_PARAMS_PATH, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    spkeq::SpkEqParamBlock blk;
    ssize_t n = read(fd, &blk, sizeof(blk));
    close(fd);
    if (n != (ssize_t)sizeof(blk)) return;
    if (!spkeq::spkeq_validate_params(&blk)) return;

    ctx->lastMtime = st.st_mtime;
    ctx->lastMtimeNs = st.st_mtim.tv_nsec;
    if (force || blk.seq != ctx->loadedSeq) {
        ctx->engine.applyParams(blk, force);
        ctx->loadedSeq = blk.seq;
        ALOGI("loaded params seq=%u flags=0x%x eq=%u/%u mbc=%u vb=%.2f(%.2f/%.2f) w=%.2f in=%.1f/%.1f hp=%.0f/%.0f",
              blk.seq, blk.flags, blk.eqCountL, blk.eqCountR, blk.mbcCount,
              blk.vbassAmount, blk.vbassWeightL, blk.vbassWeightR, blk.widthAmount,
              blk.inputGainDbL, blk.inputGainDbR, blk.hpfHzL, blk.hpfHzR);
    }
}

static int32_t spkeq_process(effect_handle_t self, audio_buffer_t* inBuffer, audio_buffer_t* outBuffer) {
    SpkEqContext* ctx = (SpkEqContext*)self;
    if (!ctx || !inBuffer || !outBuffer || !inBuffer->raw || !outBuffer->raw) return -EINVAL;

    const size_t frames = inBuffer->frameCount;
    if (frames == 0) return 0;
    const bool accum = (ctx->config.outputCfg.accessMode == EFFECT_BUFFER_ACCESS_ACCUMULATE);

    if (!ctx->enabled) {
        if (ctx->config.inputCfg.format == AUDIO_FORMAT_PCM_FLOAT) {
            if (accum) {
                for (size_t i = 0; i < frames * 2; ++i) outBuffer->f32[i] += inBuffer->f32[i];
            } else if (inBuffer->raw != outBuffer->raw) {
                memcpy(outBuffer->f32, inBuffer->f32, frames * 2 * sizeof(float));
            }
        } else if (ctx->config.inputCfg.format == AUDIO_FORMAT_PCM_16_BIT) {
            if (accum) {
                for (size_t i = 0; i < frames * 2; ++i) {
                    int32_t s = (int32_t)outBuffer->s16[i] + (int32_t)inBuffer->s16[i];
                    outBuffer->s16[i] = (int16_t)(s > 32767 ? 32767 : (s < -32768 ? -32768 : s));
                }
            } else if (inBuffer->raw != outBuffer->raw) {
                memcpy(outBuffer->s16, inBuffer->s16, frames * 2 * sizeof(int16_t));
            }
        }
        return -ENODATA;
    }

    maybeReloadParams(ctx, false);

    if (ctx->config.inputCfg.format == AUDIO_FORMAT_PCM_FLOAT) {
        ctx->engine.processStereo(inBuffer->f32, outBuffer->f32, (int)frames, accum);
        return 0;
    }

    if (ctx->config.inputCfg.format == AUDIO_FORMAT_PCM_16_BIT) {
        if (ctx->tmpIn.size() < frames * 2) {
            ctx->tmpIn.resize(frames * 2);
            ctx->tmpOut.resize(frames * 2);
        }
        for (size_t i = 0; i < frames * 2; ++i) {
            ctx->tmpIn[i] = (float)inBuffer->s16[i] * (1.0f / 32768.0f);
        }
        ctx->engine.processStereo(ctx->tmpIn.data(), ctx->tmpOut.data(), (int)frames, false);
        for (size_t i = 0; i < frames * 2; ++i) {
            float v = ctx->tmpOut[i] * 32768.0f;
            int32_t s = (int32_t)lrintf(v);
            if (accum) s += (int32_t)outBuffer->s16[i];
            outBuffer->s16[i] = (int16_t)(s > 32767 ? 32767 : (s < -32768 ? -32768 : s));
        }
        return 0;
    }

    return -EINVAL;
}

static int32_t spkeq_command(effect_handle_t self, uint32_t cmdCode, uint32_t cmdSize,
                             void* pCmdData, uint32_t* replySize, void* pReplyData) {
    SpkEqContext* ctx = (SpkEqContext*)self;
    if (!ctx) return -EINVAL;

    switch (cmdCode) {
        case EFFECT_CMD_INIT:
            if (!replySize || *replySize < sizeof(int32_t) || !pReplyData) return -EINVAL;
            *(int32_t*)pReplyData = 0;
            *replySize = sizeof(int32_t);
            return 0;

        case EFFECT_CMD_SET_CONFIG: {
            if (!pCmdData || cmdSize < sizeof(effect_config_t) || !replySize || *replySize < sizeof(int32_t) || !pReplyData) {
                return -EINVAL;
            }
            const effect_config_t* cfg = (const effect_config_t*)pCmdData;
            if (cfg->inputCfg.channels != AUDIO_CHANNEL_OUT_STEREO ||
                cfg->outputCfg.channels != AUDIO_CHANNEL_OUT_STEREO ||
                cfg->inputCfg.format != cfg->outputCfg.format ||
                (cfg->inputCfg.format != AUDIO_FORMAT_PCM_FLOAT && cfg->inputCfg.format != AUDIO_FORMAT_PCM_16_BIT)) {
                *(int32_t*)pReplyData = -EINVAL;
                *replySize = sizeof(int32_t);
                return 0;
            }
            ctx->config = *cfg;
            ctx->engine.prepare((double)cfg->inputCfg.samplingRate);
            maybeReloadParams(ctx, true);
            ALOGI("SET_CONFIG sr=%u fmt=%u acc=%u",
                  cfg->inputCfg.samplingRate, cfg->inputCfg.format, cfg->outputCfg.accessMode);
            *(int32_t*)pReplyData = 0;
            *replySize = sizeof(int32_t);
            return 0;
        }

        case EFFECT_CMD_GET_CONFIG:
            if (!replySize || *replySize < sizeof(effect_config_t) || !pReplyData) return -EINVAL;
            *(effect_config_t*)pReplyData = ctx->config;
            *replySize = sizeof(effect_config_t);
            return 0;

        case EFFECT_CMD_RESET:
            ctx->engine.reset();
            return 0;

        case EFFECT_CMD_ENABLE:
            if (!replySize || *replySize < sizeof(int32_t) || !pReplyData) return -EINVAL;
            ctx->enabled = true;
            maybeReloadParams(ctx, true);
            *(int32_t*)pReplyData = 0;
            *replySize = sizeof(int32_t);
            ALOGI("ENABLE");
            return 0;

        case EFFECT_CMD_DISABLE:
            if (!replySize || *replySize < sizeof(int32_t) || !pReplyData) return -EINVAL;
            ctx->enabled = false;
            ctx->engine.reset();
            *(int32_t*)pReplyData = 0;
            *replySize = sizeof(int32_t);
            ALOGI("DISABLE");
            return 0;

        case EFFECT_CMD_SET_DEVICE:
        case EFFECT_CMD_SET_VOLUME:
        case EFFECT_CMD_SET_AUDIO_MODE:
        case EFFECT_CMD_SET_PARAM:
        case EFFECT_CMD_SET_PARAM_DEFERRED:
        case EFFECT_CMD_SET_PARAM_COMMIT:
        case EFFECT_CMD_OFFLOAD:
            if (replySize && *replySize >= sizeof(int32_t) && pReplyData) {
                *(int32_t*)pReplyData = 0;
                *replySize = sizeof(int32_t);
            }
            return 0;

        case EFFECT_CMD_GET_PARAM:
            if (replySize) *replySize = 0;
            return -EINVAL;

        default:
            return -EINVAL;
    }
}

static int32_t spkeq_get_descriptor(effect_handle_t self, effect_descriptor_t* pDescriptor) {
    if (!self || !pDescriptor) return -EINVAL;
    *pDescriptor = kDescriptor;
    return 0;
}

static const struct effect_interface_s kEffectInterface = {
    spkeq_process,
    spkeq_command,
    spkeq_get_descriptor,
    nullptr
};

static int32_t lib_create_effect(const effect_uuid_t* uuid, int32_t sessionId,
                                 int32_t ioId, effect_handle_t* pHandle) {
    if (!uuid || !pHandle) return -EINVAL;
    if (memcmp(uuid, &kDescriptor.uuid, sizeof(effect_uuid_t)) != 0) return -ENOENT;

    SpkEqContext* ctx = new (std::nothrow) SpkEqContext();
    if (!ctx) return -ENOMEM;
    memset(&ctx->config, 0, sizeof(ctx->config));
    ctx->itfe = &kEffectInterface;
    ctx->enabled = false;
    ctx->lastStatNs = 0;
    ctx->lastMtime = 0;
    ctx->lastMtimeNs = 0;
    ctx->loadedSeq = 0;
    ctx->config.inputCfg.samplingRate = 48000;
    ctx->config.inputCfg.channels = AUDIO_CHANNEL_OUT_STEREO;
    ctx->config.inputCfg.format = AUDIO_FORMAT_PCM_FLOAT;
    ctx->config.inputCfg.accessMode = EFFECT_BUFFER_ACCESS_WRITE;
    ctx->config.inputCfg.mask = EFFECT_CONFIG_SMP_RATE | EFFECT_CONFIG_CHANNELS |
                                EFFECT_CONFIG_FORMAT | EFFECT_CONFIG_ACC_MODE;
    ctx->config.outputCfg = ctx->config.inputCfg;
    ctx->engine.prepare(48000.0);
    maybeReloadParams(ctx, true);

    *pHandle = (effect_handle_t)ctx;
    ALOGI("create_effect session=%d io=%d -> ok", sessionId, ioId);
    return 0;
}

static int32_t lib_release_effect(effect_handle_t handle) {
    SpkEqContext* ctx = (SpkEqContext*)handle;
    if (!ctx) return -EINVAL;
    ALOGI("release_effect");
    delete ctx;
    return 0;
}

static int32_t lib_get_descriptor(const effect_uuid_t* uuid, effect_descriptor_t* pDescriptor) {
    if (!uuid || !pDescriptor) return -EINVAL;
    if (memcmp(uuid, &kDescriptor.uuid, sizeof(effect_uuid_t)) != 0) return -ENOENT;
    *pDescriptor = kDescriptor;
    return 0;
}

} // anonymous namespace

extern "C" __attribute__((visibility("default")))
audio_effect_library_t AELI = {
    .tag = AUDIO_EFFECT_LIBRARY_TAG,
    .version = EFFECT_LIBRARY_API_VERSION,
    .name = "SpkEq Native IIR Library (xaga)",
    .implementor = "xaga_spk_eq",
    .create_effect = lib_create_effect,
    .release_effect = lib_release_effect,
    .get_descriptor = lib_get_descriptor,
};
