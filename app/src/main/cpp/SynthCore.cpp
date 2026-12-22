#include "SynthCore.h"
#include "ClaviaNordDecoder.h"
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <sstream>
#include <sys/stat.h>
#include <sys/mman.h>
#include <fcntl.h>
#include <unistd.h>

namespace arranger {

MappedFile::~MappedFile() {
    if (data != nullptr && data != MAP_FAILED && size > 0) {
        munmap(data, size);
        data = nullptr;
        size = 0;
    }
}

static constexpr float PI = 3.14159265358979323846f;
static constexpr float TWO_PI = 6.28318530717958647692f;

// Transparent Master Soft Limiter (100% linear up to 0.85f, smooth soft knee up to 0.99f)
static inline float masterSoftLimit(float x) {
    constexpr float threshold = 0.85f;
    constexpr float maxPeak = 0.99f;
    const float absX = std::abs(x);
    if (absX <= threshold) {
        return x;
    }
    const float excess = (absX - threshold) / (1.0f - threshold);
    const float compressed = excess / (1.0f + excess);
    const float limited = threshold + compressed * (maxPeak - threshold);
    return (x < 0.0f) ? -limited : limited;
}

void NativeStereoReverb::init(int sampleRate) {
    static constexpr int kCombLengthsL[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
    static constexpr int kCombLengthsR[8] = {1139, 1211, 1300, 1379, 1445, 1514, 1580, 1640};
    static constexpr int kAllpassLengthsL[4] = {556, 441, 341, 225};
    static constexpr int kAllpassLengthsR[4] = {579, 464, 364, 248};

    const int sr = (sampleRate > 8000) ? sampleRate : 48000;
    for (int i = 0; i < 8; ++i) {
        combsL_[i].resize((kCombLengthsL[i] * sr) / 44100);
        combsR_[i].resize((kCombLengthsR[i] * sr) / 44100);
    }
    for (int i = 0; i < 4; ++i) {
        allpassesL_[i].resize((kAllpassLengthsL[i] * sr) / 44100);
        allpassesR_[i].resize((kAllpassLengthsR[i] * sr) / 44100);
    }
}

void NativeStereoReverb::clear() {
    for (int i = 0; i < 8; ++i) {
        combsL_[i].clear();
        combsR_[i].clear();
    }
    for (int i = 0; i < 4; ++i) {
        allpassesL_[i].clear();
        allpassesR_[i].clear();
    }
}

void NativeStereoChorus::init(int sampleRate) {
    sampleRate_ = (sampleRate > 8000) ? sampleRate : 48000;
    maxDelaySamples_ = std::max(256, static_cast<int>(sampleRate_ * 0.040));
    delayL_.assign(maxDelaySamples_, 0.0f);
    delayR_.assign(maxDelaySamples_, 0.0f);
    writeIdx_ = 0;
    oscSin_ = 0.0f;
    oscCos_ = 1.0f;
    beginBlock(64);
}

void NativeStereoChorus::clear() {
    std::fill(delayL_.begin(), delayL_.end(), 0.0f);
    std::fill(delayR_.begin(), delayR_.end(), 0.0f);
    writeIdx_ = 0;
    oscSin_ = 0.0f;
    oscCos_ = 1.0f;
}

void NativeStereoChorus::beginBlock(int32_t /*blockFrames*/) {
    if (sampleRate_ <= 0) return;
    const float w = (TWO_PI * rateHz) / static_cast<float>(sampleRate_);
    rotSin_ = std::sin(w);
    rotCos_ = std::cos(w);
    depthSamples_ = std::clamp(depthMs * 0.001f * static_cast<float>(sampleRate_), 1.0f, maxDelaySamples_ * 0.4f);
    baseDelay_ = depthSamples_ + 2.0f;

    // Renormalize quadrature phasor once per block to eliminate floating-point drift
    const float mag2 = oscSin_ * oscSin_ + oscCos_ * oscCos_;
    if (mag2 > 1e-6f) {
        const float invMag = 1.0f / std::sqrt(mag2);
        oscSin_ *= invMag;
        oscCos_ *= invMag;
    } else {
        oscSin_ = 0.0f;
        oscCos_ = 1.0f;
    }
}

void NativeStereoChorus::processFrame(float inL, float inR, float& outWetL, float& outWetR) {
    if (maxDelaySamples_ <= 4) {
        outWetL = 0.0f;
        outWetR = 0.0f;
        return;
    }

    // Trig-free quadrature oscillator (2 multiplies + 2 adds per sample)
    const float modL = oscSin_ * depthSamples_;
    const float modR = oscCos_ * depthSamples_;
    const float nextSin = oscSin_ * rotCos_ + oscCos_ * rotSin_;
    const float nextCos = oscCos_ * rotCos_ - oscSin_ * rotSin_;
    oscSin_ = nextSin;
    oscCos_ = nextCos;

    float readPosL = static_cast<float>(writeIdx_) - (baseDelay_ + modL);
    if (readPosL < 0.0f) readPosL += static_cast<float>(maxDelaySamples_);
    float readPosR = static_cast<float>(writeIdx_) - (baseDelay_ + modR);
    if (readPosR < 0.0f) readPosR += static_cast<float>(maxDelaySamples_);

    int i0L = static_cast<int>(readPosL);
    const float fracL = readPosL - static_cast<float>(i0L);
    if (i0L >= maxDelaySamples_) i0L -= maxDelaySamples_;
    int i1L = i0L + 1;
    if (i1L >= maxDelaySamples_) i1L = 0;
    const float delayedL = delayL_[i0L] + fracL * (delayL_[i1L] - delayL_[i0L]);

    int i0R = static_cast<int>(readPosR);
    const float fracR = readPosR - static_cast<float>(i0R);
    if (i0R >= maxDelaySamples_) i0R -= maxDelaySamples_;
    int i1R = i0R + 1;
    if (i1R >= maxDelaySamples_) i1R = 0;
    const float delayedR = delayR_[i0R] + fracR * (delayR_[i1R] - delayR_[i0R]);

    delayL_[writeIdx_] = flushDenormal(inL + (delayedL * feedback));
    delayR_[writeIdx_] = flushDenormal(inR + (delayedR * feedback));
    if (++writeIdx_ >= maxDelaySamples_) writeIdx_ = 0;

    outWetL = delayedL * wetMix;
    outWetR = delayedR * wetMix;
}

SynthCore::SynthCore() {
    for (uint32_t i = 0; i < CMD_QUEUE_SIZE; ++i) {
        cmdSlots_[i].sequence.store(i, std::memory_order_relaxed);
    }
    for (int c = 0; c < NUM_CHANNELS; ++c) {
        activeZoneTables_[c].store(nullptr, std::memory_order_relaxed);
    }
    reverb_.init(sampleRate_);
    chorus_.init(sampleRate_);
    nordDspEngine_.init(sampleRate_);
    handleResetEngine();
}

SynthCore::~SynthCore() = default;

void SynthCore::initialize(int sampleRate) {
    sampleRate_ = (sampleRate > 0) ? sampleRate : 48000;
    sampleRateF_ = static_cast<float>(sampleRate_);
    reverb_.init(sampleRate_);
    chorus_.init(sampleRate_);
    nordDspEngine_.init(sampleRate_);
    reverbTailFrames_ = 0;
    chorusTailFrames_ = 0;
}

void SynthCore::reset() {
    // Signal audio thread to reset cleanly (never mutate voices_ directly from non-audio threads!)
    pendingStopChannelMask_.fetch_or(0xFFFFFFFFu, std::memory_order_release);
    pushCommand(MidiCmdType::RESET_ENGINE, -1);
}

void SynthCore::handleResetEngine() {
    for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
        voices_[i].stop();
    }
    for (int c = 0; c < NUM_CHANNELS; ++c) {
        bool isDrum = (c == 8 || c == 9 || c == 17);
        channels_[c].volume = 1.0f;
        channels_[c].pan = 0.0f;
        channels_[c].expression = 1.0f;
        channels_[c].pitchBend = 0.0f;
        channels_[c].modulation = 0.0f;
        channels_[c].vibratoOffset = 0.0f;
        channels_[c].reverbSend = 0.0f;
        channels_[c].chorusSend = 0.0f;
        channels_[c].dspSend = 0.0f;
        channels_[c].sustainPedal = false;
        channels_[c].program = 0;
        channels_[c].isDrumChannel = isDrum;
        channels_[c].roundRobinEnabled = isDrum;
    }
    for (int k = 0; k < 128; ++k) {
        drumTuning_[k] = DrumKeyTuning{};
    }
    drumRR_.reset();
    reverb_.clear();
    chorus_.clear();
    nordDspEngine_.clearState();
    reverbTailFrames_ = 0;
    chorusTailFrames_ = 0;
    activeVoiceCount_.store(0, std::memory_order_relaxed);
}

// ============================================================================
// Wait-Free Consumer / Lock-Free MPSC Bounded Command Ring Buffer
// ============================================================================

bool SynthCore::pushCommand(MidiCmdType type, int channel, int data1, int data2,
                            int data3, int data4, int data5, int data6) {
    uint32_t pos = cmdWritePos_.load(std::memory_order_relaxed);
    for (int attempts = 0; attempts < 64; ++attempts) {
        CmdSlot& slot = cmdSlots_[pos & CMD_QUEUE_MASK];
        const uint32_t seq = slot.sequence.load(std::memory_order_acquire);
        const int32_t diff = static_cast<int32_t>(seq) - static_cast<int32_t>(pos);
        if (diff == 0) {
            if (cmdWritePos_.compare_exchange_weak(pos, pos + 1, std::memory_order_relaxed)) {
                slot.cmd.type = type;
                slot.cmd.channel = static_cast<int16_t>(channel);
                slot.cmd.data1 = static_cast<int16_t>(data1);
                slot.cmd.data2 = static_cast<int16_t>(data2);
                slot.cmd.data3 = static_cast<int16_t>(data3);
                slot.cmd.data4 = static_cast<int16_t>(data4);
                slot.cmd.data5 = static_cast<int16_t>(data5);
                slot.cmd.data6 = static_cast<int16_t>(data6);
                slot.sequence.store(pos + 1, std::memory_order_release);
                return true;
            }
        } else if (diff < 0) {
            // Ring buffer full (4096 pending events): drop cleanly rather than stalling or leaking RAM
            droppedCmdCount_.fetch_add(1, std::memory_order_relaxed);
            return false;
        } else {
            pos = cmdWritePos_.load(std::memory_order_relaxed);
        }
    }
    droppedCmdCount_.fetch_add(1, std::memory_order_relaxed);
    return false;
}

void SynthCore::drainCommands() {
    uint32_t readPos = cmdReadPos_.load(std::memory_order_relaxed);
    uint32_t processed = 0;

    while (processed < MAX_COMMANDS_PER_CALLBACK) {
        CmdSlot& slot = cmdSlots_[readPos & CMD_QUEUE_MASK];
        const uint32_t seq = slot.sequence.load(std::memory_order_acquire);
        const int32_t diff = static_cast<int32_t>(seq) - static_cast<int32_t>(readPos + 1);
        if (diff != 0) {
            break; // No more committed commands ready
        }

        const MidiCmd cmd = slot.cmd;
        slot.sequence.store(readPos + CMD_QUEUE_SIZE, std::memory_order_release);
        ++readPos;
        ++processed;

        switch (cmd.type) {
            case MidiCmdType::NOTE_ON:
                handleNoteOn(cmd.channel, cmd.data1, cmd.data2);
                break;
            case MidiCmdType::NOTE_OFF:
                handleNoteOff(cmd.channel, cmd.data1);
                break;
            case MidiCmdType::CONTROL_CHANGE:
                handleControlChange(cmd.channel, cmd.data1, cmd.data2);
                break;
            case MidiCmdType::PITCH_BEND:
                handlePitchBend(cmd.channel, cmd.data1);
                break;
            case MidiCmdType::PROGRAM_CHANGE:
                handleProgramChange(cmd.channel, cmd.data1);
                break;
            case MidiCmdType::ALL_NOTES_OFF:
                handleAllNotesOff(cmd.channel);
                break;
            case MidiCmdType::DRUM_KEY_TUNING:
                handleDrumKeyTuning(cmd.channel, cmd.data1, cmd.data2, cmd.data3, cmd.data4, cmd.data5, cmd.data6);
                break;
            case MidiCmdType::RESET_DRUM_TUNING:
                for (int k = 0; k < 128; ++k) {
                    drumTuning_[k] = DrumKeyTuning{};
                }
                break;
            case MidiCmdType::SET_DRUM_RR:
                drumRR_.setEnabled(cmd.data1 != 0);
                break;
            case MidiCmdType::SET_CHANNEL_RR:
                if (cmd.channel >= 0 && cmd.channel < NUM_CHANNELS) {
                    channels_[cmd.channel].roundRobinEnabled = (cmd.data1 != 0);
                }
                break;
            case MidiCmdType::SET_CHANNEL_DRUM_MODE:
                if (cmd.channel >= 0 && cmd.channel < NUM_CHANNELS) {
                    channels_[cmd.channel].isDrumChannel = (cmd.data1 != 0) || (cmd.channel == 17);
                }
                break;
            case MidiCmdType::RESET_DRUM_RR:
                drumRR_.reset();
                break;
            case MidiCmdType::SET_MAX_POLYPHONY: {
                int clamped = std::clamp(static_cast<int>(cmd.data1), 16, ABSOLUTE_MAX_VOICES);
                if (clamped < maxActiveVoices_) {
                    for (int i = clamped; i < ABSOLUTE_MAX_VOICES; ++i) {
                        voices_[i].stop();
                    }
                }
                maxActiveVoices_ = clamped;
                break;
            }
            case MidiCmdType::RESET_ENGINE:
                handleResetEngine();
                break;
        }
    }

    if (processed > 0) {
        cmdReadPos_.store(readPos, std::memory_order_relaxed);
    }
}

void SynthCore::applyPendingParamUpdatesOnAudioThread() {
    // 1. Guaranteed-delivery voice stops (triggered by clearChannelZones / clearAllSamples)
    const uint32_t stopMask = pendingStopChannelMask_.exchange(0u, std::memory_order_acq_rel);
    if (stopMask != 0u) {
        for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
            if (voices_[i].active) {
                const int ch = voices_[i].channel;
                if (ch >= 0 && ch < NUM_CHANNELS && ((stopMask & (1u << ch)) != 0u)) {
                    voices_[i].stop();
                }
            }
        }
        for (int c = 0; c < NUM_CHANNELS; ++c) {
            if ((stopMask & (1u << c)) != 0u) {
                channels_[c].sustainPedal = false;
            }
        }
    }

    // 2. Pending Channel Synth Params (non-blocking try_lock on paramWriteMutex_; if busy, picks up next 4ms callback)
    const uint32_t dirtySynth = dirtySynthParamsMask_.load(std::memory_order_acquire);
    const bool dirtyRev = dirtyReverb_.load(std::memory_order_acquire);
    const bool dirtyCho = dirtyChorus_.load(std::memory_order_acquire);

    if (dirtySynth != 0u || dirtyRev || dirtyCho) {
        std::unique_lock<std::mutex> lock(paramWriteMutex_, std::try_to_lock);
        if (lock.owns_lock()) {
            if (dirtySynth != 0u) {
                const uint32_t mask = dirtySynthParamsMask_.exchange(0u, std::memory_order_acq_rel);
                for (int c = 0; c < NUM_CHANNELS; ++c) {
                    if ((mask & (1u << c)) != 0u) {
                        handleApplyChannelSynthParams(c, pendingSynthParams_[c]);
                    }
                }
            }
            if (dirtyReverb_.exchange(false, std::memory_order_acq_rel)) {
                reverb_.roomSize = pendingReverb_.roomSize;
                reverb_.damp = pendingReverb_.damp;
                reverb_.wetLevel = pendingReverb_.wetLevel;
            }
            if (dirtyChorus_.exchange(false, std::memory_order_acq_rel)) {
                chorus_.rateHz = pendingChorus_.rateHz;
                chorus_.depthMs = pendingChorus_.depthMs;
                chorus_.feedback = pendingChorus_.feedback;
                chorus_.wetMix = pendingChorus_.wetMix;
            }
        }
    }
}

void SynthCore::handleDrumKeyTuning(int note, int pitchCoarse, int pitchFine, int level, int pan, int reverb, int chorus) {
    if (note < 0 || note > 127) return;
    drumTuning_[note].pitchCoarse = std::clamp(pitchCoarse, 0, 127);
    drumTuning_[note].pitchFine = std::clamp(pitchFine, 0, 127);
    drumTuning_[note].level = std::clamp(level, 0, 127);
    drumTuning_[note].pan = std::clamp(pan, 0, 127);
    drumTuning_[note].reverb = std::clamp(reverb, 0, 127);
    drumTuning_[note].chorus = std::clamp(chorus, 0, 127);

    const float drumCoarseSemis = static_cast<float>(drumTuning_[note].pitchCoarse - 64);
    const float drumFineSemis = static_cast<float>(drumTuning_[note].pitchFine - 64) / 100.0f;
    const double totalDrumSemis = static_cast<double>(drumCoarseSemis + drumFineSemis);
    const double pitchFactor = std::pow(2.0, totalDrumSemis / 12.0);

    for (int i = 0; i < maxActiveVoices_; ++i) {
        if (voices_[i].active && voices_[i].note == note &&
            (voices_[i].channel == 8 || voices_[i].channel == 9 || voices_[i].channel == 17 ||
             channels_[voices_[i].channel].isDrumChannel)) {
            if (voices_[i].sample != nullptr) {
                voices_[i].stepRate = voices_[i].baseStepRate * pitchFactor;
            }
        }
    }
}

void SynthCore::handleApplyChannelSynthParams(int channel, const ChannelSynthParams& p) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    channels_[channel].synthParams = p;

    const float atkRate = std::clamp(1.0f / std::max(1.0f, p.attackSec * sampleRateF_), 0.00005f, 1.0f);
    const float decRate = std::clamp(1.0f / std::max(1.0f, p.decaySec * sampleRateF_), 0.00001f, 1.0f);
    const float relRate = std::clamp(1.0f / std::max(1.0f, p.releaseSec * sampleRateF_), 0.00001f, 1.0f);
    const bool fltOn = p.customEnabled && (p.cutoffHz < 17800.0f || p.resonance > 0.03f || p.filterType != 0 || std::abs(p.filterEnvAmount) > 0.02f);
    const float qVal = std::clamp(1.0f - p.resonance * 0.88f, 0.12f, 1.0f);

    for (int i = 0; i < maxActiveVoices_; ++i) {
        if (voices_[i].active && voices_[i].channel == channel) {
            if (p.customEnabled) {
                voices_[i].attackRate = atkRate;
                voices_[i].decayRate = decRate;
                voices_[i].sustainLevel = p.sustainLevel;
                voices_[i].releaseRate = relRate;
                voices_[i].filterActive = fltOn;
                voices_[i].filterType = p.filterType;
                voices_[i].svfQ = qVal;
                voices_[i].drive = p.driveGain;
            } else {
                voices_[i].filterActive = false;
                voices_[i].drive = 0.0f;
            }
        }
    }
}

// ============================================================================
// Thread-Safe Public Parameter Setters (NEVER touch audio-thread voice state!)
// ============================================================================

void SynthCore::setDrumKeyTuning(int note, int pitchCoarse, int pitchFine, int level, int pan, int reverb, int chorus) {
    if (note < 0 || note > 127) return;
    pushCommand(MidiCmdType::DRUM_KEY_TUNING, note, pitchCoarse, pitchFine, level, pan, reverb, chorus);
}

void SynthCore::resetDrumTuning() {
    pushCommand(MidiCmdType::RESET_DRUM_TUNING, 0);
}

void SynthCore::setDrumRoundRobinEnabled(bool enabled) {
    pushCommand(MidiCmdType::SET_DRUM_RR, 0, enabled ? 1 : 0);
}

void SynthCore::setChannelRoundRobinEnabled(int channel, bool enabled) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    pushCommand(MidiCmdType::SET_CHANNEL_RR, channel, enabled ? 1 : 0);
}

void SynthCore::setChannelDrumMode(int channel, bool isDrum) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    pushCommand(MidiCmdType::SET_CHANNEL_DRUM_MODE, channel, isDrum ? 1 : 0);
}

void SynthCore::resetDrumRoundRobin() {
    pushCommand(MidiCmdType::RESET_DRUM_RR, 0);
}

void SynthCore::setChannelSynthParams(
    int channel, bool customEnabled,
    float attackSec, float holdSec, float decaySec, float sustainLevel, float releaseSec,
    float cutoffHz, float resonance, int filterType, float velToFilter, float filterEnvAmount,
    float vibratoDepthCents, float vibratoRateHz, float vibratoDelaySec,
    int coarseTuneSemis, int fineTuneCents,
    float velSensitivity, float stereoWidth, float driveGain
) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    {
        std::lock_guard<std::mutex> lock(paramWriteMutex_);
        ChannelSynthParams& p = pendingSynthParams_[channel];
        p.customEnabled = customEnabled;
        p.attackSec = std::clamp(attackSec, 0.001f, 3.000f);
        p.holdSec = std::clamp(holdSec, 0.000f, 2.000f);
        p.decaySec = std::clamp(decaySec, 0.005f, 12.000f);
        p.sustainLevel = std::clamp(sustainLevel, 0.00f, 1.00f);
        p.releaseSec = std::clamp(releaseSec, 0.010f, 6.000f);
        p.cutoffHz = std::clamp(cutoffHz, 80.0f, 20000.0f);
        p.resonance = std::clamp(resonance, 0.00f, 0.92f);
        p.filterType = std::clamp(filterType, 0, 2);
        p.velToFilter = std::clamp(velToFilter, 0.00f, 1.00f);
        p.filterEnvAmount = std::clamp(filterEnvAmount, -1.00f, 1.00f);
        p.vibratoDepthCents = std::clamp(vibratoDepthCents, 0.0f, 100.0f);
        p.vibratoRateHz = std::clamp(vibratoRateHz, 0.5f, 14.0f);
        p.vibratoDelaySec = std::clamp(vibratoDelaySec, 0.0f, 2.5f);
        p.coarseTuneSemis = std::clamp(coarseTuneSemis, -24, 24);
        p.fineTuneCents = std::clamp(fineTuneCents, -100, 100);
        p.velSensitivity = std::clamp(velSensitivity, 0.0f, 2.0f);
        p.stereoWidth = std::clamp(stereoWidth, 0.0f, 2.0f);
        const float normalizedDrive = (driveGain > 1.01f) ? ((driveGain - 1.0f) / 3.0f) : 0.0f;
        p.driveGain = std::clamp(normalizedDrive, 0.0f, 1.0f);
    }
    dirtySynthParamsMask_.fetch_or(1u << channel, std::memory_order_release);
}

void SynthCore::resetChannelSynthParams(int channel) {
    if (channel < 0) {
        {
            std::lock_guard<std::mutex> lock(paramWriteMutex_);
            for (int c = 0; c < NUM_CHANNELS; ++c) {
                pendingSynthParams_[c] = ChannelSynthParams{};
            }
        }
        dirtySynthParamsMask_.fetch_or((1u << NUM_CHANNELS) - 1u, std::memory_order_release);
        return;
    }
    if (channel >= NUM_CHANNELS) return;
    {
        std::lock_guard<std::mutex> lock(paramWriteMutex_);
        pendingSynthParams_[channel] = ChannelSynthParams{};
    }
    dirtySynthParamsMask_.fetch_or(1u << channel, std::memory_order_release);
}

void SynthCore::setMasterReverbParams(float roomSize, float damp, float wetLevel) {
    {
        std::lock_guard<std::mutex> lock(paramWriteMutex_);
        pendingReverb_.roomSize = std::clamp(roomSize, 0.10f, 0.98f);
        pendingReverb_.damp = std::clamp(damp, 0.05f, 0.90f);
        pendingReverb_.wetLevel = std::clamp(wetLevel, 0.00f, 0.80f);
    }
    dirtyReverb_.store(true, std::memory_order_release);
}

void SynthCore::setMasterChorusParams(float rateHz, float depthMs, float feedback, float wetMix) {
    {
        std::lock_guard<std::mutex> lock(paramWriteMutex_);
        pendingChorus_.rateHz = std::clamp(rateHz, 0.10f, 5.00f);
        pendingChorus_.depthMs = std::clamp(depthMs, 0.50f, 10.00f);
        pendingChorus_.feedback = std::clamp(feedback, 0.00f, 0.75f);
        pendingChorus_.wetMix = std::clamp(wetMix, 0.00f, 0.85f);
    }
    dirtyChorus_.store(true, std::memory_order_release);
}

void SynthCore::setMaxPolyphony(int voices) {
    pushCommand(MidiCmdType::SET_MAX_POLYPHONY, 0, std::clamp(voices, 16, ABSOLUTE_MAX_VOICES));
}

// ============================================================================
// Lock-Free Immutable Zone Snapshot Publisher (Background Loader Thread Only)
// ============================================================================

void SynthCore::reapRetiredZoneTablesLocked() {
    if (retiredZoneTables_.empty()) return;
    const uint64_t doneCb = completedAudioCallbacks_.load(std::memory_order_acquire);
    retiredZoneTables_.erase(
        std::remove_if(
            retiredZoneTables_.begin(),
            retiredZoneTables_.end(),
            [doneCb](const RetiredZoneTable& r) { return doneCb >= r.retireAfterCallback; }
        ),
        retiredZoneTables_.end()
    );
}

void SynthCore::publishChannelZonesLocked(int channel) {
    reapRetiredZoneTablesLocked();

    auto newTable = std::make_shared<ChannelZoneTable>();
    newTable->zones = stagingZones_[channel];
    for (const auto& z : newTable->zones) {
        const int span = z.highVel - z.lowVel;
        if (span >= 12 && span <= 20) {
            const int lo = std::clamp(z.lowKey, 0, 127);
            const int hi = std::clamp(z.highKey, lo, 127);
            for (int k = lo; k <= hi; ++k) {
                newTable->has16PointDrumZones[k] = true;
            }
        }
    }

    auto oldTable = publishedZoneTables_[channel];
    publishedZoneTables_[channel] = newTable;
    activeZoneTables_[channel].store(newTable.get(), std::memory_order_release);

    if (oldTable) {
        const uint64_t doneCb = completedAudioCallbacks_.load(std::memory_order_acquire);
        retiredZoneTables_.push_back(RetiredZoneTable{std::move(oldTable), doneCb + 3});
    }
}

bool SynthCore::hasSample(int id) {
    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    return sampleLibrary_.find(id) != sampleLibrary_.end();
}

void SynthCore::registerSample(int id, const float* pcm, int length, int stereoType,
                               int sampleRate, int rootKey, int tuningCents,
                               int loopStart, int loopEnd, bool isLooped) {
    if (!pcm || length <= 0) return;

    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        if (sampleLibrary_.find(id) != sampleLibrary_.end()) {
            return;
        }
    }

    auto buf = std::make_shared<SampleBuffer>();
    buf->id = id;
    buf->pcm.assign(pcm, pcm + length);
    buf->stereoType = stereoType;
    buf->sampleRate = (sampleRate > 0) ? sampleRate : 48000;
    buf->rootKey = (rootKey >= 0 && rootKey <= 127) ? rootKey : 60;
    buf->tuningCents = tuningCents;
    buf->loopStart = std::clamp(loopStart, 0, std::max(0, length - 1));
    buf->loopEnd = std::clamp(loopEnd, buf->loopStart, length);
    buf->isLooped = isLooped && (buf->loopEnd > buf->loopStart);

    float maxPeak = 0.0f;
    const int scanStep = (length > 16384) ? 4 : 1;
    for (int i = 0; i < length; i += scanStep) {
        float a = std::abs(pcm[i]);
        if (a > maxPeak) maxPeak = a;
    }
    buf->peakAmplitude = std::max(maxPeak, 0.01f);
    buf->normGain = (buf->peakAmplitude > 0.98f) ? (0.95f / buf->peakAmplitude) : 1.0f;

    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        sampleLibrary_[id] = std::move(buf);
    }
}

bool SynthCore::registerSampleFromFile(int id, const char* filePath, int64_t byteOffset, int lengthSamples,
                                       int stereoType, int sampleRate, int rootKey, int tuningCents,
                                       int loopStart, int loopEnd, bool isLooped) {
    if (!filePath || lengthSamples <= 0 || byteOffset < 0) return false;

    std::shared_ptr<const MappedFile> existingMap;
    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        if (sampleLibrary_.find(id) != sampleLibrary_.end()) {
            return true;
        }
        auto mapIt = mappedFiles_.find(filePath);
        if (mapIt != mappedFiles_.end()) {
            existingMap = mapIt->second;
        }
    }

    const int safeLength = std::clamp(lengthSamples, 1, 16000000);
    auto buf = std::make_shared<SampleBuffer>();
    buf->id = id;

    // Fast path: Zero-copy shared memory-mapped file (0 MB C++ heap allocation, 1 open per .sf2 file)
    if ((byteOffset & 1) == 0) {
        if (!existingMap) {
            int fd = ::open(filePath, O_RDONLY);
            if (fd >= 0) {
                struct stat st{};
                if (::fstat(fd, &st) == 0 && st.st_size > 0) {
                    void* addr = ::mmap(nullptr, static_cast<size_t>(st.st_size), PROT_READ, MAP_PRIVATE, fd, 0);
                    if (addr != MAP_FAILED && addr != nullptr) {
                        ::madvise(addr, static_cast<size_t>(st.st_size), MADV_NORMAL);
                        auto newMap = std::make_shared<MappedFile>();
                        newMap->data = addr;
                        newMap->size = static_cast<size_t>(st.st_size);
                        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
                        auto& slot = mappedFiles_[filePath];
                        if (!slot) {
                            slot = newMap;
                        }
                        existingMap = slot;
                    }
                }
                ::close(fd);
            }
        }

        if (existingMap && existingMap->data && static_cast<size_t>(byteOffset) < existingMap->size) {
            const size_t availBytes = existingMap->size - static_cast<size_t>(byteOffset);
            const int availSamples = static_cast<int>(availBytes / sizeof(int16_t));
            const int actualLen = std::min(safeLength, availSamples);
            if (actualLen > 0) {
                const uint8_t* rawBase = static_cast<const uint8_t*>(existingMap->data) + byteOffset;
                const size_t pageSize = 4096;
                const uintptr_t alignedAddr = reinterpret_cast<uintptr_t>(rawBase) & ~(pageSize - 1);
                const size_t sampleBytes = static_cast<size_t>(actualLen) * sizeof(int16_t);
                const size_t warmBytes = std::min<size_t>(availBytes, std::min<size_t>(sampleBytes + pageSize, 2097152));
                ::madvise(reinterpret_cast<void*>(alignedAddr), warmBytes, MADV_WILLNEED);
                // Pre-fault sample pages into OS page cache on the background IO thread so Oboe real-time thread has zero page faults
                volatile uint8_t preTouchSink = 0;
                const size_t touchBytes = std::min<size_t>(sampleBytes, 2097152);
                for (size_t off = 0; off < touchBytes; off += pageSize) {
                    preTouchSink ^= rawBase[off];
                }
                if (isLooped && loopEnd > loopStart && loopStart >= 0) {
                    const size_t loopByteStart = std::min<size_t>(sampleBytes, static_cast<size_t>(loopStart) * sizeof(int16_t));
                    const size_t loopByteEnd = std::min<size_t>(sampleBytes, static_cast<size_t>(loopEnd) * sizeof(int16_t));
                    if (loopByteEnd > loopByteStart) {
                        for (size_t off = loopByteStart; off < loopByteEnd; off += pageSize) {
                            preTouchSink ^= rawBase[off];
                        }
                    }
                }
                (void)preTouchSink;

                buf->mappedFileOwner = existingMap;
                buf->mappedPcm16 = reinterpret_cast<const int16_t*>(rawBase);
                buf->mappedLength = actualLen;
                buf->stereoType = stereoType;
                buf->sampleRate = (sampleRate > 0) ? sampleRate : 48000;
                buf->rootKey = (rootKey >= 0 && rootKey <= 127) ? rootKey : 60;
                buf->tuningCents = tuningCents;
                buf->loopStart = std::clamp(loopStart, 0, std::max(0, actualLen - 1));
                buf->loopEnd = std::clamp(loopEnd, buf->loopStart, actualLen);
                buf->isLooped = isLooped && (buf->loopEnd > buf->loopStart);

                const int scanLimit = std::min(actualLen, 32768);
                const int scanStep = (scanLimit > 4096) ? 16 : 1;
                int32_t maxAbs16 = 0;
                for (int i = 0; i < scanLimit; i += scanStep) {
                    int32_t v = std::abs(static_cast<int32_t>(buf->mappedPcm16[i]));
                    if (v > maxAbs16) maxAbs16 = v;
                }
                float maxPeak = static_cast<float>(maxAbs16) / 32768.0f;
                buf->peakAmplitude = std::max(maxPeak, 0.01f);
                buf->normGain = (buf->peakAmplitude > 0.98f) ? (0.95f / buf->peakAmplitude) : 1.0f;

                {
                    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
                    sampleLibrary_[id] = std::move(buf);
                }
                return true;
            }
        }
    }

    // Fallback for odd-aligned byte offsets
    FILE* fp = std::fopen(filePath, "rb");
    if (!fp) return false;
    if (fseeko(fp, static_cast<off_t>(byteOffset), SEEK_SET) != 0) {
        std::fclose(fp);
        return false;
    }
    try {
        buf->pcm16.resize(safeLength);
    } catch (...) {
        std::fclose(fp);
        return false;
    }

    size_t readCount = std::fread(buf->pcm16.data(), sizeof(int16_t), static_cast<size_t>(safeLength), fp);
    std::fclose(fp);
    if (readCount == 0) return false;
    if (readCount < static_cast<size_t>(safeLength)) {
        buf->pcm16.resize(readCount);
    }

    const int actualLen = static_cast<int>(buf->pcm16.size());
    buf->stereoType = stereoType;
    buf->sampleRate = (sampleRate > 0) ? sampleRate : 48000;
    buf->rootKey = (rootKey >= 0 && rootKey <= 127) ? rootKey : 60;
    buf->tuningCents = tuningCents;
    buf->loopStart = std::clamp(loopStart, 0, std::max(0, actualLen - 1));
    buf->loopEnd = std::clamp(loopEnd, buf->loopStart, actualLen);
    buf->isLooped = isLooped && (buf->loopEnd > buf->loopStart);

    const int scanLimit = std::min(actualLen, 32768);
    const int scanStep = (scanLimit > 4096) ? 16 : 1;
    int32_t maxAbs16 = 0;
    for (int i = 0; i < scanLimit; i += scanStep) {
        int32_t v = std::abs(static_cast<int32_t>(buf->pcm16[i]));
        if (v > maxAbs16) maxAbs16 = v;
    }
    float maxPeak = static_cast<float>(maxAbs16) / 32768.0f;
    buf->peakAmplitude = std::max(maxPeak, 0.01f);
    buf->normGain = (buf->peakAmplitude > 0.98f) ? (0.95f / buf->peakAmplitude) : 1.0f;

    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        sampleLibrary_[id] = std::move(buf);
    }
    return true;
}

void SynthCore::clearChannelZones(int channel) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    nordChannelMask_.fetch_and(~(1u << channel), std::memory_order_release);
    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    stagingZones_[channel].clear();

    // Unpublish immediately so no new voices grab old samples, and tell audio thread to stop active voices on `channel`
    auto oldTable = publishedZoneTables_[channel];
    publishedZoneTables_[channel].reset();
    activeZoneTables_[channel].store(nullptr, std::memory_order_release);
    pendingStopChannelMask_.fetch_or(1u << channel, std::memory_order_release);

    if (oldTable) {
        const uint64_t doneCb = completedAudioCallbacks_.load(std::memory_order_acquire);
        retiredZoneTables_.push_back(RetiredZoneTable{std::move(oldTable), doneCb + 3});
    }
    reapRetiredZoneTablesLocked();
}

void SynthCore::beginChannelZones(int channel) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    // Clears ONLY the background staging buffer; the audio thread keeps playing the previous activeZoneTables_[channel]
    // seamlessly until commitChannelZones(channel) atomically swaps the new table in!
    stagingZones_[channel].clear();
    reapRetiredZoneTablesLocked();
}

void SynthCore::addChannelZone(int channel, int lowKey, int highKey, int lowVel, int highVel,
                               int rootKey, int fineTune, int coarseTune, float pan,
                               int sampleId, int loopMode,
                               float attackSec, float decaySec, float sustainLevel, float releaseSec,
                               bool isDrum,
                               float attenuationDb, float filterCutoffHz, int exclusiveClass) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    (void)isDrum;

    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    NativeZone z;
    z.lowKey = lowKey;
    z.highKey = highKey;
    z.lowVel = lowVel;
    z.highVel = highVel;
    z.rootKey = rootKey;
    z.fineTuneCents = fineTune;
    z.coarseTuneSemitones = coarseTune;
    z.pan = std::clamp(pan, -1.0f, 1.0f);
    z.sampleId = sampleId;
    z.loopMode = loopMode;
    z.attackSec = std::max(0.001f, attackSec);
    z.decaySec = std::max(0.005f, decaySec);
    z.sustainLevel = std::clamp(sustainLevel, 0.0f, 1.0f);
    z.releaseSec = std::max(0.015f, releaseSec);
    z.attenuationDb = std::clamp(attenuationDb, 0.0f, 144.0f);
    z.filterCutoffHz = std::clamp(filterCutoffHz, 80.0f, 20000.0f);
    z.exclusiveClass = std::clamp(exclusiveClass, 0, 127);

    auto it = sampleLibrary_.find(sampleId);
    if (it != sampleLibrary_.end()) {
        z.samplePtr = it->second;
    }

    stagingZones_[channel].push_back(std::move(z));
}

void SynthCore::commitChannelZones(int channel, bool isDrum) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    nordChannelMask_.fetch_and(~(1u << channel), std::memory_order_release);
    pushCommand(MidiCmdType::SET_CHANNEL_DRUM_MODE, channel, (isDrum || channel == 17) ? 1 : 0);

    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    publishChannelZonesLocked(channel);
}

void SynthCore::pruneUnusedSamples() {
    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    reapRetiredZoneTablesLocked();

    // Any SampleBuffer still referenced by publishedZoneTables_, stagingZones_, or still-live retiredZoneTables_
    // has use_count() > 1 and is automatically preserved until the audio thread finishes with it!
    for (auto it = sampleLibrary_.begin(); it != sampleLibrary_.end(); ) {
        if (it->second.use_count() <= 1) {
            it = sampleLibrary_.erase(it);
        } else {
            ++it;
        }
    }
    for (auto mit = mappedFiles_.begin(); mit != mappedFiles_.end(); ) {
        if (mit->second.use_count() <= 1) {
            mit = mappedFiles_.erase(mit);
        } else {
            ++mit;
        }
    }
}

void SynthCore::clearAllSamples() {
    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    const uint64_t doneCb = completedAudioCallbacks_.load(std::memory_order_acquire);
    pendingStopChannelMask_.fetch_or((1u << NUM_CHANNELS) - 1u, std::memory_order_release);
    for (int c = 0; c < NUM_CHANNELS; ++c) {
        stagingZones_[c].clear();
        activeZoneTables_[c].store(nullptr, std::memory_order_release);
        if (publishedZoneTables_[c]) {
            retiredZoneTables_.push_back(RetiredZoneTable{std::move(publishedZoneTables_[c]), doneCb + 3});
        }
    }
    reapRetiredZoneTablesLocked();
    for (auto it = sampleLibrary_.begin(); it != sampleLibrary_.end(); ) {
        if (it->second.use_count() <= 1) {
            it = sampleLibrary_.erase(it);
        } else {
            ++it;
        }
    }
    for (auto mit = mappedFiles_.begin(); mit != mappedFiles_.end(); ) {
        if (mit->second.use_count() <= 1) {
            mit = mappedFiles_.erase(mit);
        } else {
            ++mit;
        }
    }
}

// ============================================================================
// MIDI Real-Time Producers (100% Lock-Free)
// ============================================================================

void SynthCore::noteOn(int channel, int note, int velocity) {
    if (channel < 0 || channel >= NUM_CHANNELS || note < 0 || note > 127) return;
    pushCommand(MidiCmdType::NOTE_ON, channel, note, velocity);
}

void SynthCore::noteOff(int channel, int note) {
    if (channel < 0 || channel >= NUM_CHANNELS || note < 0 || note > 127) return;
    pushCommand(MidiCmdType::NOTE_OFF, channel, note, 0);
}

void SynthCore::controlChange(int channel, int controller, int value) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    pushCommand(MidiCmdType::CONTROL_CHANGE, channel, controller, value);
}

void SynthCore::pitchBend(int channel, int value) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    pushCommand(MidiCmdType::PITCH_BEND, channel, value, 0);
}

void SynthCore::programChange(int channel, int program) {
    if (channel < 0 || channel >= NUM_CHANNELS) return;
    pushCommand(MidiCmdType::PROGRAM_CHANGE, channel, program, 0);
}

void SynthCore::allNotesOff(int channel) {
    pushCommand(MidiCmdType::ALL_NOTES_OFF, channel, 0, 0);
}

// ============================================================================
// Audio-Thread-Only MIDI Event Handlers (ZERO Mutexes, ZERO Allocations!)
// ============================================================================

void SynthCore::handleNoteOn(int channel, int note, int velocity) {
    if (velocity <= 0) {
        handleNoteOff(channel, note);
        return;
    }

    const bool isNordCh = ((nordChannelMask_.load(std::memory_order_acquire) & (1u << channel)) != 0u);
    const auto& nordSnap = nordDspEngine_.activeSnapshot();
    if (isNordCh || ((channel <= 2) && (nordSnap.organEnable || nordSnap.organAEnable || nordSnap.organBEnable))) {
        velocity = nordDspEngine_.transformVelocity(velocity);
        if (nordSnap.organEnable || nordSnap.organAEnable || nordSnap.organBEnable) {
            nordDspEngine_.noteOnOrgan(note, velocity);
        }
    }

    // Lock-free atomic snapshot load: ZERO mutex contention, ZERO re-queue spin loops!
    const ChannelZoneTable* zoneTable = activeZoneTables_[channel].load(std::memory_order_acquire);
    if (!zoneTable || zoneTable->zones.empty()) {
        return;
    }

    const ChannelState& ch = channels_[channel];
    const auto& zones = zoneTable->zones;

    // Hi-Hat Exclusive Class for Drum Channels: Closed/Pedal Hi-Hat (42, 44) chokes Open Hi-Hat (46) with 8ms fade-out
    const bool isDrum = ch.isDrumChannel || (channel == 17);
    if (isDrum && (note == 42 || note == 44)) {
        for (int i = 0; i < maxActiveVoices_; ++i) {
            if (voices_[i].active && voices_[i].channel == channel && voices_[i].note == 46) {
                voices_[i].quickStealRelease(sampleRateF_);
            }
        }
    }

    // Strict Monophonic Bass Choke on Accompaniment Bass (MIDI CH 11 / 0-based channel 10):
    // Prevents bass SoundFonts with long release tails from overlapping/muddying during rapid left-hand chord arpeggios.
    if (channel == 10 && !isDrum) {
        for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
            if (voices_[i].active && voices_[i].channel == 10) {
                voices_[i].isSustainedByPedal = false;
                voices_[i].quickStealRelease(sampleRateF_);
            }
        }
    }

    // 4x Round-Robin fisico (.SF2 pdta velRange) — O(1) precomputed has16PointDrumZones lookup!
    DrumRRResult rr{};
    const DrumRRResult* rrPtr = nullptr;
    int lookupVel = velocity;
    int gainVel = velocity;
    if (isDrum && ch.roundRobinEnabled) {
        const bool has16PointZones = zoneTable->has16PointDrumZones[note & 0x7F];
        rr = drumRR_.processNoteOn(channel, note, velocity, has16PointZones);
        lookupVel = rr.lookupVelocity;
        gainVel = rr.gainVelocity;
        rrPtr = &rr;
    }

    int allocatedSampleIds[8] = {-1, -1, -1, -1, -1, -1, -1, -1};
    int allocatedSampleCount = 0;
    auto tryAllocateZone = [&](const NativeZone* z, const SampleBuffer* sample, const DrumRRResult* rrArg) {
        if (!z || !sample || sample->empty()) return;
        for (int i = 0; i < allocatedSampleCount; ++i) {
            if (allocatedSampleIds[i] == sample->id) {
                return;
            }
        }
        if (allocatedSampleCount < 8) {
            allocatedSampleIds[allocatedSampleCount++] = sample->id;
        }
        allocateVoiceForZone(channel, note, gainVel, z, sample, rrArg);
    };

    // 1. Exact match (key + lookupVelocity)
    bool matched = false;
    for (const auto& z : zones) {
        if (note >= z.lowKey && note <= z.highKey && lookupVel >= z.lowVel && lookupVel <= z.highVel) {
            const SampleBuffer* sample = z.samplePtr ? z.samplePtr.get() : nullptr;
            if (sample && !sample->empty()) {
                tryAllocateZone(&z, sample, rrPtr);
                matched = true;
            }
        }
    }

    // 1b. If drum Round-Robin lookupVel didn't match a partial velocity map, try original velocity
    if (!matched && isDrum && lookupVel != gainVel) {
        for (const auto& z : zones) {
            if (note >= z.lowKey && note <= z.highKey && gainVel >= z.lowVel && gainVel <= z.highVel) {
                const SampleBuffer* sample = z.samplePtr ? z.samplePtr.get() : nullptr;
                if (sample && !sample->empty()) {
                    tryAllocateZone(&z, sample, rrPtr);
                    matched = true;
                }
            }
        }
    }

    // 2. Fallback: match key only (pick closest velocity band)
    if (!matched) {
        int bestVelDist = 999;
        for (const auto& z : zones) {
            if (note >= z.lowKey && note <= z.highKey) {
                const SampleBuffer* sample = z.samplePtr ? z.samplePtr.get() : nullptr;
                if (!sample || sample->empty()) continue;
                int dist = 0;
                if (lookupVel < z.lowVel) dist = z.lowVel - lookupVel;
                else if (lookupVel > z.highVel) dist = lookupVel - z.highVel;
                if (dist < bestVelDist) bestVelDist = dist;
            }
        }
        if (bestVelDist < 999) {
            int targetLowVel = -1;
            int targetHighVel = -1;
            for (const auto& z : zones) {
                if (note >= z.lowKey && note <= z.highKey) {
                    const SampleBuffer* sample = z.samplePtr ? z.samplePtr.get() : nullptr;
                    if (!sample || sample->empty()) continue;
                    int dist = 0;
                    if (lookupVel < z.lowVel) dist = z.lowVel - lookupVel;
                    else if (lookupVel > z.highVel) dist = lookupVel - z.highVel;
                    if (dist == bestVelDist) {
                        if (targetLowVel < 0) {
                            targetLowVel = z.lowVel;
                            targetHighVel = z.highVel;
                        }
                        if (z.lowVel == targetLowVel && z.highVel == targetHighVel) {
                            tryAllocateZone(&z, sample, rrPtr);
                            matched = true;
                        }
                    }
                }
            }
        }
    }

    // 3. Fallback for pitched instruments: nearest root key zones
    if (!matched && !isDrum) {
        int bestDist = 999;
        for (const auto& z : zones) {
            const SampleBuffer* sample = z.samplePtr ? z.samplePtr.get() : nullptr;
            if (!sample || sample->empty()) continue;
            int rk = (z.rootKey >= 0) ? z.rootKey : 60;
            int dist = std::abs(rk - note);
            if (dist < bestDist) {
                bestDist = dist;
            }
        }
        if (bestDist < 999) {
            for (const auto& z : zones) {
                const SampleBuffer* sample = z.samplePtr ? z.samplePtr.get() : nullptr;
                if (!sample || sample->empty()) continue;
                int rk = (z.rootKey >= 0) ? z.rootKey : 60;
                if (std::abs(rk - note) == bestDist) {
                    tryAllocateZone(&z, sample, nullptr);
                }
            }
        }
    }
}

void SynthCore::allocateVoiceForZone(int channel, int note, int velocity,
                                     const NativeZone* zone, const SampleBuffer* sample,
                                     const DrumRRResult* drumRR) {
    if (!zone || !sample || sample->empty()) {
        return;
    }
    const int targetSampleId = sample->id;
    const ChannelState& ch = channels_[channel];
    const ChannelSynthParams& sp = ch.synthParams;
    const bool isDrum = ch.isDrumChannel || (channel == 17);

    // SF2 Exclusive Class (oper 57)
    if (zone->exclusiveClass > 0) {
        for (int i = 0; i < maxActiveVoices_; ++i) {
            if (voices_[i].active &&
                voices_[i].channel == channel &&
                voices_[i].exclusiveClass == zone->exclusiveClass &&
                voices_[i].note != note) {
                voices_[i].quickStealRelease(sampleRateF_);
            }
        }
    }

    // Anti-phaser / voice recycling
    Voice* reusableSameNoteVoice = nullptr;
    for (int i = 0; i < maxActiveVoices_; ++i) {
        if (voices_[i].active &&
            voices_[i].channel == channel &&
            voices_[i].note == note &&
            voices_[i].sampleId == targetSampleId) {
            if (voices_[i].envStage == EnvelopeStage::RELEASE && voices_[i].envLevel < 0.08f) {
                voices_[i].stop();
                reusableSameNoteVoice = &voices_[i];
            } else {
                voices_[i].quickStealRelease(sampleRateF_);
            }
        }
    }

    Voice* v = reusableSameNoteVoice ? reusableSameNoteVoice : findFreeVoice();
    if (!v) return;

    // Clean Nord Direct Path isolation: when a channel has a native Clavia Nord instrument loaded,
    // ALL parameters from the "Synth SF2" menu (ChannelSynthParams sp) are strictly ignored!
    const bool isNordCh = !isDrum && ((nordChannelMask_.load(std::memory_order_acquire) & (1u << channel)) != 0u);
    const bool useSf2Custom = !isNordCh && sp.customEnabled;
    const auto& nordSnap = nordDspEngine_.activeSnapshot();

    float rawVelNorm = static_cast<float>(std::clamp(velocity, 1, 127)) / 127.0f;
    float velSens = useSf2Custom ? std::clamp(sp.velSensitivity, 0.0f, 1.5f) : 0.95f;
    float velNorm = std::clamp((1.0f - std::min(1.0f, velSens)) + (std::pow(rawVelNorm, std::max(0.5f, velSens)) * std::min(1.25f, velSens)), 0.05f, 1.35f);

    (void)drumRR;
    const float zoneFilterCutoffHz = zone->filterCutoffHz;
    const float zoneAttenLinear = (zone->attenuationDb > 0.01f)
        ? std::pow(10.0f, -zone->attenuationDb / 20.0f)
        : 1.0f;

    v->active = true;
    v->channel = channel;
    v->note = note;
    v->sampleId = targetSampleId;
    v->exclusiveClass = zone->exclusiveClass;
    v->velocity = rawVelNorm;
    v->sample = sample;
    v->samplePos = 0.0;
    v->isSustainedByPedal = false;
    v->envStage = EnvelopeStage::ATTACK;
    v->envLevel = 0.0f;
    v->holdFramesRemaining = 0;
    v->ageFrames = 0;
    v->svfLow = 0.0f;
    v->svfBand = 0.0f;

    const DrumKeyTuning& dt = drumTuning_[note & 0x7F];

    float drumCoarseSemis = isDrum ? static_cast<float>(dt.pitchCoarse - 64) : 0.0f;
    float drumFineSemis = isDrum ? (static_cast<float>(dt.pitchFine - 64) / 100.0f) : 0.0f;
    float drumLevelGain = isDrum ? (static_cast<float>(dt.level) / 127.0f) : 1.0f;
    float drumPanOffset = isDrum ? ((static_cast<float>(dt.pan - 64)) / 64.0f) : 0.0f;

    float extraCoarseSemis = (!isDrum && useSf2Custom) ? static_cast<float>(sp.coarseTuneSemis) : 0.0f;
    float extraFineSemis = (!isDrum && useSf2Custom) ? (static_cast<float>(sp.fineTuneCents) / 100.0f) : 0.0f;
    float widthFactor = useSf2Custom ? sp.stereoWidth : 1.0f;
    float zonePan = zone->pan * widthFactor;

    int effectiveRoot = (zone->rootKey >= 0 && zone->rootKey <= 127) ? zone->rootKey : sample->rootKey;
    if (isDrum && zone->rootKey < 0) {
        effectiveRoot = note;
    }

    double semitoneDelta = static_cast<double>(note - effectiveRoot)
                         + static_cast<double>(zone->coarseTuneSemitones)
                         + static_cast<double>(zone->fineTuneCents + sample->tuningCents) / 100.0
                         + static_cast<double>(drumCoarseSemis + drumFineSemis + extraCoarseSemis + extraFineSemis);

    double pitchRatio = std::pow(2.0, semitoneDelta / 12.0);
    double rateRatio = static_cast<double>(sample->sampleRate) / static_cast<double>(sampleRate_);
    v->baseStepRate = pitchRatio * rateRatio;
    double totalBend = isDrum ? 0.0 : static_cast<double>(ch.pitchBend + ch.vibratoOffset);
    v->stepRate = v->baseStepRate * std::pow(2.0, totalBend / 12.0);

    v->loopMode = zone->loopMode;
    v->isLooped = !isDrum && (zone->loopMode != 0) && sample->isLooped && (sample->loopEnd > sample->loopStart);
    v->loopStart = sample->loopStart;
    v->loopEnd = sample->loopEnd;
    v->loopGain = 1.0f;

    float atkSec = useSf2Custom ? sp.attackSec : zone->attackSec;
    float hldSec = useSf2Custom ? sp.holdSec : 0.0f;
    float decSec = useSf2Custom ? sp.decaySec : zone->decaySec;
    float susLvl = useSf2Custom ? sp.sustainLevel : zone->sustainLevel;
    float relSec = useSf2Custom ? sp.releaseSec : zone->releaseSec;

    if (channel == 10 && !isDrum && !isNordCh && !useSf2Custom) {
        // Keep Accompaniment Bass SF2 release tight so rests and chord changes never smear into the next chord
        relSec = std::min(relSec, 0.16f);
    }

    if (isNordCh) {
        // Clean Nord Direct Path: transparent acoustic envelope; natural string/sample decay is handled by loopDecayPerSample
        atkSec = 0.001f;
        hldSec = 0.0f;
        decSec = 1.0f;
        susLvl = 1.0f;
        relSec = std::max(0.05f, zone->releaseSec);
        if (nordSnap.pianoASoftRelease || nordSnap.pianoBSoftRelease) {
            relSec = std::max(relSec, 1.15f);
        }
    }

    v->attackRate = std::clamp(1.0f / std::max(1.0f, atkSec * sampleRateF_), 0.00005f, 1.0f);
    v->holdFramesRemaining = static_cast<int>(hldSec * sampleRateF_);
    v->decayRate = std::clamp(1.0f / std::max(1.0f, decSec * sampleRateF_), 0.00001f, 1.0f);
    v->sustainLevel = std::clamp(susLvl, 0.0f, 1.0f);
    v->releaseRate = std::clamp(1.0f / std::max(1.0f, relSec * sampleRateF_), 0.00001f, 1.0f);

    if (isNordCh) {
        // Clean Nord Direct Path: never apply SF2 SVF filter or SF2 saturation drive to Clavia Nord voices!
        v->filterActive = false;
        v->filterType = 0;
        v->svfF = 0.75f;
        v->svfQ = 0.90f;
        v->drive = 0.0f;
    } else if (useSf2Custom) {
        const float combinedCutoff = std::min(sp.cutoffHz, zoneFilterCutoffHz);
        v->filterActive = (combinedCutoff < 18500.0f || sp.resonance > 0.03f || sp.filterType != 0 || std::abs(sp.filterEnvAmount) > 0.02f);
        v->filterType = sp.filterType;
        v->svfQ = std::clamp(1.0f - sp.resonance * 0.88f, 0.12f, 1.0f);
        float velFactor = 1.0f - sp.velToFilter * (1.0f - v->velocity * v->velocity);
        float effCutoff = std::clamp(combinedCutoff * velFactor, 60.0f, sampleRateF_ * 0.42f);
        v->svfF = std::clamp(2.0f * std::sin(PI * effCutoff / sampleRateF_), 0.002f, 0.82f);
        v->drive = sp.driveGain;
    } else if (zoneFilterCutoffHz < 18800.0f) {
        v->filterActive = true;
        v->filterType = 0;
        v->svfQ = 0.92f;
        float effCutoff = std::clamp(zoneFilterCutoffHz, 80.0f, sampleRateF_ * 0.42f);
        v->svfF = std::clamp(2.0f * std::sin(PI * effCutoff / sampleRateF_), 0.002f, 0.82f);
        v->drive = 0.0f;
    } else {
        v->filterActive = false;
        v->filterType = 0;
        v->svfF = 0.75f;
        v->svfQ = 0.90f;
        v->drive = 0.0f;
    }

    const float sampleNorm = sample->normGain;
    const float nordLayerGain = isNordCh ? ((channel == 1) ? nordSnap.pianoBLevel : nordSnap.pianoALevel) : 1.0f;
    const float volVelGain = velNorm * ch.volume * ch.expression * drumLevelGain * sampleNorm * zoneAttenLinear * nordLayerGain;
    const float netPan = std::clamp(ch.pan + zonePan + drumPanOffset, -1.0f, 1.0f);
    const float panAngle = (netPan + 1.0f) * (0.25f * PI);

    v->gainL = std::cos(panAngle) * volVelGain;
    v->gainR = std::sin(panAngle) * volVelGain;

    if (sample->stereoType == 1) {
        const float centerComp = (std::abs(zone->pan) < 0.5f) ? 1.41421356f : 1.0f;
        float mainGain = (1.0f + 0.12f * widthFactor) * centerComp;
        float crossGain = std::clamp(0.45f * (1.0f - widthFactor), 0.0f, 0.55f) * centerComp;
        v->gainL *= mainGain;
        v->gainR *= crossGain;
    } else if (sample->stereoType == 2) {
        const float centerComp = (std::abs(zone->pan) < 0.5f) ? 1.41421356f : 1.0f;
        float mainGain = (1.0f + 0.12f * widthFactor) * centerComp;
        float crossGain = std::clamp(0.45f * (1.0f - widthFactor), 0.0f, 0.55f) * centerComp;
        v->gainL *= crossGain;
        v->gainR *= mainGain;
    }

    if (isNordCh) {
        // Nord channels bypass generic SF2 reverb/chorus completely and use the authentic Nord Stage 4 DSP chain!
        v->reverbSend = 0.0f;
        v->chorusSend = 0.0f;
    } else {
        const float drumRev = isDrum ? (static_cast<float>(dt.reverb) / 127.0f) : 0.0f;
        const float drumCho = isDrum ? (static_cast<float>(dt.chorus) / 127.0f) : 0.0f;
        v->reverbSend = std::clamp(ch.reverbSend + (ch.dspSend * 0.35f) + drumRev * 0.65f, 0.0f, 1.0f);
        v->chorusSend = std::clamp(ch.chorusSend + (ch.dspSend * 0.25f) + drumCho * 0.65f, 0.0f, 1.0f);
    }
}

void SynthCore::handleNoteOff(int channel, int note) {
    nordDspEngine_.noteOffOrgan(note);
    bool isDrum = channels_[channel].isDrumChannel || (channel == 8 || channel == 9 || channel == 17);
    bool customEnvelopeOn = channels_[channel].synthParams.customEnabled;
    bool pedalDown = !isDrum && channel != 10 && channels_[channel].sustainPedal;

    if (isDrum && !customEnvelopeOn) {
        for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
            if (voices_[i].active && voices_[i].channel == channel && voices_[i].note == note) {
                // One-shot drum samples (!isLooped) must play their natural acoustic decay to completion
                // instead of being choked when a short MIDI NoteOff or 360-tick sequencer gate arrives.
                if (voices_[i].isLooped) {
                    voices_[i].release();
                }
            }
        }
        return;
    }

    for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
        if (voices_[i].active && voices_[i].channel == channel && voices_[i].note == note) {
            if (pedalDown) {
                voices_[i].isSustainedByPedal = true;
            } else {
                voices_[i].isSustainedByPedal = false;
                voices_[i].release();
            }
        }
    }
}

void SynthCore::handleControlChange(int channel, int controller, int value) {
    int clampedVal = std::clamp(value, 0, 127);
    float norm = clampedVal / 127.0f;
    bool isDrum = channels_[channel].isDrumChannel || (channel == 8 || channel == 9 || channel == 17);

    switch (controller) {
        case 1:
            channels_[channel].modulation = isDrum ? 0.0f : norm;
            if (!isDrum) {
                nordDspEngine_.setMorphControllers(channels_[channel].modulation, channels_[channel].expression, 0.0f);
            }
            break;
        case 7:
            channels_[channel].volume = norm;
            break;
        case 10:
            channels_[channel].pan = (clampedVal - 64.0f) / 64.0f;
            break;
        case 11:
            channels_[channel].expression = norm;
            if (!isDrum) {
                nordDspEngine_.setMorphControllers(channels_[channel].modulation, channels_[channel].expression, 0.0f);
            }
            break;
        case 64: {
            bool down = !isDrum && channel != 10 && (clampedVal >= 64);
            channels_[channel].sustainPedal = down;
            if (!down) {
                for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
                    if (voices_[i].active && voices_[i].channel == channel && voices_[i].isSustainedByPedal) {
                        voices_[i].isSustainedByPedal = false;
                        voices_[i].release();
                    }
                }
            }
            break;
        }
        case 71:
        case 72:
        case 73:
        case 74:
        case 75:
        case 76:
        case 77:
        case 78:
            break;
        case 91:
            channels_[channel].reverbSend = norm;
            break;
        case 93:
            channels_[channel].chorusSend = norm;
            break;
        case 94:
            channels_[channel].dspSend = norm;
            break;
        case 120:
            channels_[channel].sustainPedal = false;
            for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
                if (voices_[i].active && voices_[i].channel == channel) {
                    voices_[i].isSustainedByPedal = false;
                    voices_[i].stop();
                }
            }
            break;
        case 123:
            channels_[channel].sustainPedal = false;
            for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
                if (voices_[i].active && voices_[i].channel == channel) {
                    voices_[i].isSustainedByPedal = false;
                    if (channel == 10) {
                        voices_[i].quickStealRelease(sampleRateF_);
                    } else {
                        voices_[i].release();
                    }
                }
            }
            break;
        default:
            break;
    }
}

void SynthCore::handlePitchBend(int channel, int value) {
    if (channels_[channel].isDrumChannel || channel == 17) {
        channels_[channel].pitchBend = 0.0f;
        return;
    }
    float norm = (static_cast<float>(value) - 8192.0f) / 8192.0f;
    channels_[channel].pitchBend = norm * 2.0f;

    double totalBend = static_cast<double>(channels_[channel].pitchBend + channels_[channel].vibratoOffset);
    double bendFactor = std::pow(2.0, totalBend / 12.0);
    for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
        if (voices_[i].active && voices_[i].channel == channel && voices_[i].sample) {
            voices_[i].stepRate = voices_[i].baseStepRate * bendFactor;
        }
    }
}

void SynthCore::handleProgramChange(int channel, int program) {
    channels_[channel].program = std::clamp(program, 0, 127);
}

void SynthCore::handleAllNotesOff(int channel) {
    nordDspEngine_.allNotesOffOrgan();
    if (channel < 0) {
        for (int ch = 0; ch < NUM_CHANNELS; ++ch) {
            channels_[ch].sustainPedal = false;
        }
    } else if (channel < NUM_CHANNELS) {
        channels_[channel].sustainPedal = false;
    }
    for (int i = 0; i < ABSOLUTE_MAX_VOICES; ++i) {
        if (channel < 0 || voices_[i].channel == channel) {
            voices_[i].isSustainedByPedal = false;
            voices_[i].stop();
        }
    }
}

static inline int wrapSampleIndex(int idx, int pcmSize, bool isLooped, int loopStart, int loopEnd) {
    if (isLooped && loopEnd > loopStart) {
        if (idx >= loopEnd) {
            int loopLen = loopEnd - loopStart;
            return loopStart + ((idx - loopStart) % loopLen);
        }
        if (idx < 0) return 0;
        return idx;
    }
    return std::clamp(idx, 0, pcmSize - 1);
}

void SynthCore::renderVoiceBlock(
    Voice& v,
    float* __restrict dryL, float* __restrict dryR,
    float* __restrict revL, float* __restrict revR,
    float* __restrict choL, float* __restrict choR,
    int32_t blockFrames,
    bool& anyRevSend,
    bool& anyChoSend
) {
    const SampleBuffer* s = v.sample;
    if (!s || s->empty()) {
        v.stop();
        return;
    }

    const int pcmSize = s->length();
    const int16_t* __restrict pcm16 = s->rawPcm16();
    const float* __restrict pcmF = s->pcm.empty() ? nullptr : s->pcm.data();
    if (!pcm16 && !pcmF) {
        v.stop();
        return;
    }

    const bool isLooped = v.isLooped && (s->loopEnd > s->loopStart);
    const int loopStart = s->loopStart;
    const int loopEnd = s->loopEnd;
    const double loopLenD = isLooped ? static_cast<double>(loopEnd - loopStart) : 0.0;
    const int interiorLimit = isLooped ? (loopEnd - 2) : (pcmSize - 2);

    double pos = v.samplePos;
    const double step = v.stepRate;
    EnvelopeStage stage = v.envStage;
    float env = v.envLevel;
    float loopGain = v.loopGain;
    const float loopDecayPerSample = s->loopDecayPerSample;
    const bool hasLoopDecay = isLooped && (loopDecayPerSample < 0.9999999f);
    int holdRem = v.holdFramesRemaining;
    const float atkRate = v.attackRate;
    const float decRate = v.decayRate;
    const float susLvl = v.sustainLevel;
    const float relRate = v.releaseRate;

    const bool hasDrive = (v.drive > 0.01f);
    const float drive = v.drive;
    const float driveGain = 1.0f + drive * 2.5f;
    const float driveK1 = 0.55f * drive;
    const float driveNorm = 1.0f / (1.0f + drive * 0.65f);

    const bool fltActive = v.filterActive;
    const int fltType = v.filterType;
    float svfLow = v.svfLow;
    float svfBand = v.svfBand;
    const float svfF = v.svfF;
    const float svfQ = v.svfQ;

    const float gainL = v.gainL;
    const float gainR = v.gainR;
    const float revSend = v.reverbSend;
    const float choSend = v.chorusSend;
    const bool hasRev = (revSend > 0.001f);
    const bool hasCho = (choSend > 0.001f);
    if (hasRev) anyRevSend = true;
    if (hasCho) anyChoSend = true;
    constexpr float kInv32768 = 1.0f / 32768.0f;

    for (int32_t f = 0; f < blockFrames; ++f) {
        v.ageFrames++;

        switch (stage) {
            case EnvelopeStage::ATTACK:
                env += atkRate;
                if (env >= 1.0f) {
                    env = 1.0f;
                    stage = (holdRem > 0) ? EnvelopeStage::HOLD : EnvelopeStage::DECAY;
                }
                break;
            case EnvelopeStage::HOLD:
                env = 1.0f;
                if (--holdRem <= 0) {
                    stage = EnvelopeStage::DECAY;
                }
                break;
            case EnvelopeStage::DECAY:
                env -= (env - susLvl) * (decRate * 4.2f) + (decRate * 0.08f);
                if (env <= susLvl) {
                    env = susLvl;
                    if (susLvl <= 0.0001f) {
                        v.stop();
                        return;
                    }
                    stage = EnvelopeStage::SUSTAIN;
                }
                break;
            case EnvelopeStage::SUSTAIN:
                if (!isLooped && pos >= pcmSize - 1) {
                    v.stop();
                    return;
                }
                break;
            case EnvelopeStage::RELEASE:
                env -= (env * (relRate * 4.2f)) + (relRate * 0.08f);
                if (env <= 0.0001f) {
                    v.stop();
                    return;
                }
                break;
            case EnvelopeStage::IDLE:
            default:
                v.stop();
                return;
        }

        if (isLooped) {
            if (pos >= loopEnd) {
                pos = loopStart + std::fmod(pos - loopStart, loopLenD);
            }
        } else if (pos >= pcmSize - 1 || pos < 0.0) {
            v.stop();
            return;
        }

        const int idx1 = static_cast<int>(pos);
        const float frac = static_cast<float>(pos - idx1);
        float y0, y1, y2, y3;

        if (pcm16 != nullptr) {
            if (idx1 >= 1 && idx1 < interiorLimit) {
                y0 = static_cast<float>(pcm16[idx1 - 1]) * kInv32768;
                y1 = static_cast<float>(pcm16[idx1])     * kInv32768;
                y2 = static_cast<float>(pcm16[idx1 + 1]) * kInv32768;
                y3 = static_cast<float>(pcm16[idx1 + 2]) * kInv32768;
            } else {
                y0 = static_cast<float>(pcm16[wrapSampleIndex(idx1 - 1, pcmSize, isLooped, loopStart, loopEnd)]) * kInv32768;
                y1 = static_cast<float>(pcm16[wrapSampleIndex(idx1,     pcmSize, isLooped, loopStart, loopEnd)]) * kInv32768;
                y2 = static_cast<float>(pcm16[wrapSampleIndex(idx1 + 1, pcmSize, isLooped, loopStart, loopEnd)]) * kInv32768;
                y3 = static_cast<float>(pcm16[wrapSampleIndex(idx1 + 2, pcmSize, isLooped, loopStart, loopEnd)]) * kInv32768;
            }
        } else {
            if (idx1 >= 1 && idx1 < interiorLimit) {
                y0 = pcmF[idx1 - 1];
                y1 = pcmF[idx1];
                y2 = pcmF[idx1 + 1];
                y3 = pcmF[idx1 + 2];
            } else {
                y0 = pcmF[wrapSampleIndex(idx1 - 1, pcmSize, isLooped, loopStart, loopEnd)];
                y1 = pcmF[wrapSampleIndex(idx1,     pcmSize, isLooped, loopStart, loopEnd)];
                y2 = pcmF[wrapSampleIndex(idx1 + 1, pcmSize, isLooped, loopStart, loopEnd)];
                y3 = pcmF[wrapSampleIndex(idx1 + 2, pcmSize, isLooped, loopStart, loopEnd)];
            }
        }

        const float c0 = y1;
        const float c1 = 0.5f * (y2 - y0);
        const float c2 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
        const float c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2);
        float sampleVal = ((c3 * frac + c2) * frac + c1) * frac + c0;

        pos += step;

        if (hasDrive) {
            const float pre = sampleVal * driveGain;
            sampleVal = (pre / (1.0f + std::abs(pre) * driveK1)) * driveNorm;
        }

        if (fltActive) {
            svfLow = flushDenormal(svfLow + svfF * svfBand);
            const float high = sampleVal - svfLow - svfQ * svfBand;
            svfBand = flushDenormal(svfBand + svfF * high);
            if (fltType == 1) {
                sampleVal = svfBand;
            } else if (fltType == 2) {
                sampleVal = high;
            } else {
                sampleVal = svfLow;
            }
        }

        if (hasLoopDecay && pos >= static_cast<double>(loopStart)) {
            loopGain *= loopDecayPerSample;
            if (loopGain < 0.00003f) { // -90 dB natural string/sample loop decay cutoff
                v.stop();
                return;
            }
        }

        const float amp = sampleVal * env * loopGain;
        const float vL = amp * gainL;
        const float vR = amp * gainR;

        dryL[f] += vL;
        dryR[f] += vR;
        if (hasRev) {
            revL[f] += vL * revSend;
            revR[f] += vR * revSend;
        }
        if (hasCho) {
            choL[f] += vL * choSend;
            choR[f] += vR * choSend;
        }
    }

    v.samplePos = pos;
    v.envStage = stage;
    v.envLevel = env;
    v.loopGain = loopGain;
    v.holdFramesRemaining = holdRem;
    v.svfLow = svfLow;
    v.svfBand = svfBand;
}

void SynthCore::render(float* outputInterleavedStereo, int32_t numFrames) {
    if (!outputInterleavedStereo || numFrames <= 0) return;

    // 1. Apply any pending voice stops & float DSP param updates on the audio thread
    applyPendingParamUpdatesOnAudioThread();

    // 2. Drain wait-free MIDI command ring buffer (bounded, zero locks, zero re-queues)
    drainCommands();

    const uint32_t nordMask = nordChannelMask_.load(std::memory_order_acquire);

    // 3. Update per-channel Vibrato LFO once per callback with 12.0 ms one-pole ModWheel smoothing
    const float modSmoothCoeff = 1.0f - std::exp(-static_cast<float>(numFrames) / (0.012f * sampleRateF_));
    for (int c = 0; c < NUM_CHANNELS; ++c) {
        ChannelState& ch = channels_[c];
        ch.smoothedModulation += (ch.modulation - ch.smoothedModulation) * modSmoothCoeff;
        if (std::abs(ch.smoothedModulation) < 1e-5f) ch.smoothedModulation = 0.0f;

        const bool isNordCh = ((nordMask & (1u << c)) != 0u);
        if (isNordCh) {
            // Clean Nord Direct Path: isolate from Synth SF2 LFO/Vibrato menu parameters
            ch.vibratoOffset = 0.0f;
            continue;
        }

        const ChannelSynthParams& sp = ch.synthParams;
        float modDepthSemis = ch.smoothedModulation * 0.5f;
        if (sp.customEnabled && sp.vibratoDepthCents > 0.1f) {
            modDepthSemis += (sp.vibratoDepthCents / 100.0f);
        }
        if (modDepthSemis > 0.001f) {
            const float rateHz = sp.customEnabled ? sp.vibratoRateHz : 5.5f;
            const double lfoDelta = (static_cast<double>(rateHz) / sampleRateF_) * numFrames;
            ch.chanLfoPhase = std::fmod(ch.chanLfoPhase + lfoDelta, 1.0);
            const float lfoSine = static_cast<float>(std::sin(ch.chanLfoPhase * TWO_PI));
            ch.vibratoOffset = lfoSine * modDepthSemis;
        } else {
            ch.vibratoOffset = 0.0f;
        }
    }

    // 4. Update per-voice modulation once per callback & count active voices
    int liveVoiceCount = 0;
    for (int i = 0; i < maxActiveVoices_; ++i) {
        if (!voices_[i].active) continue;
        Voice& v = voices_[i];
        if (v.sample == nullptr) {
            v.stop();
            continue;
        }
        ++liveVoiceCount;
        const ChannelState& ch = channels_[v.channel];
        const bool isNordVoice = (v.channel >= 0 && v.channel < NUM_CHANNELS) && ((nordMask & (1u << v.channel)) != 0u);
        const ChannelSynthParams& sp = ch.synthParams;

        const bool isVoiceDrum = ch.isDrumChannel || (v.channel == 8 || v.channel == 9 || v.channel == 17);
        if (isVoiceDrum) {
            v.stepRate = v.baseStepRate;
        } else if (isNordVoice) {
            // Clean Nord Direct Path: only respond to PitchBend, completely isolated from Synth SF2 LFO/Filter
            if (std::abs(ch.pitchBend) > 1e-5f) {
                v.stepRate = v.baseStepRate * std::pow(2.0, static_cast<double>(ch.pitchBend) / 12.0);
            } else {
                v.stepRate = v.baseStepRate;
            }
        } else {
            float vibFade = 1.0f;
            if (sp.customEnabled && sp.vibratoDelaySec > 0.01f) {
                float delayFrames = sp.vibratoDelaySec * sampleRateF_;
                vibFade = std::clamp(static_cast<float>(v.ageFrames) / delayFrames, 0.0f, 1.0f);
            }
            const double totalBend = static_cast<double>(ch.pitchBend + (ch.vibratoOffset * vibFade));
            if (std::abs(totalBend) > 1e-5) {
                v.stepRate = v.baseStepRate * std::pow(2.0, totalBend / 12.0);
            } else {
                v.stepRate = v.baseStepRate;
            }
        }

        if (!isNordVoice && v.filterActive && sp.customEnabled) {
            float velFactor = 1.0f - sp.velToFilter * (1.0f - v.velocity * v.velocity);
            float envMod = (std::abs(sp.filterEnvAmount) > 0.01f)
                ? std::pow(2.0f, sp.filterEnvAmount * v.envLevel * 2.5f)
                : 1.0f;
            float effCutoff = std::clamp(sp.cutoffHz * velFactor * envMod, 60.0f, sampleRateF_ * 0.42f);
            v.svfF = std::clamp(2.0f * std::sin(PI * effCutoff / sampleRateF_), 0.002f, 0.82f);
        }
    }
    activeVoiceCount_.store(liveVoiceCount, std::memory_order_relaxed);

    const auto& nordSnap = nordDspEngine_.activeSnapshot();
    const bool nordOrganEnabled = nordSnap.organEnable || nordSnap.organAEnable || nordSnap.organBEnable;

    // 5. Fast silence path when 0 active voices and no FX tail!
    if (liveVoiceCount == 0 && reverbTailFrames_ <= 0 && chorusTailFrames_ <= 0 && nordMask == 0u && !nordOrganEnabled) {
        std::memset(outputInterleavedStereo, 0, static_cast<size_t>(numFrames) * 2 * sizeof(float));
        completedAudioCallbacks_.fetch_add(1, std::memory_order_release);
        return;
    }

    // 6. Block-based voice rendering with separate Original Nord Stage 4 DSP Bus vs SF2 Bus
    int32_t frameOffset = 0;
    while (frameOffset < numFrames) {
        const int32_t blockFrames = std::min(kMaxBlockFrames, numFrames - frameOffset);
        const size_t byteClear = static_cast<size_t>(blockFrames) * sizeof(float);

        std::memset(dryBufL_, 0, byteClear);
        std::memset(dryBufR_, 0, byteClear);
        std::memset(revBufL_, 0, byteClear);
        std::memset(revBufR_, 0, byteClear);
        std::memset(choBufL_, 0, byteClear);
        std::memset(choBufR_, 0, byteClear);
        std::memset(nordBufL_, 0, byteClear);
        std::memset(nordBufR_, 0, byteClear);

        bool anyRevSend = false;
        bool anyChoSend = false;
        bool anyNordVoice = false;

        if (liveVoiceCount > 0) {
            for (int i = 0; i < maxActiveVoices_; ++i) {
                if (!voices_[i].active || voices_[i].sample == nullptr) continue;
                const int vCh = voices_[i].channel;
                if (vCh >= 0 && vCh < NUM_CHANNELS && ((nordMask & (1u << vCh)) != 0u)) {
                    // Render Nord voice into dedicated Nord Stage 4 bus (zero generic SF2 reverb/chorus!)
                    bool dummyRev = false, dummyCho = false;
                    renderVoiceBlock(
                        voices_[i],
                        nordBufL_, nordBufR_,
                        revBufL_, revBufR_,
                        choBufL_, choBufR_,
                        blockFrames,
                        dummyRev,
                        dummyCho
                    );
                    anyNordVoice = true;
                } else {
                    renderVoiceBlock(
                        voices_[i],
                        dryBufL_, dryBufR_,
                        revBufL_, revBufR_,
                        choBufL_, choBufR_,
                        blockFrames,
                        anyRevSend,
                        anyChoSend
                    );
                }
            }
        }

        // Process Nord Bus through the authentic Clavia Nord Stage 4 / WX Stage-IV DSP Chain
        if (anyNordVoice || nordMask != 0u || nordOrganEnabled) {
            nordDspEngine_.processAudioBlock(nordBufL_, nordBufR_, blockFrames, anyNordVoice);
            for (int32_t f = 0; f < blockFrames; ++f) {
                dryBufL_[f] += nordBufL_[f];
                dryBufR_[f] += nordBufR_[f];
            }
        }

        if (anyRevSend && reverb_.wetLevel > 0.001f) {
            reverbTailFrames_ = sampleRate_ * 4;
        }
        if (anyChoSend && chorus_.wetMix > 0.001f) {
            chorusTailFrames_ = sampleRate_ / 2;
        }

        const bool runReverb = (reverbTailFrames_ > 0 && reverb_.wetLevel > 0.001f);
        const bool runChorus = (chorusTailFrames_ > 0 && chorus_.wetMix > 0.001f);
        if (runChorus) {
            chorus_.beginBlock(blockFrames);
        }

        float* __restrict outPtr = outputInterleavedStereo + (frameOffset * 2);
        if (runReverb && runChorus) {
            for (int32_t f = 0; f < blockFrames; ++f) {
                float choWetL = 0.0f, choWetR = 0.0f;
                chorus_.processFrame(choBufL_[f], choBufR_[f], choWetL, choWetR);
                float revWetL = 0.0f, revWetR = 0.0f;
                reverb_.processFrame(revBufL_[f], revBufR_[f], revWetL, revWetR);
                outPtr[f * 2]     = masterSoftLimit(dryBufL_[f] + choWetL + revWetL);
                outPtr[f * 2 + 1] = masterSoftLimit(dryBufR_[f] + choWetR + revWetR);
            }
        } else if (runReverb) {
            for (int32_t f = 0; f < blockFrames; ++f) {
                float revWetL = 0.0f, revWetR = 0.0f;
                reverb_.processFrame(revBufL_[f], revBufR_[f], revWetL, revWetR);
                outPtr[f * 2]     = masterSoftLimit(dryBufL_[f] + revWetL);
                outPtr[f * 2 + 1] = masterSoftLimit(dryBufR_[f] + revWetR);
            }
        } else if (runChorus) {
            for (int32_t f = 0; f < blockFrames; ++f) {
                float choWetL = 0.0f, choWetR = 0.0f;
                chorus_.processFrame(choBufL_[f], choBufR_[f], choWetL, choWetR);
                outPtr[f * 2]     = masterSoftLimit(dryBufL_[f] + choWetL);
                outPtr[f * 2 + 1] = masterSoftLimit(dryBufR_[f] + choWetR);
            }
        } else {
            for (int32_t f = 0; f < blockFrames; ++f) {
                outPtr[f * 2]     = masterSoftLimit(dryBufL_[f]);
                outPtr[f * 2 + 1] = masterSoftLimit(dryBufR_[f]);
            }
        }

        if (runReverb) {
            reverbTailFrames_ -= blockFrames;
            if (reverbTailFrames_ <= 0) {
                reverbTailFrames_ = 0;
                reverb_.clear();
            }
        }
        if (runChorus) {
            chorusTailFrames_ -= blockFrames;
            if (chorusTailFrames_ <= 0) {
                chorusTailFrames_ = 0;
                chorus_.clear();
            }
        }

        frameOffset += blockFrames;
    }

    // Signal safe RCU epoch completion so background threads can reap retired zone snapshots
    completedAudioCallbacks_.fetch_add(1, std::memory_order_release);
}

Voice* SynthCore::findFreeVoice() {
    for (int i = 0; i < maxActiveVoices_; ++i) {
        if (!voices_[i].active) {
            return &voices_[i];
        }
    }

    Voice* bestCandidate = nullptr;
    float lowestLevel = 999.0f;
    for (int i = 0; i < maxActiveVoices_; ++i) {
        if (voices_[i].envStage == EnvelopeStage::RELEASE && voices_[i].envLevel < lowestLevel) {
            lowestLevel = voices_[i].envLevel;
            bestCandidate = &voices_[i];
        }
    }
    if (bestCandidate) return bestCandidate;

    bestCandidate = &voices_[0];
    for (int i = 1; i < maxActiveVoices_; ++i) {
        if (voices_[i].envLevel < bestCandidate->envLevel) {
            bestCandidate = &voices_[i];
        }
    }
    return bestCandidate;
}

// ============================================================================
// Native Clavia Nord & WX Stage-IV Reader (.npno, .nsmp, .nsmp3, .nsmp4, .ns4p)
// ============================================================================

static uint32_t readLE32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

static uint16_t readLE16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

void SynthCore::registerSamplePcm16(int id, const int16_t* pcm, int length, int stereoType,
                                    int sampleRate, int rootKey, int tuningCents,
                                    int loopStart, int loopEnd, bool isLooped,
                                    float loopDecayPerSample) {
    if (!pcm || length <= 0) return;

    auto buf = std::make_shared<SampleBuffer>();
    buf->id = id;
    buf->pcm16.assign(pcm, pcm + length);
    buf->mappedPcm16 = nullptr;
    buf->mappedLength = 0;
    buf->stereoType = stereoType;
    buf->sampleRate = (sampleRate > 0) ? sampleRate : 35002;
    buf->rootKey = rootKey;
    buf->tuningCents = tuningCents;
    buf->loopStart = std::max(0, std::min(loopStart, length - 1));
    buf->loopEnd = std::max(buf->loopStart + 1, std::min(loopEnd, length));
    buf->isLooped = isLooped && (buf->loopEnd > buf->loopStart);
    buf->loopDecayPerSample = (loopDecayPerSample > 0.0f && loopDecayPerSample <= 1.0f) ? loopDecayPerSample : 1.0f;

    std::lock_guard<std::mutex> lock(zoneSampleMutex_);
    sampleLibrary_[id] = std::move(buf);
}

bool SynthCore::loadNordFileToChannel(int channel, const char* filePath) {
    if (!filePath || channel < 0 || channel >= NUM_CHANNELS) return false;

    FILE* fp = std::fopen(filePath, "rb");
    if (!fp) return false;

    struct stat st{};
    if (stat(filePath, &st) != 0 || st.st_size < 32) {
        std::fclose(fp);
        return false;
    }
    const int64_t fileSize = st.st_size;

    uint8_t header[128] = {0};
    size_t hdrRead = std::fread(header, 1, sizeof(header), fp);
    std::fclose(fp);
    if (hdrRead < 24) {
        return false;
    }

    std::string pathStr(filePath);
    if (pathStr.find(".ns4p") != std::string::npos || pathStr.find(".NS4P") != std::string::npos ||
        std::memcmp(header, "1NPN", 4) == 0 || (hdrRead >= 12 && std::memcmp(header + 8, "1NPN", 4) == 0)) {
        std::string parentDir = pathStr;
        size_t slashPos = parentDir.find_last_of("/\\");
        if (slashPos != std::string::npos) parentDir = parentDir.substr(0, slashPos);
        return loadNordProgram(filePath, parentDir.c_str());
    }

    int baseHash = 0;
    for (char c : pathStr) baseHash = (baseHash * 31 + static_cast<unsigned char>(c)) & 0x7FFF;
    if (baseHash == 0) baseHash = 0x1A2B;

    // 1. Decodificador Bit-Exact Clavia Nord CBIN (CNSP .npno / NSMP v2, v3, v4)
    if (std::memcmp(header, "CBIN", 4) == 0) {
        ClaviaNord::NordInstrument nordInst;
        if (ClaviaNord::decodeNordFile(filePath, nordInst, false) && nordInst.valid && !nordInst.strokes.empty()) {
            clearChannelZones(channel);

            // Registrar cada Stroke decodificado (PCM 16-bit L e R separados) na biblioteca C++
            struct StrokeSampleIds {
                uint32_t strokeId;
                int rootKey;
                int sampleIdL;
                int sampleIdR;
                bool isStereo;
                bool hasLoop;
                float sampleRate;
            };
            std::vector<StrokeSampleIds> registeredStrokes;
            registeredStrokes.reserve(nordInst.strokes.size());

            for (size_t sIdx = 0; sIdx < nordInst.strokes.size(); ++sIdx) {
                const auto& stk = nordInst.strokes[sIdx];
                if (stk.pcmLeft.empty()) continue;

                int sIdL = (baseHash << 16) | (static_cast<int>(sIdx * 2 + 1) & 0xFFFF);
                int sIdR = (baseHash << 16) | (static_cast<int>(sIdx * 2 + 2) & 0xFFFF);
                bool isStereo = (stk.numChannels == 2 && !stk.pcmRight.empty());
                int sr = static_cast<int>(std::round(stk.sampleRate));
                if (sr < 8000 || sr > 192000) sr = 35002;
                float decayPerSample = static_cast<float>(stk.loopDecayPerSample);
                int stkRootKey = std::clamp(stk.rootKey, 0, 127);

                registerSamplePcm16(
                    sIdL,
                    stk.pcmLeft.data(),
                    static_cast<int>(stk.pcmLeft.size()),
                    isStereo ? 1 : 0,
                    sr,
                    stkRootKey,
                    0,
                    static_cast<int>(stk.loopStartFrame),
                    static_cast<int>(stk.loopEndFrame),
                    stk.hasLoop,
                    decayPerSample
                );

                if (isStereo) {
                    registerSamplePcm16(
                        sIdR,
                        stk.pcmRight.data(),
                        static_cast<int>(stk.pcmRight.size()),
                        2,
                        sr,
                        stkRootKey,
                        0,
                        static_cast<int>(stk.loopStartFrame),
                        static_cast<int>(stk.loopEndFrame),
                        stk.hasLoop,
                        decayPerSample
                    );
                }

                registeredStrokes.push_back({
                    stk.strokeId,
                    stkRootKey,
                    sIdL,
                    isStereo ? sIdR : sIdL,
                    isStereo,
                    stk.hasLoop,
                    static_cast<float>(sr)
                });
            }

            if (!registeredStrokes.empty()) {
                // Clean Nord Direct Path: transparent acoustic envelope & full bandwidth (20 kHz)
                const bool isPiano = (nordInst.formatTag == "NPNO");
                const float atk = 0.001f;
                const float dec = 1.0f;
                const float sus = 1.0f;
                const float rel = isPiano ? 0.38f : 0.35f;
                const float cutoff = 20000.0f;

                beginChannelZones(channel);

                for (size_t zIdx = 0; zIdx < nordInst.zones.size(); ++zIdx) {
                    const auto& z = nordInst.zones[zIdx];
                    const StrokeSampleIds* matched = nullptr;
                    for (const auto& rs : registeredStrokes) {
                        if (rs.strokeId == z.strokeId) {
                            matched = &rs;
                            break;
                        }
                    }
                    if (!matched) {
                        matched = &registeredStrokes[zIdx % registeredStrokes.size()];
                    }

                    int lowKey = std::clamp(z.keyLow, 0, 127);
                    int highKey = std::clamp(z.keyHigh, lowKey, 127);
                    int rootKey = std::clamp((z.rootKey > 0 && z.rootKey <= 127) ? z.rootKey : matched->rootKey, 0, 127);
                    int fineTune = std::clamp(static_cast<int>(std::round(z.fineTuneCents)), -100, 100);
                    float attenDb = std::clamp(-z.gainDb, 0.0f, 40.0f);
                    int loopMode = matched->hasLoop ? 1 : 0;

                    if (matched->isStereo) {
                        addChannelZone(
                            channel, lowKey, highKey, z.lowVel, z.highVel,
                            rootKey, fineTune, 0, -1.0f,
                            matched->sampleIdL, loopMode,
                            atk, dec, sus, rel, false,
                            attenDb, cutoff, 0
                        );
                        addChannelZone(
                            channel, lowKey, highKey, z.lowVel, z.highVel,
                            rootKey, fineTune, 0, 1.0f,
                            matched->sampleIdR, loopMode,
                            atk, dec, sus, rel, false,
                            attenDb, cutoff, 0
                        );
                    } else {
                        addChannelZone(
                            channel, lowKey, highKey, z.lowVel, z.highVel,
                            rootKey, fineTune, 0, 0.0f,
                            matched->sampleIdL, loopMode,
                            atk, dec, sus, rel, false,
                            attenDb, cutoff, 0
                        );
                    }
                }

                commitChannelZones(channel, false);
                resetChannelSynthParams(channel);
                nordChannelMask_.fetch_or(1u << channel, std::memory_order_release);
                return activeZoneTables_[channel].load(std::memory_order_acquire) != nullptr;
            }
        }
        return false;
    }

    bool isNpno = (pathStr.find(".npno") != std::string::npos || pathStr.find(".NPNO") != std::string::npos);
    bool isNsmp = (pathStr.find(".nsmp") != std::string::npos || pathStr.find(".NSMP") != std::string::npos);

    if (std::memcmp(header, "RIFF", 4) == 0 && std::memcmp(header + 8, "WAVE", 4) == 0) {
        int sampleRate = static_cast<int>(readLE32(header + 24));
        if (sampleRate < 8000 || sampleRate > 192000) sampleRate = 44100;
        int channelsCount = readLE16(header + 22);
        int64_t dataOffset = 44;
        int totalSamples = static_cast<int>((fileSize - dataOffset) / 2);
        if (totalSamples <= 0) return false;

        int sampleId = (baseHash << 16) | 1;

        clearChannelZones(channel);
        registerSampleFromFile(sampleId, filePath, dataOffset, totalSamples / std::max(1, channelsCount),
                               0, sampleRate, 60, 0,
                               isNsmp ? (totalSamples / 4) : 0,
                               isNsmp ? (totalSamples - 64) : 0,
                               isNsmp);
        beginChannelZones(channel);
        addChannelZone(channel, 0, 127, 0, 127, 60, 0, 0, 0.0f, sampleId,
                       isNsmp ? 1 : 0, 0.002f, isNpno ? 1.8f : 0.8f, isNpno ? 0.1f : 0.9f, isNpno ? 0.45f : 1.2f, false);
        commitChannelZones(channel, false);
        resetChannelSynthParams(channel);
        nordChannelMask_.fetch_or(1u << channel, std::memory_order_release);
        return activeZoneTables_[channel].load(std::memory_order_acquire) != nullptr;
    }

    return false;
}

bool SynthCore::loadNordPiano(int slot, const char* filePath) {
    int clampedSlot = std::clamp(slot, 0, 1);
    int targetChannel = (clampedSlot == 1) ? 1 : 0;
    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        nordParams_[clampedSlot == 1 ? "lb_p_on" : "p_on"] = 1.0f;
        if (filePath) nordPianoFiles_[clampedSlot] = filePath;
    }
    return loadNordFileToChannel(targetChannel, filePath);
}

bool SynthCore::loadNordSample(int layer, const char* filePath) {
    int clampedLayer = std::clamp(layer, 0, 2);
    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        if (clampedLayer == 0) nordParams_["s_on"] = 1.0f;
        else if (clampedLayer == 1) nordParams_["lb_s_on"] = 1.0f;
        else nordParams_["lc_s_on"] = 1.0f;
        if (filePath) nordSampleFiles_[clampedLayer] = filePath;
    }
    return loadNordFileToChannel(clampedLayer, filePath);
}

std::string SynthCore::inspectNordFile(const char* filePath) {
    return ClaviaNord::inspectNordFileJson(filePath);
}

bool SynthCore::saveNordProgram(const char* filePath, const char* programName, const char* categoryName) {
    if (!filePath) return false;
    FILE* f = std::fopen(filePath, "wb");
    if (!f) return false;

    std::string pName = (programName && programName[0]) ? programName : "Custom Stage 4";
    std::string cName = (categoryName && categoryName[0]) ? categoryName : "Grand";
    std::string pFile0, pFile1, sFile0, sFile1, sFile2;
    std::unordered_map<std::string, float> paramsSnapshot;

    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        pFile0 = nordPianoFiles_[0];
        pFile1 = nordPianoFiles_[1];
        sFile0 = nordSampleFiles_[0];
        sFile1 = nordSampleFiles_[1];
        sFile2 = nordSampleFiles_[2];
        paramsSnapshot = nordParams_;
    }
    const auto dspParams = nordDspEngine_.getAllParamsSnapshot();
    for (const auto& kv : dspParams) {
        paramsSnapshot[kv.first] = kv.second;
    }

    auto baseFileName = [](const std::string& p) -> std::string {
        size_t pos = p.find_last_of("/\\");
        return (pos == std::string::npos) ? p : p.substr(pos + 1);
    };

    std::ostringstream xml;
    xml << "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        << "<NP format=\"NS4P\" version=\"4\" name=\"" << ClaviaNord::escapeJsonStr(pName) << "\" "
        << "cat=\"" << ClaviaNord::escapeJsonStr(cName) << "\" "
        << "p_fn0=\"" << ClaviaNord::escapeJsonStr(baseFileName(pFile0)) << "\" "
        << "p_fp0=\"" << ClaviaNord::escapeJsonStr(pFile0) << "\" "
        << "p_fn1=\"" << ClaviaNord::escapeJsonStr(baseFileName(pFile1)) << "\" "
        << "p_fp1=\"" << ClaviaNord::escapeJsonStr(pFile1) << "\" "
        << "s_fn0=\"" << ClaviaNord::escapeJsonStr(baseFileName(sFile0)) << "\" "
        << "samplePath=\"" << ClaviaNord::escapeJsonStr(sFile0) << "\" "
        << "s_fn1=\"" << ClaviaNord::escapeJsonStr(baseFileName(sFile1)) << "\" "
        << "samplePathB=\"" << ClaviaNord::escapeJsonStr(sFile1) << "\" "
        << "s_fn2=\"" << ClaviaNord::escapeJsonStr(baseFileName(sFile2)) << "\" "
        << "samplePathC=\"" << ClaviaNord::escapeJsonStr(sFile2) << "\">\n";

    for (const auto& kv : paramsSnapshot) {
        xml << "  <PARAM id=\"" << ClaviaNord::escapeJsonStr(kv.first) << "\" value=\"" << kv.second << "\"/>\n";
    }
    xml << "</NP>\n";

    std::string outStr = xml.str();
    size_t written = std::fwrite(outStr.data(), 1, outStr.size(), f);
    std::fclose(f);
    return written == outStr.size();
}

static std::string extractXmlAttribute(const std::string& xml, const char* attrName) {
    std::string pattern = std::string(attrName) + "=\"";
    size_t pos = xml.find(pattern);
    if (pos == std::string::npos) return "";
    size_t start = pos + pattern.size();
    size_t end = xml.find('"', start);
    if (end == std::string::npos) return "";
    return xml.substr(start, end - start);
}

bool SynthCore::loadNordProgram(const char* filePath, const char* soundFoldersPath) {
    if (!filePath) return false;
    FILE* fp = std::fopen(filePath, "rb");
    if (!fp) return false;

    struct stat st{};
    if (stat(filePath, &st) != 0 || st.st_size < 16) {
        std::fclose(fp);
        return false;
    }

    const size_t maxRead = static_cast<size_t>(std::min<int64_t>(st.st_size, 2 * 1024 * 1024));
    std::vector<uint8_t> buf(maxRead);
    size_t nRead = std::fread(buf.data(), 1, maxRead, fp);
    std::fclose(fp);
    if (nRead < 16) return false;

    std::string folderBase = soundFoldersPath ? soundFoldersPath : "";
    if (!folderBase.empty() && folderBase.back() != '/') folderBase += '/';

    size_t cursor = 0;
    bool has1Npn = false;
    if (nRead >= 16 && std::memcmp(buf.data() + 8, "1NPN", 4) == 0) {
        has1Npn = true;
        cursor = 16;
    } else if (std::memcmp(buf.data(), "1NPN", 4) == 0) {
        has1Npn = true;
        cursor = 8;
    }

    auto readCString = [&](size_t& pos) -> std::string {
        if (pos >= nRead) return "";
        size_t start = pos;
        while (pos < nRead && buf[pos] != 0) pos++;
        std::string s(reinterpret_cast<const char*>(buf.data() + start), pos - start);
        if (pos < nRead && buf[pos] == 0) pos++;
        return s;
    };

    if (has1Npn) {
        std::string pianoAName = readCString(cursor);
        std::string pianoAPath = readCString(cursor);
        cursor += 6;
        std::string pianoBName = readCString(cursor);
        std::string pianoBPath = readCString(cursor);
        cursor += 6;
        if (cursor + 4 <= nRead) {
            float masterLvl = 0.8f;
            std::memcpy(&masterLvl, buf.data() + cursor, sizeof(float));
            std::lock_guard<std::mutex> lock(zoneSampleMutex_);
            nordParams_["master_level"] = std::clamp(masterLvl, 0.0f, 1.0f);
            cursor += 4;
        }
        if (!pianoAPath.empty()) {
            loadNordPiano(0, pianoAPath.c_str());
        } else if (!pianoAName.empty() && !folderBase.empty()) {
            loadNordPiano(0, (folderBase + pianoAName).c_str());
        }
        if (!pianoBPath.empty()) {
            loadNordPiano(1, pianoBPath.c_str());
        } else if (!pianoBName.empty() && !folderBase.empty()) {
            loadNordPiano(1, (folderBase + pianoBName).c_str());
        }
    }

    std::string content(reinterpret_cast<const char*>(buf.data()), nRead);
    size_t xmlPos = content.find("<NP");
    if (xmlPos != std::string::npos) {
        std::string xml = content.substr(xmlPos);

        std::string pianoA = extractXmlAttribute(xml, "p_fp0");
        if (pianoA.empty()) {
            std::string pName0 = extractXmlAttribute(xml, "p_fn0");
            if (!pName0.empty() && !folderBase.empty()) pianoA = folderBase + pName0;
        }
        std::string pianoB = extractXmlAttribute(xml, "p_fp1");
        if (pianoB.empty()) {
            std::string pName1 = extractXmlAttribute(xml, "p_fn1");
            if (!pName1.empty() && !folderBase.empty()) pianoB = folderBase + pName1;
        }
        if (!pianoA.empty()) loadNordPiano(0, pianoA.c_str());
        if (!pianoB.empty()) loadNordPiano(1, pianoB.c_str());

        std::string sampleA = extractXmlAttribute(xml, "samplePath");
        if (sampleA.empty()) {
            std::string sName = extractXmlAttribute(xml, "s_fn0");
            if (sName.empty()) sName = extractXmlAttribute(xml, "sample");
            if (!sName.empty() && !folderBase.empty()) sampleA = folderBase + sName;
        }
        std::string sampleB = extractXmlAttribute(xml, "samplePathB");
        if (sampleB.empty()) {
            std::string sNameB = extractXmlAttribute(xml, "s_fn1");
            if (sNameB.empty()) sNameB = extractXmlAttribute(xml, "sampleB");
            if (!sNameB.empty() && !folderBase.empty()) sampleB = folderBase + sNameB;
        }
        std::string sampleC = extractXmlAttribute(xml, "samplePathC");
        if (sampleC.empty()) {
            std::string sNameC = extractXmlAttribute(xml, "s_fn2");
            if (sNameC.empty()) sNameC = extractXmlAttribute(xml, "sampleC");
            if (!sNameC.empty() && !folderBase.empty()) sampleC = folderBase + sNameC;
        }

        if (!sampleA.empty()) loadNordSample(0, sampleA.c_str());
        if (!sampleB.empty()) loadNordSample(1, sampleB.c_str());
        if (!sampleC.empty()) loadNordSample(2, sampleC.c_str());

        size_t searchPos = 0;
        while (true) {
            size_t pTag = xml.find("<PARAM", searchPos);
            if (pTag == std::string::npos) break;
            size_t pEnd = xml.find("/>", pTag);
            if (pEnd == std::string::npos) break;
            std::string tag = xml.substr(pTag, pEnd - pTag + 2);
            std::string pid = extractXmlAttribute(tag, "id");
            std::string pval = extractXmlAttribute(tag, "value");
            if (!pid.empty() && !pval.empty()) {
                float v = std::strtof(pval.c_str(), nullptr);
                setNordParam(pid.c_str(), v);
            }
            searchPos = pEnd + 2;
        }
        return true;
    }

    return has1Npn;
}

void SynthCore::setNordParam(const char* paramId, float value) {
    if (!paramId) return;
    std::string id(paramId);
    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        nordParams_[id] = value;
    }
    // Route directly into the authentic Clavia Nord Stage 4 / WX Stage-IV DSP Engine (all 920 parameters!)
    nordDspEngine_.setParam(id, value);
}

float SynthCore::getNordParam(const char* paramId) {
    if (!paramId) return 0.0f;
    std::string id(paramId);
    {
        std::lock_guard<std::mutex> lock(zoneSampleMutex_);
        auto it = nordParams_.find(id);
        if (it != nordParams_.end()) {
            return it->second;
        }
    }
    return nordDspEngine_.getParam(id);
}

} // namespace arranger
