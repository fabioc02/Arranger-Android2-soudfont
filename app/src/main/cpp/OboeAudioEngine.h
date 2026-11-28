#ifndef OBOE_AUDIO_ENGINE_H
#define OBOE_AUDIO_ENGINE_H

#include <oboe/Oboe.h>
#include "SynthCore.h"
#include <memory>
#include <atomic>
#include <cstdint>

namespace arranger {

class OboeAudioEngine : public oboe::AudioStreamCallback {
public:
    OboeAudioEngine();
    virtual ~OboeAudioEngine();

    bool start(int sampleRate = 48000, int framesPerBurst = 192);
    void stop();
    bool isRunning() const { return isRunning_.load(std::memory_order_acquire); }
    bool isExclusiveMode() const { return isExclusiveMode_.load(std::memory_order_acquire); }
    int32_t getXRunCount() const { return lastXRunCount_.load(std::memory_order_relaxed); }

    SynthCore& getSynthCore() { return synthCore_; }

    // AudioStreamDataCallback interface (runs on SCHED_FIFO real-time audio thread)
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream *audioStream,
        void *audioData,
        int32_t numFrames) override;

    void onErrorAfterClose(oboe::AudioStream *audioStream, oboe::Result error) override;

private:
    std::shared_ptr<oboe::AudioStream> stream_;
    SynthCore synthCore_;
    std::atomic<bool> isRunning_{false};
    std::atomic<bool> isReconnecting_{false};
    std::atomic<bool> isExclusiveMode_{false};
    std::atomic<int32_t> lastXRunCount_{0};
    int sampleRate_ = 48000;
    int32_t framesPerBurst_ = 192;
    int32_t maxBufferSizeFrames_ = 768;
    uint32_t callbackCounter_ = 0;
    bool ftzConfigured_ = false;
};

} // namespace arranger

#endif // OBOE_AUDIO_ENGINE_H
