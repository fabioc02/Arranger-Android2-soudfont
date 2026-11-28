#ifndef SYNTH_CORE_H
#define SYNTH_CORE_H

#include <vector>
#include <unordered_map>
#include <memory>
#include <mutex>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <algorithm>
#include <string>
#include "NordStageDspEngine.h"

namespace arranger {

struct MappedFile {
    void* data = nullptr;
    size_t size = 0;
    ~MappedFile();
};

struct SampleBuffer {
    int id = 0;
    std::vector<float> pcm;     // Mono float PCM (used for small float buffers)
    std::vector<int16_t> pcm16; // Fallback heap 16-bit PCM
    std::shared_ptr<const MappedFile> mappedFileOwner; // Shared zero-copy mmap owner for .sf2 files
    const int16_t* mappedPcm16 = nullptr;              // Direct zero-copy pointer into mmap'd .sf2
    int mappedLength = 0;
    int sampleRate = 44100;
    int rootKey = 60;
    int tuningCents = 0;
    int loopStart = 0;
    int loopEnd = 0;
    bool isLooped = false;
    float loopDecayPerSample = 1.0f;
    int stereoType = 0; // 0 = MONO, 1 = LEFT, 2 = RIGHT
    float peakAmplitude = 0.5f;
    float normGain = 1.0f;

    inline const int16_t* rawPcm16() const {
        if (mappedPcm16 != nullptr) return mappedPcm16;
        if (!pcm16.empty()) return pcm16.data();
        return nullptr;
    }

    inline bool empty() const {
        return mappedLength <= 0 && pcm16.empty() && pcm.empty();
    }

    inline int length() const {
        if (mappedLength > 0) return mappedLength;
        return !pcm16.empty() ? static_cast<int>(pcm16.size()) : static_cast<int>(pcm.size());
    }

    inline float sampleAt(int idx) const {
        const int16_t* p16 = rawPcm16();
        if (p16 != nullptr) {
            return static_cast<float>(p16[idx]) * (1.0f / 32768.0f);
        }
        return pcm[idx];
    }
};

struct NativeZone {
    int lowKey = 0;
    int highKey = 127;
    int lowVel = 0;
    int highVel = 127;
    int rootKey = 60;
    int fineTuneCents = 0;
    int coarseTuneSemitones = 0;
    float pan = 0.0f; // -1.0f to +1.0f
    int sampleId = -1;
    int loopMode = 0; // 0 = NO_LOOP, 1 = CONTINUOUS_LOOP, 2 = LOOP_DURING_RELEASE
    float attackSec = 0.002f;
    float decaySec = 0.1f;
    float sustainLevel = 1.0f;
    float releaseSec = 0.25f;
    float attenuationDb = 0.0f;
    float filterCutoffHz = 20000.0f;
    int exclusiveClass = 0;
    std::shared_ptr<const SampleBuffer> samplePtr;
};

// Immutable lock-free snapshot published to the real-time Oboe audio thread.
// Eliminates all mutex locks and retries during handleNoteOn()!
struct ChannelZoneTable {
    std::vector<NativeZone> zones;
    bool has16PointDrumZones[128] = {false};
};

struct DrumRRResult {
    int lookupVelocity = 100;
    int gainVelocity = 100;
    float extraPitchCents = 0.0f;
    float extraPitchRatio = 1.0f;
    float extraGainLinear = 1.0f;
    float extraPanOffset = 0.0f;
    float extraCutoffHz = 20000.0f;
    uint8_t step = 0;
};

class DrumRoundRobinEngine {
private:
    uint8_t rrCounter_[18][128] = {{0}};
    bool enabled_ = true;

public:
    void reset() {
        for (int c = 0; c < 18; ++c) {
            for (int k = 0; k < 128; ++k) {
                rrCounter_[c][k] = 0;
            }
        }
    }

    void setEnabled(bool enabled) { enabled_ = enabled; }
    bool isEnabled() const { return enabled_; }

    inline uint8_t selectSf2RoundRobinVelocity(int ch, int note, int vel) {
        if (vel <= 0) return static_cast<uint8_t>(vel);
        int safeCh = std::clamp(ch, 0, 17);
        int safeNote = std::clamp(note, 0, 127);
        uint8_t rr = (rrCounter_[safeCh][safeNote] + 1) & 3;
        rrCounter_[safeCh][safeNote] = rr;
        int out = (vel <= 64) ? (8 + rr * 16) : (72 + rr * 16);
        return static_cast<uint8_t>(std::clamp(out, 1, 127));
    }

    inline DrumRRResult processNoteOn(int channel, int key, int originalVelocity, bool has16PointZones = true) {
        int ch = std::clamp(channel, 0, 17);
        key = std::clamp(key, 0, 127);
        originalVelocity = std::clamp(originalVelocity, 1, 127);

        if (!enabled_) {
            return DrumRRResult{originalVelocity, originalVelocity, 0.0f, 1.0f, 1.0f, 0.0f, 20000.0f, 0};
        }

        uint8_t step = (rrCounter_[ch][key] + 1) & 3;
        rrCounter_[ch][key] = step;
        int lookupVel;
        if (has16PointZones) {
            lookupVel = (originalVelocity <= 64) ? (8 + step * 16) : (72 + step * 16);
        } else {
            int base = (originalVelocity <= 64) ? (1 + ((originalVelocity - 1) / 16) * 16) : (65 + ((originalVelocity - 65) / 16) * 16);
            lookupVel = std::clamp(base + step * 4 + 2, 1, 127);
        }

        return DrumRRResult{
            lookupVel,
            originalVelocity,
            0.0f,
            1.0f,
            1.0f,
            0.0f,
            20000.0f,
            step
        };
    }
};

enum class EnvelopeStage : uint8_t {
    IDLE = 0,
    ATTACK,
    HOLD,
    DECAY,
    SUSTAIN,
    RELEASE
};

struct ChannelSynthParams {
    bool customEnabled = false;
    float attackSec = 0.003f;       // 0.001s to 2.50s
    float holdSec = 0.000f;         // 0.000s to 1.50s
    float decaySec = 1.200f;        // 0.010s to 8.00s
    float sustainLevel = 0.85f;     // 0.00 to 1.00
    float releaseSec = 0.350f;      // 0.010s to 5.00s
    float cutoffHz = 18500.0f;      // 80 Hz to 20000 Hz
    float resonance = 0.05f;        // 0.00 to 0.92
    int filterType = 0;             // 0 = LowPass, 1 = BandPass, 2 = HighPass
    float velToFilter = 0.30f;      // 0.00 to 1.00
    float filterEnvAmount = 0.0f;   // -1.00 to +1.00
    float vibratoDepthCents = 0.0f; // 0 to 100 cents
    float vibratoRateHz = 5.5f;     // 0.5 to 12.0 Hz
    float vibratoDelaySec = 0.25f;  // 0.0 to 2.0s
    int coarseTuneSemis = 0;        // -24 to +24 semitones
    int fineTuneCents = 0;          // -100 to +100 cents
    float velSensitivity = 0.90f;   // 0.0 to 1.0
    float stereoWidth = 1.0f;       // 0.0 (Mono) to 2.0 (Wide)
    float driveGain = 0.0f;         // 0.0 to 1.0 soft saturation
};

struct Voice {
    bool active = false;
    int channel = 0;
    int note = 60;
    int sampleId = -1;
    int exclusiveClass = 0;
    float velocity = 0.8f;
    const SampleBuffer* sample = nullptr;

    double samplePos = 0.0;
    double baseStepRate = 1.0;
    double stepRate = 1.0;
    bool isSustainedByPedal = false;

    bool isLooped = false;
    int loopMode = 0;
    int loopStart = 0;
    int loopEnd = 0;
    float loopGain = 1.0f;

    EnvelopeStage envStage = EnvelopeStage::IDLE;
    float envLevel = 0.0f;
    float attackRate = 0.01f;
    int holdFramesRemaining = 0;
    float decayRate = 0.002f;
    float sustainLevel = 1.0f;
    float releaseRate = 0.005f;
    int ageFrames = 0;

    // Real-time Chamberlin SVF 2-pole filter & drive per voice
    bool filterActive = false;
    int filterType = 0;
    float svfLow = 0.0f;
    float svfBand = 0.0f;
    float svfF = 0.75f;
    float svfQ = 0.90f;
    float drive = 0.0f;

    float gainL = 0.6f;
    float gainR = 0.6f;
    float reverbSend = 0.0f;
    float chorusSend = 0.0f;

    void release() {
        if (active && envStage != EnvelopeStage::RELEASE && envStage != EnvelopeStage::IDLE) {
            envStage = EnvelopeStage::RELEASE;
        }
    }

    void quickStealRelease(float sampleRateF) {
        if (active && envStage != EnvelopeStage::IDLE) {
            envStage = EnvelopeStage::RELEASE;
            float fastRate = 1.0f / (0.008f * sampleRateF);
            if (releaseRate < fastRate) {
                releaseRate = fastRate;
            }
        }
    }

    void stop() {
        active = false;
        envStage = EnvelopeStage::IDLE;
        envLevel = 0.0f;
        holdFramesRemaining = 0;
        ageFrames = 0;
        svfLow = 0.0f;
        svfBand = 0.0f;
        filterActive = false;
        sample = nullptr;
        sampleId = -1;
        exclusiveClass = 0;
        isSustainedByPedal = false;
        loopGain = 1.0f;
    }
};

struct DrumKeyTuning {
    int pitchCoarse = 64; // 0..127 (64 = 0 semitones)
    int pitchFine = 64;   // 0..127 (64 = 0 cents)
    int level = 127;      // 0..127 (127 = 100% gain)
    int pan = 64;         // 0..127 (64 = center)
    int reverb = 0;       // 0..127
    int chorus = 0;       // 0..127
};

struct ChannelState {
    float volume = 1.0f;
    float pan = 0.0f;
    float expression = 1.0f;
    float pitchBend = 0.0f;
    float modulation = 0.0f;
    float smoothedModulation = 0.0f;
    float vibratoOffset = 0.0f;
    double chanLfoPhase = 0.0;
    float reverbSend = 0.0f;
    float chorusSend = 0.0f;
    float dspSend = 0.0f;
    bool sustainPedal = false;
    int program = 0;
    bool isDrumChannel = false;
    bool roundRobinEnabled = true;
    ChannelSynthParams synthParams;
};

static inline float flushDenormal(float x) {
    return (std::abs(x) < 1e-18f) ? 0.0f : x;
}

// Studio Freeverb-style Stereo Reverb Processor (zero allocation, denormal-proof)
class NativeStereoReverb {
public:
    void init(int sampleRate);
    void clear();
    inline void processFrame(float inL, float inR, float& outWetL, float& outWetR) {
        const float feedback = (roomSize * 0.28f) + 0.70f;
        const float scaledL = inL * 0.015f;
        const float scaledR = inR * 0.015f;

        float accL = 0.0f;
        float accR = 0.0f;
        for (int c = 0; c < 8; ++c) {
            accL += combsL_[c].process(scaledL, damp, feedback);
            accR += combsR_[c].process(scaledR, damp, feedback);
        }
        for (int a = 0; a < 4; ++a) {
            accL = allpassesL_[a].process(accL);
            accR = allpassesR_[a].process(accR);
        }
        outWetL = accL * wetLevel;
        outWetR = accR * wetLevel;
    }

    float roomSize = 0.80f;
    float damp = 0.25f;
    float wetLevel = 0.32f;

private:
    struct Comb {
        std::vector<float> buf;
        int idx = 0;
        float store = 0.0f;
        void resize(int n) {
            buf.assign(std::max(16, n), 0.0f);
            idx = 0;
            store = 0.0f;
        }
        void clear() {
            std::fill(buf.begin(), buf.end(), 0.0f);
            idx = 0;
            store = 0.0f;
        }
        inline float process(float input, float dmp, float fb) {
            float output = buf[idx];
            store = flushDenormal((output * (1.0f - dmp)) + (store * dmp));
            buf[idx] = flushDenormal(input + (store * fb));
            if (++idx >= static_cast<int>(buf.size())) idx = 0;
            return output;
        }
    };

    struct Allpass {
        std::vector<float> buf;
        int idx = 0;
        void resize(int n) {
            buf.assign(std::max(16, n), 0.0f);
            idx = 0;
        }
        void clear() {
            std::fill(buf.begin(), buf.end(), 0.0f);
            idx = 0;
        }
        inline float process(float input) {
            float bufOut = buf[idx];
            float output = -input + bufOut;
            buf[idx] = flushDenormal(input + (bufOut * 0.5f));
            if (++idx >= static_cast<int>(buf.size())) idx = 0;
            return output;
        }
    };

    Comb combsL_[8];
    Comb combsR_[8];
    Allpass allpassesL_[4];
    Allpass allpassesR_[4];
};

// Studio Quadrature Stereo Chorus Processor (trig-free quadrature oscillator, denormal-proof)
class NativeStereoChorus {
public:
    void init(int sampleRate);
    void clear();
    void beginBlock(int32_t blockFrames);
    void processFrame(float inL, float inR, float& outWetL, float& outWetR);

    float rateHz = 0.8f;
    float depthMs = 3.5f;
    float feedback = 0.25f;
    float wetMix = 0.40f;

private:
    int sampleRate_ = 48000;
    int maxDelaySamples_ = 1920;
    std::vector<float> delayL_;
    std::vector<float> delayR_;
    int writeIdx_ = 0;
    float oscSin_ = 0.0f;
    float oscCos_ = 1.0f;
    float rotSin_ = 0.0f;
    float rotCos_ = 1.0f;
    float depthSamples_ = 168.0f;
    float baseDelay_ = 170.0f;
};

enum class MidiCmdType : uint8_t {
    NOTE_ON = 0,
    NOTE_OFF = 1,
    CONTROL_CHANGE = 2,
    PITCH_BEND = 3,
    PROGRAM_CHANGE = 4,
    ALL_NOTES_OFF = 5,
    DRUM_KEY_TUNING = 6,
    RESET_DRUM_TUNING = 7,
    SET_DRUM_RR = 8,
    SET_CHANNEL_RR = 9,
    SET_CHANNEL_DRUM_MODE = 10,
    RESET_DRUM_RR = 11,
    SET_MAX_POLYPHONY = 12,
    RESET_ENGINE = 13
};

struct MidiCmd {
    MidiCmdType type = MidiCmdType::NOTE_ON;
    int16_t channel = 0;
    int16_t data1 = 0;
    int16_t data2 = 0;
    int16_t data3 = 0;
    int16_t data4 = 0;
    int16_t data5 = 0;
    int16_t data6 = 0;
};

class SynthCore {
public:
    SynthCore();
    ~SynthCore();

    void initialize(int sampleRate);
    void reset();

    // Sample & Zone Management (always runs on background loader threads, NEVER blocks audio thread)
    bool hasSample(int id);
    void registerSample(int id, const float* pcm, int length, int stereoType,
                        int sampleRate, int rootKey, int tuningCents,
                        int loopStart, int loopEnd, bool isLooped);
    bool registerSampleFromFile(int id, const char* filePath, int64_t byteOffset, int lengthSamples,
                                int stereoType, int sampleRate, int rootKey, int tuningCents,
                                int loopStart, int loopEnd, bool isLooped);
    void clearChannelZones(int channel);
    void beginChannelZones(int channel);
    void addChannelZone(int channel, int lowKey, int highKey, int lowVel, int highVel,
                        int rootKey, int fineTune, int coarseTune, float pan,
                        int sampleId, int loopMode,
                        float attackSec, float decaySec, float sustainLevel, float releaseSec,
                        bool isDrum,
                        float attenuationDb = 0.0f, float filterCutoffHz = 20000.0f, int exclusiveClass = 0);
    void commitChannelZones(int channel, bool isDrum);
    void clearAllSamples();
    void pruneUnusedSamples();

    // Native Clavia Nord / WX Stage-IV Reader (.npno, .nsmp, .nsmp3, .nsmp4, .ns4p)
    void registerSamplePcm16(int id, const int16_t* pcm, int length, int stereoType,
                             int sampleRate, int rootKey, int tuningCents,
                             int loopStart, int loopEnd, bool isLooped,
                             float loopDecayPerSample = 1.0f);
    bool loadNordFileToChannel(int channel, const char* filePath);
    bool loadNordPiano(int slot, const char* filePath);
    bool loadNordSample(int layer, const char* filePath);
    bool loadNordProgram(const char* filePath, const char* soundFoldersPath);
    std::string inspectNordFile(const char* filePath);
    bool saveNordProgram(const char* filePath, const char* programName, const char* categoryName);
    void setNordParam(const char* paramId, float value);
    float getNordParam(const char* paramId);

    // Real-time Drum Key Tuning & 4x Round-Robin (Revo!Drums style)
    void setDrumKeyTuning(int note, int pitchCoarse, int pitchFine, int level, int pan, int reverb, int chorus);
    void resetDrumTuning();
    void setDrumRoundRobinEnabled(bool enabled);
    void setChannelRoundRobinEnabled(int channel, bool enabled);
    void setChannelDrumMode(int channel, bool isDrum);
    void resetDrumRoundRobin();

    // Real-time Per-Channel SoundFont Synthesis & DSP Parameters
    void setChannelSynthParams(int channel, bool customEnabled,
                               float attackSec, float holdSec, float decaySec, float sustainLevel, float releaseSec,
                               float cutoffHz, float resonance, int filterType, float velToFilter, float filterEnvAmount,
                               float vibratoDepthCents, float vibratoRateHz, float vibratoDelaySec,
                               int coarseTuneSemis, int fineTuneCents,
                               float velSensitivity, float stereoWidth, float driveGain);
    void resetChannelSynthParams(int channel);
    void setMasterReverbParams(float roomSize, float damp, float wetLevel);
    void setMasterChorusParams(float rateHz, float depthMs, float feedback, float wetMix);

    // MIDI Interface (Wait-free / Lock-free bounded MPSC ring buffer)
    void noteOn(int channel, int note, int velocity);
    void noteOff(int channel, int note);
    void controlChange(int channel, int controller, int value);
    void pitchBend(int channel, int value);
    void programChange(int channel, int program);
    void allNotesOff(int channel = -1);

    // Audio Rendering Callback (called EXCLUSIVELY on high-priority Oboe audio thread)
    void render(float* outputInterleavedStereo, int32_t numFrames);

    void setMaxPolyphony(int voices);
    int getMaxPolyphony() const { return maxActiveVoices_; }
    int getActiveVoiceCount() const { return activeVoiceCount_.load(std::memory_order_relaxed); }
    uint64_t getDroppedCommandCount() const { return droppedCmdCount_.load(std::memory_order_relaxed); }

private:
    static constexpr int ABSOLUTE_MAX_VOICES = 128;
    static constexpr int NUM_CHANNELS = 18; // 0..15 MIDI + 16 PREVIEW + 17 METRONOME
    static constexpr uint32_t CMD_QUEUE_SIZE = 4096;
    static constexpr uint32_t CMD_QUEUE_MASK = CMD_QUEUE_SIZE - 1;
    static constexpr uint32_t MAX_COMMANDS_PER_CALLBACK = 512;
    static constexpr int32_t kMaxBlockFrames = 256;

    // Vyukov bounded lock-free MPSC ring buffer slot
    struct CmdSlot {
        std::atomic<uint32_t> sequence{0};
        MidiCmd cmd{};
    };

    struct RetiredZoneTable {
        std::shared_ptr<const ChannelZoneTable> table;
        uint64_t retireAfterCallback = 0;
    };

    struct PendingReverbParams {
        float roomSize = 0.80f;
        float damp = 0.25f;
        float wetLevel = 0.32f;
    };

    struct PendingChorusParams {
        float rateHz = 0.8f;
        float depthMs = 3.5f;
        float feedback = 0.25f;
        float wetMix = 0.40f;
    };

    int sampleRate_ = 48000;
    float sampleRateF_ = 48000.0f;
    int maxActiveVoices_ = 128;
    std::atomic<int> activeVoiceCount_{0};
    std::atomic<uint64_t> droppedCmdCount_{0};
    std::atomic<uint64_t> completedAudioCallbacks_{0};

    // Guaranteed-delivery channel voice stop mask (never drops even under extreme MIDI flood)
    std::atomic<uint32_t> pendingStopChannelMask_{0};

    // Lock-free MPSC command ring buffer (zero spinlock, zero priority inversion!)
    CmdSlot cmdSlots_[CMD_QUEUE_SIZE];
    alignas(64) std::atomic<uint32_t> cmdWritePos_{0};
    alignas(64) std::atomic<uint32_t> cmdReadPos_{0};

    // Lock-free active zone table pointers read by the Oboe audio thread
    std::atomic<const ChannelZoneTable*> activeZoneTables_[NUM_CHANNELS];

    // Background-only zone & sample management (protected by zoneSampleMutex_, NEVER locked on audio thread)
    std::mutex zoneSampleMutex_;
    std::vector<NativeZone> stagingZones_[NUM_CHANNELS];
    std::shared_ptr<const ChannelZoneTable> publishedZoneTables_[NUM_CHANNELS];
    std::vector<RetiredZoneTable> retiredZoneTables_;
    std::unordered_map<int, std::shared_ptr<const SampleBuffer>> sampleLibrary_;
    std::unordered_map<std::string, std::shared_ptr<const MappedFile>> mappedFiles_;
    std::unordered_map<std::string, float> nordParams_;
    std::string nordPianoFiles_[2];
    std::string nordSampleFiles_[3];

    // Lock-free seqlock-style parameter mailboxes for float synth/FX params
    std::mutex paramWriteMutex_;
    ChannelSynthParams pendingSynthParams_[NUM_CHANNELS];
    std::atomic<uint32_t> dirtySynthParamsMask_{0};
    PendingReverbParams pendingReverb_;
    std::atomic<bool> dirtyReverb_{false};
    PendingChorusParams pendingChorus_;
    std::atomic<bool> dirtyChorus_{false};

    // Audio-thread-ONLY DSP state (zero concurrent mutation!)
    Voice voices_[ABSOLUTE_MAX_VOICES];
    ChannelState channels_[NUM_CHANNELS];
    DrumKeyTuning drumTuning_[128];
    DrumRoundRobinEngine drumRR_;

    NativeStereoReverb reverb_;
    NativeStereoChorus chorus_;
    NordStageDspEngine nordDspEngine_;
    std::atomic<uint32_t> nordChannelMask_{0};
    int32_t reverbTailFrames_ = 0;
    int32_t chorusTailFrames_ = 0;

    // 32-byte aligned member DSP mix buffers (optimal for ARM64 NEON auto-vectorization)
    alignas(32) float dryBufL_[kMaxBlockFrames] = {0.0f};
    alignas(32) float dryBufR_[kMaxBlockFrames] = {0.0f};
    alignas(32) float revBufL_[kMaxBlockFrames] = {0.0f};
    alignas(32) float revBufR_[kMaxBlockFrames] = {0.0f};
    alignas(32) float choBufL_[kMaxBlockFrames] = {0.0f};
    alignas(32) float choBufR_[kMaxBlockFrames] = {0.0f};
    alignas(32) float nordBufL_[kMaxBlockFrames] = {0.0f};
    alignas(32) float nordBufR_[kMaxBlockFrames] = {0.0f};

    bool pushCommand(MidiCmdType type, int channel, int data1 = 0, int data2 = 0,
                     int data3 = 0, int data4 = 0, int data5 = 0, int data6 = 0);
    void drainCommands();
    void applyPendingParamUpdatesOnAudioThread();
    void publishChannelZonesLocked(int channel);
    void reapRetiredZoneTablesLocked();

    void handleNoteOn(int channel, int note, int velocity);
    void handleNoteOff(int channel, int note);
    void handleControlChange(int channel, int controller, int value);
    void handlePitchBend(int channel, int value);
    void handleProgramChange(int channel, int program);
    void handleAllNotesOff(int channel);
    void handleDrumKeyTuning(int note, int pitchCoarse, int pitchFine, int level, int pan, int reverb, int chorus);
    void handleApplyChannelSynthParams(int channel, const ChannelSynthParams& p);
    void handleResetEngine();

    Voice* findFreeVoice();
    void allocateVoiceForZone(int channel, int note, int velocity, const NativeZone* zone,
                              const SampleBuffer* sample, const DrumRRResult* drumRR = nullptr);
    void renderVoiceBlock(Voice& voice, float* __restrict dryL, float* __restrict dryR,
                          float* __restrict revL, float* __restrict revR,
                          float* __restrict choL, float* __restrict choR,
                          int32_t blockFrames, bool& anyRevSend, bool& anyChoSend);
};

} // namespace arranger

#endif // SYNTH_CORE_H
