#include "OboeAudioEngine.h"
#include <android/log.h>
#include <thread>
#include <algorithm>

#if defined(__SSE__) || defined(__x86_64__) || defined(_M_X64)
#include <xmmintrin.h>
#endif

#define TAG "ArrangerOboeEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace arranger {

// Enable CPU hardware Flush-To-Zero (FTZ) / Denormals-Are-Zero (DAZ) on the real-time Oboe thread.
// Eliminates 10x-100x microcode trap stalls when reverb/filter/envelope tails decay into subnormals.
static inline void enableHardwareFlushToZero() {
#if defined(__aarch64__)
    uint64_t fpcr = 0;
    __asm__ __volatile__("mrs %0, fpcr" : "=r"(fpcr));
    fpcr |= (1ULL << 24); // FZ bit (Flush-to-zero)
    __asm__ __volatile__("msr fpcr, %0" : : "r"(fpcr));
#elif defined(__arm__) && defined(__VFP_FP__) && !defined(__SOFTFP__)
    uint32_t fpscr = 0;
    __asm__ __volatile__("vmrs %0, fpscr" : "=r"(fpscr));
    fpscr |= (1U << 24); // FZ bit
    __asm__ __volatile__("vmsr fpscr, %0" : : "r"(fpscr));
#elif defined(__SSE__) || defined(__x86_64__)
    unsigned int mxcsr = _mm_getcsr();
    mxcsr |= 0x8040u; // FTZ (bit 15) + DAZ (bit 6)
    _mm_setcsr(mxcsr);
#endif
}

OboeAudioEngine::OboeAudioEngine() = default;

OboeAudioEngine::~OboeAudioEngine() {
    stop();
}

bool OboeAudioEngine::start(int sampleRate, int framesPerBurst) {
    if (isRunning_.load(std::memory_order_acquire)) {
        return true;
    }

    auto openWithSharingMode = [&](oboe::SharingMode mode) -> oboe::Result {
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
               ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
               ->setSharingMode(mode)
               ->setFormat(oboe::AudioFormat::Float)
               ->setChannelCount(oboe::ChannelCount::Stereo)
               ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
               ->setUsage(oboe::Usage::Media)
               ->setContentType(oboe::ContentType::Music)
               ->setCallback(this);
        if (sampleRate > 0) {
            builder.setSampleRate(sampleRate);
        }
        return builder.openStream(stream_);
    };

    // Request Exclusive mode first for native embedded-grade minimal jitter; fall back cleanly to Shared.
    oboe::Result result = openWithSharingMode(oboe::SharingMode::Exclusive);
    if (result != oboe::Result::OK || !stream_) {
        LOGW("Exclusive Oboe stream unavailable (%s), falling back to Shared LowLatency",
             oboe::convertToText(result));
        result = openWithSharingMode(oboe::SharingMode::Shared);
        if (result != oboe::Result::OK || !stream_) {
            LOGE("Failed to open Oboe stream: %s", oboe::convertToText(result));
            return false;
        }
    }

    const bool gotExclusive = (stream_->getSharingMode() == oboe::SharingMode::Exclusive);
    isExclusiveMode_.store(gotExclusive, std::memory_order_release);

    int32_t actualRate = stream_->getSampleRate();
    sampleRate_ = (actualRate > 0) ? actualRate : (sampleRate > 0 ? sampleRate : 48000);
    synthCore_.initialize(sampleRate_);

    // Start at 3 bursts (rock-solid ~6ms headroom on mobile SoCs) and allow adaptive XRun auto-tuning
    // up to 5 bursts (capped by stream capacity) if the OS scheduler ever causes a transient underrun.
    int32_t burst = stream_->getFramesPerBurst();
    if (burst <= 0) {
        burst = (framesPerBurst > 0) ? framesPerBurst : 192;
    }
    framesPerBurst_ = burst;
    const int32_t capacity = stream_->getBufferCapacityInFrames();
    maxBufferSizeFrames_ = (capacity > 0) ? std::min(capacity, std::max(burst * 5, 640)) : std::max(burst * 5, 640);
    const int32_t initialBuffer = std::min(maxBufferSizeFrames_, std::max(burst * 3, 256));
    stream_->setBufferSizeInFrames(initialBuffer);

    lastXRunCount_.store(0, std::memory_order_relaxed);
    callbackCounter_ = 0;
    ftzConfigured_ = false;

    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("Failed to start Oboe stream: %s", oboe::convertToText(result));
        stream_->close();
        stream_.reset();
        return false;
    }

    isRunning_.store(true, std::memory_order_release);
    LOGI("Oboe Embedded Stream started: rate=%d, burst=%d, buf=%d/%d, mode=%s, API=%s",
         stream_->getSampleRate(),
         burst,
         stream_->getBufferSizeInFrames(),
         capacity,
         gotExclusive ? "Exclusive" : "Shared",
         (stream_->getAudioApi() == oboe::AudioApi::AAudio ? "AAudio" : "OpenSLES"));
    return true;
}

void OboeAudioEngine::stop() {
    if (!isRunning_.exchange(false, std::memory_order_acq_rel)) {
        return;
    }

    if (stream_) {
        stream_->requestStop();
        stream_->close();
        stream_.reset();
    }
    isExclusiveMode_.store(false, std::memory_order_release);
    LOGI("Oboe Audio Stream stopped");
}

oboe::DataCallbackResult OboeAudioEngine::onAudioReady(
    oboe::AudioStream *audioStream,
    void *audioData,
    int32_t numFrames) {

    if (!ftzConfigured_) {
        enableHardwareFlushToZero();
        ftzConfigured_ = true;
    }

    float *floatData = static_cast<float*>(audioData);
    synthCore_.render(floatData, numFrames);

    // Lightweight periodic XRun monitor & adaptive burst margin (every 64 callbacks = ~250ms).
    // If the device suffers an OS preemption glitch, step up by 1 burst so live audio stays rock-solid.
    if ((++callbackCounter_ & 63u) == 0u && audioStream != nullptr) {
        auto xrunResult = audioStream->getXRunCount();
        if (xrunResult) {
            const int32_t currentXRuns = xrunResult.value();
            const int32_t prevXRuns = lastXRunCount_.exchange(currentXRuns, std::memory_order_relaxed);
            if (currentXRuns > prevXRuns && framesPerBurst_ > 0) {
                const int32_t curBuf = audioStream->getBufferSizeInFrames();
                if (curBuf > 0 && curBuf < maxBufferSizeFrames_) {
                    const int32_t nextBuf = std::min(maxBufferSizeFrames_, curBuf + framesPerBurst_);
                    audioStream->setBufferSizeInFrames(nextBuf);
                }
            }
        }
    }

    return oboe::DataCallbackResult::Continue;
}

void OboeAudioEngine::onErrorAfterClose(oboe::AudioStream *audioStream, oboe::Result error) {
    LOGE("Oboe stream closed due to error: %s", oboe::convertToText(error));
    isRunning_.store(false, std::memory_order_release);
    if (error == oboe::Result::ErrorDisconnected && !isReconnecting_.exchange(true)) {
        std::thread([this]() {
            if (stream_) {
                stream_->close();
                stream_.reset();
            }
            start(sampleRate_, framesPerBurst_);
            isReconnecting_.store(false, std::memory_order_release);
        }).detach();
    }
}

} // namespace arranger
