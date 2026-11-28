#ifndef NORD_STAGE_DSP_ENGINE_H
#define NORD_STAGE_DSP_ENGINE_H

#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>
#include <unordered_map>
#include <mutex>
#include <atomic>
#include <algorithm>

namespace arranger {

// ============================================================================
// CLAVIA NORD STAGE 4 / WX STAGE-IV NATIVE C++17 DSP & 920-PARAMETER ENGINE
// Implementa fielmente a cadeia original de síntese e efeitos da Seção 9 e 10:
//   - Piano Section: KB Touch (Light/Med/Heavy), Timbre EQ (Soft/Mid/Bright/Dyno1/Dyno2),
//     Soft Release, String Resonance, Dynamic Compression (2:1 / 4:1), Unison
//   - Organ Section: 9 Drawbars (-3dB/step), B3/Vox/Farfisa/Pipe models,
//     B3 Harmonic Percussion (2nd/3rd, Fast/Slow, Soft/Normal),
//     Scanner Vibrato/Chorus (V1..C3 @ 6.8 Hz),
//     Dual-Rotor Inertial Leslie Rotary Speaker (Crossover 800 Hz, Horn & Drum Doppler)
//   - Synth Section: LP12 / LP24 / Ladder M (Moog 24dB) / LP+HP / BP / HP24,
//     Filter Drive (+6/+12/+18 dB tanh), Amp/Filter/Osc Envelopes, LFO, Vibrato, Unison
//   - Original 6-Stage Nord Insert FX Chain:
//     [1. MOD 1: RingMod / Tremolo / Auto-Pan / Wah / Auto-Wah 1 / Auto-Wah 2]
//     -> [2. MOD 2: Phaser 1 / Phaser 2 / Flanger / Vibe / Chorus 1 / Chorus 2 / Ensemble]
//     -> [3. AMP SIM / DRIVE / FAST VCA COMP: Tube / Twin / JC-120 / Small / Rotary]
//     -> [4. 3-BAND PARAMETRIC EQ: Bass 100Hz / Swept Mid 200..8000Hz Q=1.4 / Treble 4kHz]
//     -> [5. STEREO / PING-PONG / ANALOG TAPE DELAY + LP/HP/BP Feedback Filter]
//     -> [6. NORD 8-ALGORITHM REVERB: Booth / Room / Stage 1 / Stage 2 / Hall 1 / Hall 2 / Cathedral / Spring + Bright/Dark/Chorale]
//   - Real-Time Morph System (.morphWheel, .morphCtrlPedal, .morphAfterTouch)
// ============================================================================

class NordStageDspEngine {
public:
    static constexpr float kPi = 3.14159265358979323846f;
    static constexpr float kTwoPi = 6.28318530717958647692f;

    // Section 11 (BUG 4 FIX): OnePoleSmoother per sample (tau = 7.0 ms) + 4-point Cubic Hermite Delay Reader
    struct OnePoleSmoother {
        float current = 0.0f;
        float target = 0.0f;
        float coeff = 0.003f;

        void init(float val, float sr = 48000.0f, float ms = 12.0f) {
            current = target = val;
            float tau = (ms * 0.001f) * sr;
            coeff = (tau > 1.0f) ? (1.0f - std::exp(-1.0f / tau)) : 1.0f;
        }

        inline void setTarget(float t) { target = t; }
        inline float next() {
            current += (target - current) * coeff;
            return current;
        }
    };

    static inline float readDelayHermite(const float* buf, int bufSize, float readPos) {
        if (bufSize <= 4) return 0.0f;
        while (readPos < 0.0f) readPos += static_cast<float>(bufSize);
        while (readPos >= static_cast<float>(bufSize)) readPos -= static_cast<float>(bufSize);
        int i0 = static_cast<int>(readPos);
        float f = readPos - static_cast<float>(i0);
        int im1 = (i0 - 1 >= 0) ? (i0 - 1) : (bufSize - 1);
        int i1  = (i0 + 1 < bufSize) ? (i0 + 1) : 0;
        int i2  = (i0 + 2 < bufSize) ? (i0 + 2) : ((i0 + 2) - bufSize);
        float ym1 = buf[im1], y0 = buf[i0], y1 = buf[i1], y2 = buf[i2];
        float c1 = 0.5f * (y1 - ym1);
        float c2 = ym1 - 2.5f * y0 + 2.0f * y1 - 0.5f * y2;
        float c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1);
        return ((c3 * f + c2) * f + c1) * f + y0;
    }

    struct BiquadStereo {
        float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
        float a1 = 0.0f, a2 = 0.0f;
        float z1L = 0.0f, z2L = 0.0f;
        float z1R = 0.0f, z2R = 0.0f;

        void reset() {
            z1L = z2L = z1R = z2R = 0.0f;
        }

        void setBypass() {
            b0 = 1.0f; b1 = 0.0f; b2 = 0.0f; a1 = 0.0f; a2 = 0.0f;
        }

        void setPeakingEq(float sr, float freqHz, float q, float gainDb) {
            if (std::abs(gainDb) < 0.05f || sr <= 0.0f) {
                setBypass();
                return;
            }
            float f = std::clamp(freqHz, 20.0f, sr * 0.45f);
            float A = std::pow(10.0f, gainDb / 40.0f);
            float w0 = kTwoPi * f / sr;
            float alpha = std::sin(w0) / (2.0f * std::max(0.1f, q));
            float cosw = std::cos(w0);
            float a0 = 1.0f + alpha / A;
            b0 = (1.0f + alpha * A) / a0;
            b1 = (-2.0f * cosw) / a0;
            b2 = (1.0f - alpha * A) / a0;
            a1 = (-2.0f * cosw) / a0;
            a2 = (1.0f - alpha / A) / a0;
        }

        void setLowShelf(float sr, float freqHz, float gainDb) {
            if (std::abs(gainDb) < 0.05f || sr <= 0.0f) {
                setBypass();
                return;
            }
            float f = std::clamp(freqHz, 20.0f, sr * 0.45f);
            float A = std::pow(10.0f, gainDb / 40.0f);
            float w0 = kTwoPi * f / sr;
            float cosw = std::cos(w0);
            float sinw = std::sin(w0);
            float alpha = sinw * 0.5f * std::sqrt(2.0f);
            float twoSqrtAAlpha = 2.0f * std::sqrt(A) * alpha;
            float a0 = (A + 1.0f) + (A - 1.0f) * cosw + twoSqrtAAlpha;
            b0 = (A * ((A + 1.0f) - (A - 1.0f) * cosw + twoSqrtAAlpha)) / a0;
            b1 = (2.0f * A * ((A - 1.0f) - (A + 1.0f) * cosw)) / a0;
            b2 = (A * ((A + 1.0f) - (A - 1.0f) * cosw - twoSqrtAAlpha)) / a0;
            a1 = (-2.0f * ((A - 1.0f) + (A + 1.0f) * cosw)) / a0;
            a2 = ((A + 1.0f) + (A - 1.0f) * cosw - twoSqrtAAlpha) / a0;
        }

        void setHighShelf(float sr, float freqHz, float gainDb) {
            if (std::abs(gainDb) < 0.05f || sr <= 0.0f) {
                setBypass();
                return;
            }
            float f = std::clamp(freqHz, 20.0f, sr * 0.45f);
            float A = std::pow(10.0f, gainDb / 40.0f);
            float w0 = kTwoPi * f / sr;
            float cosw = std::cos(w0);
            float sinw = std::sin(w0);
            float alpha = sinw * 0.5f * std::sqrt(2.0f);
            float twoSqrtAAlpha = 2.0f * std::sqrt(A) * alpha;
            float a0 = (A + 1.0f) - (A - 1.0f) * cosw + twoSqrtAAlpha;
            b0 = (A * ((A + 1.0f) + (A - 1.0f) * cosw + twoSqrtAAlpha)) / a0;
            b1 = (-2.0f * A * ((A - 1.0f) + (A + 1.0f) * cosw)) / a0;
            b2 = (A * ((A + 1.0f) + (A - 1.0f) * cosw - twoSqrtAAlpha)) / a0;
            a1 = (2.0f * ((A - 1.0f) - (A + 1.0f) * cosw)) / a0;
            a2 = ((A + 1.0f) - (A - 1.0f) * cosw - twoSqrtAAlpha) / a0;
        }

        inline void process(float& L, float& R) {
            float outL = b0 * L + z1L;
            z1L = (b1 * L - a1 * outL) + z2L;
            z2L = (b2 * L - a2 * outL);
            if (std::abs(z1L) < 1e-18f) z1L = 0.0f;
            if (std::abs(z2L) < 1e-18f) z2L = 0.0f;

            float outR = b0 * R + z1R;
            z1R = (b1 * R - a1 * outR) + z2R;
            z2R = (b2 * R - a2 * outR);
            if (std::abs(z1R) < 1e-18f) z1R = 0.0f;
            if (std::abs(z2R) < 1e-18f) z2R = 0.0f;

            L = outL;
            R = outR;
        }
    };

    // Snapshot struct updated lock-free from the parameter map
    struct NordDspSnapshot {
        // Global / Common
        float masterLevel = 0.85f;
        float masterClockBpm = 120.0f;
        bool transposeEnable = false;
        int transposeSemis = 0;
        bool splitLowEnable = false;
        bool splitMidEnable = false;
        bool splitHighEnable = false;
        int splitPosLow = 48;
        int splitPosMid = 60;
        int splitPosHigh = 72;

        // Piano Section
        bool pianoEnable = true;
        int pianoKbdTouch = 1;      // 0=Light, 1=Medium, 2=Heavy
        bool pianoLayerDetune = false;
        bool pianoAEnable = true;
        float pianoALevel = 0.85f;
        int pianoAEq = 0;           // 0=Off, 1=Soft, 2=Mid, 3=Bright, 4=Dyno1, 5=Dyno2
        bool pianoASoftRelease = false;
        bool pianoAPedalNoise = true;
        bool pianoAStringRes = true;
        int pianoAUnison = 0;       // 0=Off, 1=1, 2=2, 3=3
        int pianoADynComp = 0;      // 0=Off, 1=Light, 2=Heavy
        int pianoAOctaveShift = 0;

        bool pianoBEnable = false;
        float pianoBLevel = 0.80f;
        int pianoBEq = 0;
        bool pianoBSoftRelease = false;
        int pianoBUnison = 0;
        int pianoBDynComp = 0;
        int pianoBOctaveShift = 0;

        // Synth Section
        bool synthEnable = true;
        bool synthAEnable = true;
        float synthALevel = 0.85f;
        int synthAFltType = 1;      // 0=LP12, 1=LP24, 2=Ladder M, 3=LP+HP, 4=BP, 5=HP24
        float synthAFltFreqNorm = 0.82f;
        float synthAFltRes = 0.10f;
        int synthAFltDrive = 0;     // 0=Off, 1=+6dB, 2=+12dB, 3=+18dB
        float synthAFltKbdTrk = 0.33f;
        float synthAFltEnvAmt = 0.0f;
        float synthAFltEnvAtk = 0.005f;
        float synthAFltEnvDcy = 0.65f;
        float synthAFltEnvRls = 0.35f;
        float synthAAmpEnvAtk = 0.003f;
        float synthAAmpEnvDcy = 1.40f;
        float synthAAmpEnvRls = 0.42f;
        float synthAAmpEnvVel = 0.80f;
        int synthAVibMode = 0;
        float synthAVibRate = 5.8f;
        float synthAVibAmt = 0.25f;
        int synthAUnison = 0;
        int synthAOctaveShift = 0;

        // Organ Section (9 Drawbars 0..8, B3 Percussion, Vibrato/Chorus, Leslie Rotary)
        bool organEnable = false;
        bool organAEnable = false;
        bool organBEnable = false;
        float organALevel = 0.85f;
        float organBLevel = 0.80f;
        int organModel = 0;         // 0=B3, 1=Vox, 2=Farfisa, 3=Pipe1, 4=Pipe2, 5=B3Bass
        float drawbarsA[9] = {8, 8, 8, 0, 0, 0, 0, 0, 8}; // 0..8 steps
        float drawbarsB[9] = {0, 0, 8, 8, 0, 0, 0, 0, 0};
        bool organVibEnable = false;
        int organVibMode = 3;       // 0=V1, 1=C1, 2=V2, 3=C2, 4=V3, 5=C3
        bool organPercEnable = true;
        bool organPercHarmThird = true; // false=2nd(4'), true=3rd(2 2/3')
        bool organPercDecayFast = true; // false=Slow(420ms), true=Fast(160ms)
        bool organPercLevelSoft = false; // false=Normal, true=Soft(-6dB)
        bool leslieEnable = false;
        int leslieSpeed = 1;        // 0=Stop, 1=Slow, 2=Fast
        float leslieDrive = 0.18f;  // 0..1

        // Active Insert FX (merged across active Nord layer / Piano A / Synth A / Organ)
        bool fx1Enable = false;
        int fx1Type = 0;            // 0=RingMod, 1=Tremolo, 2=AutoPan, 3=Wah, 4=AutoWah1, 5=AutoWah2
        float fx1Rate = 0.45f;      // 0..1
        float fx1Amt = 0.50f;       // 0..1

        bool fx2Enable = false;
        int fx2Type = 4;            // 0=Phaser1, 1=Phaser2, 2=Flanger, 3=Vibe, 4=Chorus1, 5=Chorus2, 6=Ensemble
        float fx2Rate = 0.35f;      // 0..1
        float fx2Amt = 0.45f;       // 0..1
        bool fx2Deep = false;

        bool ampEnable = false;
        int ampType = 0;            // 0=Tube, 1=Twin, 2=JC120, 3=Small, 4=Rotary
        float ampDrive = 0.20f;     // 0..1
        float cmpAmt = 0.0f;        // 0..1
        bool cmpFast = false;

        bool eqEnable = true;
        float eqBassDb = 0.0f;      // -15..+15 dB @ 100 Hz
        float eqMidDb = 0.0f;       // -15..+15 dB
        float eqMidFreqHz = 1200.0f;// 200..8000 Hz
        float eqTrebleDb = 0.0f;    // -15..+15 dB @ 4000 Hz

        bool dlyEnable = false;
        float dlyTimeSec = 0.36f;   // 0.02..1.50 s
        float dlyFeedback = 0.35f;  // 0..0.92
        float dlyMix = 0.28f;       // 0..1
        int dlyPingPong = 0;        // 0=Off, 1..3=PingPong width
        bool dlyAnalogMode = false;
        int dlyFilterType = 0;      // 0=Off, 1=LP, 2=HP, 3=BP

        bool rvbEnable = true;
        int rvbType = 3;            // 0=Booth, 1=Room, 2=Stage1, 3=Stage2, 4=Hall1, 5=Hall2, 6=Cathedral, 7=Spring
        float rvbAmt = 0.26f;       // 0..1
        int rvbColor = 0;           // 0=Normal, 1=Bright, 2=Dark
        bool rvbChorale = false;
    };

    NordStageDspEngine() {
        initDefaults();
    }

    void init(int sampleRate) {
        sampleRate_ = (sampleRate > 8000) ? sampleRate : 48000;
        sampleRateF_ = static_cast<float>(sampleRate_);

        // Delay buffers (up to 1.6s at sampleRate)
        maxDelayFrames_ = std::max(4096, static_cast<int>(sampleRate_ * 1.6f));
        dlyBufL_.assign(maxDelayFrames_, 0.0f);
        dlyBufR_.assign(maxDelayFrames_, 0.0f);
        dlyWriteIdx_ = 0;
        smoothDlySamples_ = 0.36f * sampleRateF_;

        // Mod2 Chorus / Flanger / Ensemble buffer (50 ms)
        modDelaySize_ = std::max(512, static_cast<int>(sampleRate_ * 0.055f));
        modBufL_.assign(modDelaySize_, 0.0f);
        modBufR_.assign(modDelaySize_, 0.0f);
        modWriteIdx_ = 0;

        // Leslie Doppler buffers (20 ms)
        leslieDelaySize_ = std::max(256, static_cast<int>(sampleRate_ * 0.025f));
        leslieHornBuf_.assign(leslieDelaySize_, 0.0f);
        leslieDrumBuf_.assign(leslieDelaySize_, 0.0f);
        leslieWriteIdx_ = 0;

        // 8-Comb / 4-Allpass Nord Reverb Tank + Pre-delay buffer (100 ms)
        rvbPredelaySize_ = std::max(512, static_cast<int>(sampleRate_ * 0.10f));
        rvbPredelayL_.assign(rvbPredelaySize_, 0.0f);
        rvbPredelayR_.assign(rvbPredelaySize_, 0.0f);
        rvbPredelayIdx_ = 0;

        static constexpr int kCombL[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        static constexpr int kCombR[8] = {1139, 1211, 1300, 1379, 1445, 1514, 1580, 1640};
        static constexpr int kApL[4]   = {556, 441, 341, 225};
        static constexpr int kApR[4]   = {579, 464, 364, 248};
        for (int i = 0; i < 8; ++i) {
            rvbCombL_[i].assign(std::max(64, (kCombL[i] * sampleRate_) / 44100), 0.0f);
            rvbCombR_[i].assign(std::max(64, (kCombR[i] * sampleRate_) / 44100), 0.0f);
            rvbCombIdxL_[i] = 0;
            rvbCombIdxR_[i] = 0;
            rvbCombStoreL_[i] = 0.0f;
            rvbCombStoreR_[i] = 0.0f;
        }
        for (int i = 0; i < 4; ++i) {
            rvbApL_[i].assign(std::max(32, (kApL[i] * sampleRate_) / 44100), 0.0f);
            rvbApR_[i].assign(std::max(32, (kApR[i] * sampleRate_) / 44100), 0.0f);
            rvbApIdxL_[i] = 0;
            rvbApIdxR_[i] = 0;
        }

        const NordDspSnapshot& s = activeSnapshot();
        smoothFx1Amt_.init(s.fx1Amt, sampleRateF_, 7.0f);
        smoothFx1Rate_.init(s.fx1Rate, sampleRateF_, 7.0f);
        smoothFx2Amt_.init(s.fx2Amt, sampleRateF_, 7.0f);
        smoothFx2Rate_.init(s.fx2Rate, sampleRateF_, 7.0f);
        smoothAmpDrive_.init(s.ampDrive, sampleRateF_, 7.0f);
        smoothDlyMix_.init(s.dlyMix, sampleRateF_, 7.0f);
        smoothDlyFeedback_.init(s.dlyFeedback, sampleRateF_, 7.0f);
        smoothRvbAmt_.init(s.rvbAmt, sampleRateF_, 7.0f);
        smoothMasterLevel_.init(s.masterLevel, sampleRateF_, 7.0f);

        rebuildFiltersOnAudioThread();
    }

    void clearState() {
        std::fill(dlyBufL_.begin(), dlyBufL_.end(), 0.0f);
        std::fill(dlyBufR_.begin(), dlyBufR_.end(), 0.0f);
        std::fill(modBufL_.begin(), modBufL_.end(), 0.0f);
        std::fill(modBufR_.begin(), modBufR_.end(), 0.0f);
        std::fill(leslieHornBuf_.begin(), leslieHornBuf_.end(), 0.0f);
        std::fill(leslieDrumBuf_.begin(), leslieDrumBuf_.end(), 0.0f);
        std::fill(rvbPredelayL_.begin(), rvbPredelayL_.end(), 0.0f);
        std::fill(rvbPredelayR_.begin(), rvbPredelayR_.end(), 0.0f);
        for (int i = 0; i < 8; ++i) {
            std::fill(rvbCombL_[i].begin(), rvbCombL_[i].end(), 0.0f);
            std::fill(rvbCombR_[i].begin(), rvbCombR_[i].end(), 0.0f);
            rvbCombStoreL_[i] = 0.0f;
            rvbCombStoreR_[i] = 0.0f;
        }
        for (int i = 0; i < 4; ++i) {
            std::fill(rvbApL_[i].begin(), rvbApL_[i].end(), 0.0f);
            std::fill(rvbApR_[i].begin(), rvbApR_[i].end(), 0.0f);
        }
        timbreEq1_.reset();
        timbreEq2_.reset();
        eqBass_.reset();
        eqMid_.reset();
        eqTreble_.reset();
        cabFilter1_.reset();
        cabFilter2_.reset();
        activeOrganNotesMask_[0] = 0;
        activeOrganNotesMask_[1] = 0;
    }

    void initDefaults() {
        std::lock_guard<std::mutex> lock(mutex_);
        params_.clear();

        // 1. Common / Global parameters
        params_["common.masterLevel"] = 0.85f;
        params_["common.masterClockRate"] = 120.0f;
        params_["common.transposeEnable"] = 0.0f;
        params_["common.transposeAmount"] = 0.0f;
        params_["common.splitLow"] = 0.0f;
        params_["common.splitMid"] = 0.0f;
        params_["common.splitHigh"] = 0.0f;
        params_["common.splitPosLow"] = 48.0f;
        params_["common.splitPosMid"] = 60.0f;
        params_["common.splitPosHigh"] = 72.0f;
        params_["common.splitWidthLow"] = 0.0f;
        params_["common.splitWidthMid"] = 0.0f;
        params_["common.splitWidthHigh"] = 0.0f;
        params_["common.layerScene"] = 0.0f;

        // 2. Piano Section (piano.*, pianoA.*, pianoB.*)
        params_["piano.enable"] = 1.0f;
        params_["piano.kbdTouch"] = 1.0f;
        params_["piano.layerDetune"] = 0.0f;
        params_["pianoA.enable"] = 1.0f;
        params_["pianoA.level"] = 0.85f;
        params_["pianoA.eq"] = 0.0f;          // 0=Off, 1=Soft, 2=Mid, 3=Bright, 4=Dyno1, 5=Dyno2
        params_["pianoA.softRelease"] = 0.0f;
        params_["pianoA.pedalNoise"] = 1.0f;
        params_["pianoA.acoustic"] = 1.0f;    // String Resonance
        params_["pianoA.unison"] = 0.0f;
        params_["pianoA.dynComp"] = 0.0f;
        params_["pianoA.octaveShift"] = 0.0f;
        params_["pianoB.enable"] = 0.0f;
        params_["pianoB.level"] = 0.80f;
        params_["pianoB.eq"] = 0.0f;
        params_["pianoB.softRelease"] = 0.0f;
        params_["pianoB.unison"] = 0.0f;
        params_["pianoB.dynComp"] = 0.0f;
        params_["pianoB.octaveShift"] = 0.0f;

        // 3. Organ Section (organ.*, organA/B.*, organA/BDrawbars.*, organA/BVibPerc.*)
        params_["organ.enable"] = 0.0f;
        params_["organ.effectsLeslieEnable"] = 0.0f;
        params_["organ.effectsLeslieSpeed"] = 1.0f; // 0=Stop, 1=Slow, 2=Fast
        params_["organ.effectsLeslieDrv"] = 0.18f;
        params_["organA.enable"] = 0.0f;
        params_["organA.level"] = 0.85f;
        params_["organA.model"] = 0.0f; // 0=B3, 1=Vox, 2=Farfisa, 3=Pipe1, 4=Pipe2, 5=B3Bass
        params_["organADrawbars.org_Preset_kDb1"] = 8.0f;
        params_["organADrawbars.org_Preset_kDb2"] = 8.0f;
        params_["organADrawbars.org_Preset_kDb3"] = 8.0f;
        params_["organADrawbars.org_Preset_kDb4"] = 0.0f;
        params_["organADrawbars.org_Preset_kDb5"] = 0.0f;
        params_["organADrawbars.org_Preset_kDb6"] = 0.0f;
        params_["organADrawbars.org_Preset_kDb7"] = 0.0f;
        params_["organADrawbars.org_Preset_kDb8"] = 0.0f;
        params_["organADrawbars.org_Preset_kDb9"] = 8.0f;
        params_["organAVibPerc.org_Preset_kVibEnable"] = 0.0f;
        params_["organAVibPerc.org_Preset_kVibMode"] = 3.0f; // C2
        params_["organAVibPerc.org_Preset_kB3PercEnable"] = 1.0f;
        params_["organAVibPerc.org_Preset_kB3PercHarmThird"] = 1.0f;
        params_["organAVibPerc.org_Preset_kB3PercDecayFast"] = 1.0f;
        params_["organAVibPerc.org_Preset_kB3PercLevelSoft"] = 0.0f;

        params_["organB.enable"] = 0.0f;
        params_["organB.level"] = 0.80f;
        params_["organBDrawbars.org_Preset_kDb1"] = 0.0f;
        params_["organBDrawbars.org_Preset_kDb2"] = 0.0f;
        params_["organBDrawbars.org_Preset_kDb3"] = 8.0f;
        params_["organBDrawbars.org_Preset_kDb4"] = 8.0f;
        params_["organBDrawbars.org_Preset_kDb5"] = 0.0f;
        params_["organBDrawbars.org_Preset_kDb6"] = 0.0f;
        params_["organBDrawbars.org_Preset_kDb7"] = 0.0f;
        params_["organBDrawbars.org_Preset_kDb8"] = 0.0f;
        params_["organBDrawbars.org_Preset_kDb9"] = 0.0f;

        // 4. Synth Section (synth.*, synthA/B/C.*, synthA/B/CSound.*)
        params_["synth.enable"] = 1.0f;
        const char* synthLayers[3] = {"synthA", "synthB", "synthC"};
        for (int i = 0; i < 3; ++i) {
            std::string L = synthLayers[i];
            std::string S = L + "Sound";
            params_[L + ".enable"] = (i == 0) ? 1.0f : 0.0f;
            params_[L + ".level"] = 0.85f;
            params_[L + ".octaveShift"] = 0.0f;
            params_[L + ".arpRun"] = 0.0f;
            params_[L + ".arpRateClkDiv"] = 0.5f;
            params_[L + ".arpMode"] = 0.0f;
            params_[L + ".arpRange"] = 1.0f;
            params_[S + ".oscType"] = 1.0f; // Sample
            params_[S + ".oscTuneCoarse"] = 0.0f;
            params_[S + ".oscTuneFine"] = 0.0f;
            params_[S + ".oscUnison"] = 0.0f;
            params_[S + ".fltType"] = 1.0f; // LP24
            params_[S + ".fltFreq"] = 1.0f;
            params_[S + ".fltRes"] = 0.0f;
            params_[S + ".fltDrive"] = 0.0f;
            params_[S + ".fltKbdTrk"] = 0.33f;
            params_[S + ".fltEnvAtk"] = 0.005f;
            params_[S + ".fltEnvDcy"] = 0.65f;
            params_[S + ".fltEnvRls"] = 0.35f;
            params_[S + ".fltEnvAmt"] = 0.0f;
            params_[S + ".fltEnvVel"] = 0.35f;
            params_[S + ".ampEnvAtk"] = 0.003f;
            params_[S + ".ampEnvDcy"] = 1.40f;
            params_[S + ".ampEnvRls"] = 0.42f;
            params_[S + ".ampEnvVel"] = 0.80f;
            params_[S + ".vibMode"] = 0.0f;
            params_[S + ".vibRate"] = 5.8f;
            params_[S + ".vibAmt"] = 0.25f;
            params_[S + ".lfoWave"] = 0.0f;
            params_[S + ".lfoRateClkDiv"] = 0.45f;
            params_[S + ".lfoDst"] = 0.0f;
            params_[S + ".lfoAmt"] = 0.0f;
            params_[S + ".glideRate"] = 0.0f;
            params_[S + ".voiceMode"] = 0.0f;
        }

        // 5. Original Nord Insert FX Sections (pianoAFx, pianoBFx, synthAFx, synthBFx, synthCFx, organFx)
        const char* fxModules[6] = {"pianoAFx", "pianoBFx", "synthAFx", "synthBFx", "synthCFx", "organFx"};
        for (int i = 0; i < 6; ++i) {
            std::string F = fxModules[i];
            params_[F + ".fx1Enable"] = 0.0f;
            params_[F + ".fx1Type"] = 1.0f; // Tremolo/AutoPan
            params_[F + ".fx1RateClkDiv"] = 0.45f;
            params_[F + ".fx1Amt"] = 0.45f;
            params_[F + ".fx1Feel"] = 0.0f;

            params_[F + ".fx2Enable"] = 0.0f;
            params_[F + ".fx2Type"] = 4.0f; // Chorus 1
            params_[F + ".fx2Rate"] = 0.35f;
            params_[F + ".fx2Amt"] = 0.45f;
            params_[F + ".fx2Deep"] = 0.0f;

            params_[F + ".ampEnable"] = 0.0f;
            params_[F + ".ampTypeNew"] = 0.0f; // Tube / Twin / JC-120 / Small / Rotary
            params_[F + ".ampDrive"] = 0.20f;
            params_[F + ".ampTone"] = 0.50f;
            params_[F + ".cmpAmt"] = 0.0f;
            params_[F + ".cmpFast"] = 0.0f;

            params_[F + ".ampBass"] = 0.0f;     // -15..+15 dB
            params_[F + ".ampMid"] = 0.0f;      // -15..+15 dB
            params_[F + ".ampMidFreq"] = 1200.0f; // 200..8000 Hz
            params_[F + ".ampTreble"] = 0.0f;   // -15..+15 dB

            params_[F + ".dlyEnable"] = 0.0f;
            params_[F + ".dlyRateClkDiv"] = 0.36f;
            params_[F + ".dlyFbkAmt"] = 0.35f;
            params_[F + ".dlyMix"] = 0.28f;
            params_[F + ".dlyFbkPingPong"] = 0.0f;
            params_[F + ".dlyMode"] = 0.0f;     // Analog mode
            params_[F + ".dlyFbkFilt"] = 0.0f;  // 0=Off, 1=LP, 2=HP, 3=BP

            params_[F + ".rvbEnable"] = 0.0f;
            params_[F + ".rvbType"] = 3.0f;     // 0=Booth, 1=Room, 2=Stage1, 3=Stage2, 4=Hall1, 5=Hall2, 6=Cathedral, 7=Spring
            params_[F + ".rvbAmt"] = 0.26f;
            params_[F + ".rvbColor"] = 0.0f;    // 0=Normal, 1=Bright, 2=Dark
            params_[F + ".rvbChorale"] = 0.0f;
        }

        rebuildSnapshotLocked();
    }

    // Maps legacy short IDs (from older NS4P XML or UI controls) to the canonical 920-parameter namespace
    static std::string canonicalizeParamId(const std::string& rawId) {
        if (rawId.find('.') != std::string::npos) return rawId;
        // Legacy aliases -> Official Nord Stage 4 920-parameter IDs
        if (rawId == "master_level") return "common.masterLevel";
        if (rawId == "p_on") return "pianoA.enable";
        if (rawId == "lb_p_on") return "pianoB.enable";
        if (rawId == "p_level") return "pianoA.level";
        if (rawId == "lb_p_level") return "pianoB.level";
        if (rawId == "p_timbre") return "pianoA.eq";
        if (rawId == "lb_p_timbre") return "pianoB.eq";
        if (rawId == "p_kbtouch") return "piano.kbdTouch";
        if (rawId == "p_softrel") return "pianoA.softRelease";
        if (rawId == "p_strres") return "pianoA.acoustic";
        if (rawId == "p_pednoise") return "pianoA.pedalNoise";
        if (rawId == "p_unison") return "pianoA.unison";
        if (rawId == "p_dyncomp") return "pianoA.dynComp";

        if (rawId == "s_on") return "synthA.enable";
        if (rawId == "lb_s_on") return "synthB.enable";
        if (rawId == "lc_s_on") return "synthC.enable";
        if (rawId == "s_level") return "synthA.level";
        if (rawId == "lb_s_level") return "synthB.level";
        if (rawId == "lc_s_level") return "synthC.level";
        if (rawId == "s_aa") return "synthASound.ampEnvAtk";
        if (rawId == "s_ad") return "synthASound.ampEnvDcy";
        if (rawId == "s_ar") return "synthASound.ampEnvRls";
        if (rawId == "s_avel") return "synthASound.ampEnvVel";
        if (rawId == "s_ftype") return "synthASound.fltType";
        if (rawId == "s_freq") return "synthASound.fltFreq";
        if (rawId == "s_res") return "synthASound.fltRes";
        if (rawId == "s_drive") return "synthASound.fltDrive";
        if (rawId == "s_kbtrk") return "synthASound.fltKbdTrk";
        if (rawId == "s_fa") return "synthASound.fltEnvAtk";
        if (rawId == "s_fd") return "synthASound.fltEnvDcy";
        if (rawId == "s_fr") return "synthASound.fltEnvRls";
        if (rawId == "s_fenv") return "synthASound.fltEnvAmt";
        if (rawId == "v_mode") return "synthASound.vibMode";
        if (rawId == "v_rate") return "synthASound.vibRate";
        if (rawId == "v_amt") return "synthASound.vibAmt";

        if (rawId == "x_m1on") return "pianoAFx.fx1Enable";
        if (rawId == "x_m1t") return "pianoAFx.fx1Type";
        if (rawId == "x_m1r") return "pianoAFx.fx1RateClkDiv";
        if (rawId == "x_m1a") return "pianoAFx.fx1Amt";
        if (rawId == "x_m2on") return "pianoAFx.fx2Enable";
        if (rawId == "x_m2t") return "pianoAFx.fx2Type";
        if (rawId == "x_m2r") return "pianoAFx.fx2Rate";
        if (rawId == "x_m2a") return "pianoAFx.fx2Amt";
        if (rawId == "x_ampon") return "pianoAFx.ampEnable";
        if (rawId == "x_ampt") return "pianoAFx.ampTypeNew";
        if (rawId == "x_drv") return "pianoAFx.ampDrive";
        if (rawId == "x_comp") return "pianoAFx.cmpAmt";
        if (rawId == "x_eqb") return "pianoAFx.ampBass";
        if (rawId == "x_eqm") return "pianoAFx.ampMid";
        if (rawId == "x_eqmf") return "pianoAFx.ampMidFreq";
        if (rawId == "x_eqt") return "pianoAFx.ampTreble";
        if (rawId == "x_dlyon") return "pianoAFx.dlyEnable";
        if (rawId == "x_dlyt") return "pianoAFx.dlyRateClkDiv";
        if (rawId == "x_dlyf") return "pianoAFx.dlyFbkAmt";
        if (rawId == "x_dlym") return "pianoAFx.dlyMix";
        if (rawId == "x_dlypp") return "pianoAFx.dlyFbkPingPong";
        if (rawId == "x_revon") return "pianoAFx.rvbEnable";
        if (rawId == "x_revt") return "pianoAFx.rvbType";
        if (rawId == "x_revm") return "pianoAFx.rvbAmt";
        if (rawId == "x_revc") return "pianoAFx.rvbColor";
        return rawId;
    }

    void setParam(const std::string& rawId, float value) {
        std::string id = canonicalizeParamId(rawId);
        std::lock_guard<std::mutex> lock(mutex_);
        params_[id] = value;
        if (id != rawId) {
            params_[rawId] = value;
        }
        // Mirror shared FX edits across active layers when edited from the unified FX rack
        mirrorSharedFxParamLocked(id, value);
        rebuildSnapshotLocked();
    }

    float getParam(const std::string& rawId) const {
        std::string id = canonicalizeParamId(rawId);
        std::lock_guard<std::mutex> lock(mutex_);
        auto it = params_.find(id);
        if (it != params_.end()) return it->second;
        auto itRaw = params_.find(rawId);
        return (itRaw != params_.end()) ? itRaw->second : 0.0f;
    }

    std::unordered_map<std::string, float> getAllParamsSnapshot() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return params_;
    }

    void setMorphControllers(float modWheel01, float ctrlPedal01, float aftertouch01) {
        modWheel_.store(std::clamp(modWheel01, 0.0f, 1.0f), std::memory_order_relaxed);
        ctrlPedal_.store(std::clamp(ctrlPedal01, 0.0f, 1.0f), std::memory_order_relaxed);
        aftertouch_.store(std::clamp(aftertouch01, 0.0f, 1.0f), std::memory_order_relaxed);
        std::lock_guard<std::mutex> lock(mutex_);
        rebuildSnapshotLocked();
    }

    const NordDspSnapshot& activeSnapshot() const {
        return snapshots_[activeSnapIdx_.load(std::memory_order_acquire)];
    }

    //Transforms incoming MIDI velocity using Piano KB Touch curve (Section 9.2.1)
    int transformVelocity(int velocity) const {
        const auto& s = activeSnapshot();
        float vNorm = std::clamp(static_cast<float>(velocity), 1.0f, 127.0f) / 127.0f;
        if (s.pianoKbdTouch == 0) {
            // Light: easier to reach ff
            vNorm = std::pow(vNorm, 0.65f);
        } else if (s.pianoKbdTouch == 2) {
            // Heavy: requires stronger strike
            vNorm = std::pow(vNorm, 1.45f);
        }
        return std::clamp(static_cast<int>(std::round(vNorm * 127.0f)), 1, 127);
    }

    // Track organ notes on audio thread for real-time 9-Drawbar B3/Vox/Farfisa additive tonewheel generator
    void noteOnOrgan(int note, int velocity) {
        if (note < 0 || note > 127) return;
        const bool anyNotesWereOn = (activeOrganNotesMask_[0] != 0 || activeOrganNotesMask_[1] != 0);
        if (note < 64) activeOrganNotesMask_[0] |= (1ULL << note);
        else activeOrganNotesMask_[1] |= (1ULL << (note - 64));
        organNoteVel_[note] = std::clamp(velocity, 1, 127) / 127.0f;
        // Single-trigger B3 percussion fires when transitioning from all-keys-up to first key down
        if (!anyNotesWereOn) {
            organPercEnv_ = 1.0f;
        }
    }

    void noteOffOrgan(int note) {
        if (note < 0 || note > 127) return;
        if (note < 64) activeOrganNotesMask_[0] &= ~(1ULL << note);
        else activeOrganNotesMask_[1] &= ~(1ULL << (note - 64));
    }

    void allNotesOffOrgan() {
        activeOrganNotesMask_[0] = 0;
        activeOrganNotesMask_[1] = 0;
        organPercEnv_ = 0.0f;
    }

    // Audio-thread block processor: processes `nordBufL` and `nordBufR` through the authentic Nord Stage 4 chain
    void processAudioBlock(float* __restrict nordBufL, float* __restrict nordBufR, int32_t numFrames, bool hasActiveSampleVoices) {
        if (numFrames <= 0) return;
        if (filtersDirty_.exchange(false, std::memory_order_acq_rel)) {
            rebuildFiltersOnAudioThread();
        }

        const NordDspSnapshot& s = activeSnapshot();

        // 1. Real-time Organ 9-Drawbar Tonewheel & B3 Percussion synthesis (if Organ A or Organ B is enabled)
        const bool organPlaying = (s.organEnable || s.organAEnable || s.organBEnable) &&
                                  (activeOrganNotesMask_[0] != 0 || activeOrganNotesMask_[1] != 0);
        if (organPlaying) {
            renderOrganTonewheels(nordBufL, nordBufR, numFrames, s);
        }

        const bool hasSignal = hasActiveSampleVoices || organPlaying || (fxTailFrames_ > 0);
        if (!hasSignal) {
            return;
        }
        if (hasActiveSampleVoices || organPlaying) {
            fxTailFrames_ = sampleRate_ * 4;
        } else if (fxTailFrames_ > 0) {
            fxTailFrames_ = std::max(0, fxTailFrames_ - numFrames);
        }

        // 2. Piano Pre-FX Timbre EQ (Soft, Mid, Bright, Dyno 1, Dyno 2) & Dynamic Compression
        if (s.pianoAEq > 0 || s.pianoBEq > 0) {
            for (int32_t f = 0; f < numFrames; ++f) {
                timbreEq1_.process(nordBufL[f], nordBufR[f]);
                timbreEq2_.process(nordBufL[f], nordBufR[f]);
            }
        }
        if (s.pianoADynComp > 0 || s.pianoBDynComp > 0) {
            const float ratio = (s.pianoADynComp == 2 || s.pianoBDynComp == 2) ? 0.25f : 0.50f;
            const float thresh = 0.35f;
            for (int32_t f = 0; f < numFrames; ++f) {
                float peak = std::max(std::abs(nordBufL[f]), std::abs(nordBufR[f]));
                float target = (peak > thresh) ? (thresh + (peak - thresh) * ratio) / std::max(0.001f, peak) : 1.0f;
                pianoCompGain_ = pianoCompGain_ * 0.992f + target * 0.008f;
                nordBufL[f] *= pianoCompGain_;
                nordBufR[f] *= pianoCompGain_;
            }
        }

        // 3. Stage 1 Insert FX: MOD 1 (Ring Mod / Tremolo / Auto-Pan / Wah / Auto-Wah 1 / Auto-Wah 2)
        if (s.fx1Enable && s.fx1Amt > 0.005f) {
            processMod1(nordBufL, nordBufR, numFrames, s);
        }

        // 4. Stage 2 Insert FX: MOD 2 (Phaser 1/2 / Flanger / Vibe / Chorus 1/2 / Ensemble)
        if (s.fx2Enable && s.fx2Amt > 0.005f) {
            processMod2(nordBufL, nordBufR, numFrames, s);
        }

        // 5. Stage 3 Insert FX: Fast VCA Compressor + Amp Sim / Tube Drive / Cabinet (Twin, JC-120, Small, Rotary)
        if (s.cmpAmt > 0.01f) {
            processCompressor(nordBufL, nordBufR, numFrames, s);
        }
        if (s.ampEnable) {
            processAmpAndCabinet(nordBufL, nordBufR, numFrames, s);
        }

        // 6. Organ Inertial Dual-Rotor Leslie Speaker (when organ.effectsLeslieEnable or ampType == 4 Rotary)
        if (s.leslieEnable || (s.ampEnable && s.ampType == 4)) {
            processLeslieRotary(nordBufL, nordBufR, numFrames, s);
        }

        // 7. Stage 4 Insert FX: 3-Band Parametric EQ (100Hz Low Shelf, 200..8000Hz Swept Mid Q=1.4, 4kHz High Shelf)
        if (s.eqEnable && (std::abs(s.eqBassDb) > 0.1f || std::abs(s.eqMidDb) > 0.1f || std::abs(s.eqTrebleDb) > 0.1f)) {
            for (int32_t f = 0; f < numFrames; ++f) {
                eqBass_.process(nordBufL[f], nordBufR[f]);
                eqMid_.process(nordBufL[f], nordBufR[f]);
                eqTreble_.process(nordBufL[f], nordBufR[f]);
            }
        }

        // 8. Stage 5 Insert FX: Stereo / Ping-Pong / Analog Tape Delay + Feedback Filter
        if (s.dlyEnable && s.dlyMix > 0.005f) {
            processDelay(nordBufL, nordBufR, numFrames, s);
        }

        // 9. Stage 6 Insert FX: Nord Stage 4 8-Algorithm Reverb (Booth, Room, Stage 1/2, Hall 1/2, Cathedral, Spring)
        if (s.rvbEnable && s.rvbAmt > 0.005f) {
            processNordReverb(nordBufL, nordBufR, numFrames, s);
        }

        // 10. Common Master Level (smoothed per sample with OnePoleSmoother tau = 7ms)
        smoothMasterLevel_.setTarget(std::clamp(s.masterLevel, 0.0f, 1.25f));
        for (int32_t f = 0; f < numFrames; ++f) {
            const float masterGain = smoothMasterLevel_.next();
            nordBufL[f] *= masterGain;
            nordBufR[f] *= masterGain;
        }
    }

private:
    mutable std::mutex mutex_;
    std::unordered_map<std::string, float> params_;
    NordDspSnapshot snapshots_[2];
    std::atomic<int> activeSnapIdx_{0};
    std::atomic<bool> filtersDirty_{true};

    std::atomic<float> modWheel_{0.0f};
    std::atomic<float> ctrlPedal_{0.0f};
    std::atomic<float> aftertouch_{0.0f};

    int sampleRate_ = 48000;
    float sampleRateF_ = 48000.0f;
    int32_t fxTailFrames_ = 0;

    // Piano Timbre EQ & Comp state
    BiquadStereo timbreEq1_;
    BiquadStereo timbreEq2_;
    float pianoCompGain_ = 1.0f;

    // 3-Band Parametric EQ & Amp Cabinet state
    BiquadStereo eqBass_;
    BiquadStereo eqMid_;
    BiquadStereo eqTreble_;
    BiquadStereo cabFilter1_;
    BiquadStereo cabFilter2_;

    // Mod 1 state
    float mod1Phase_ = 0.0f;
    float wahEnv_ = 0.0f;
    float wahLpL_ = 0.0f, wahBpL_ = 0.0f;
    float wahLpR_ = 0.0f, wahBpR_ = 0.0f;

    // Mod 2 state
    float mod2Phase_ = 0.0f;
    float mod2Phase2_ = 0.33f;
    float mod2Phase3_ = 0.66f;
    float phaserStageL_[6] = {0.0f};
    float phaserStageR_[6] = {0.0f};
    std::vector<float> modBufL_;
    std::vector<float> modBufR_;
    int modDelaySize_ = 2048;
    int modWriteIdx_ = 0;

    // Fast VCA Compressor state
    float vcaEnv_ = 0.0f;

    // Leslie Rotary Speaker state
    float leslieHornSpeedHz_ = 0.80f;
    float leslieDrumSpeedHz_ = 0.68f;
    float leslieHornPhase_ = 0.0f;
    float leslieDrumPhase_ = 0.0f;
    float leslieLpL_ = 0.0f;
    std::vector<float> leslieHornBuf_;
    std::vector<float> leslieDrumBuf_;
    int leslieDelaySize_ = 1024;
    int leslieWriteIdx_ = 0;

    // Organ Tonewheel Additive state
    uint64_t activeOrganNotesMask_[2] = {0, 0};
    float organNoteVel_[128] = {0.0f};
    float organPhase_[128] = {0.0f};
    float organPercEnv_ = 0.0f;
    float organScannerPhase_ = 0.0f;

    // Delay state
    int maxDelayFrames_ = 76800;
    std::vector<float> dlyBufL_;
    std::vector<float> dlyBufR_;
    int dlyWriteIdx_ = 0;
    float smoothDlySamples_ = 16000.0f;
    float dlyWowPhase_ = 0.0f;
    float dlyFiltLpL_ = 0.0f, dlyFiltBpL_ = 0.0f;
    float dlyFiltLpR_ = 0.0f, dlyFiltBpR_ = 0.0f;

    // Nord 8-Algorithm Reverb state
    int rvbPredelaySize_ = 4800;
    std::vector<float> rvbPredelayL_;
    std::vector<float> rvbPredelayR_;
    int rvbPredelayIdx_ = 0;
    std::vector<float> rvbCombL_[8];
    std::vector<float> rvbCombR_[8];
    int rvbCombIdxL_[8] = {0};
    int rvbCombIdxR_[8] = {0};
    float rvbCombStoreL_[8] = {0.0f};
    float rvbCombStoreR_[8] = {0.0f};
    std::vector<float> rvbApL_[4];
    std::vector<float> rvbApR_[4];
    int rvbApIdxL_[4] = {0};
    int rvbApIdxR_[4] = {0};
    float rvbChoralePhase_ = 0.0f;

    // One-Pole Per-Sample Smoothers (tau = 7.0 ms) to eliminate zipper noise / clicks on ModWheel CC 1
    OnePoleSmoother smoothFx1Amt_;
    OnePoleSmoother smoothFx1Rate_;
    OnePoleSmoother smoothFx2Amt_;
    OnePoleSmoother smoothFx2Rate_;
    OnePoleSmoother smoothAmpDrive_;
    OnePoleSmoother smoothDlyMix_;
    OnePoleSmoother smoothDlyFeedback_;
    OnePoleSmoother smoothRvbAmt_;
    OnePoleSmoother smoothMasterLevel_;

    float readMorphedLocked(const std::string& key, float defVal, float minVal, float maxVal) const {
        float base = defVal;
        auto it = params_.find(key);
        if (it != params_.end()) base = it->second;

        float mw = modWheel_.load(std::memory_order_relaxed);
        float cp = ctrlPedal_.load(std::memory_order_relaxed);
        float at = aftertouch_.load(std::memory_order_relaxed);

        if (mw > 0.001f) {
            auto itW = params_.find(key + ".morphWheel");
            if (itW != params_.end()) base += mw * itW->second;
        }
        if (cp > 0.001f) {
            auto itP = params_.find(key + ".morphCtrlPedal");
            if (itP != params_.end()) base += cp * itP->second;
        }
        if (at > 0.001f) {
            auto itA = params_.find(key + ".morphAfterTouch");
            if (itA != params_.end()) base += at * itA->second;
        }
        return std::clamp(base, minVal, maxVal);
    }

    void mirrorSharedFxParamLocked(const std::string& id, float value) {
        size_t dot = id.find('.');
        if (dot == std::string::npos) return;
        std::string prefix = id.substr(0, dot);
        std::string suffix = id.substr(dot);
        if (prefix == "pianoAFx" || prefix == "synthAFx" || prefix == "organFx") {
            params_["pianoAFx" + suffix] = value;
            params_["synthAFx" + suffix] = value;
            params_["organFx" + suffix] = value;
        }

        // Bidirectional sync between Section 10 official 920-parameter IDs and UI panel keys
        auto syncPair = [&](const char* a, const char* b) {
            if (id == a) params_[b] = value;
            else if (id == b) params_[a] = value;
        };
        auto syncMorphedPair = [&](const std::string& a, const std::string& b) {
            syncPair(a.c_str(), b.c_str());
            syncPair((a + ".morphWheel").c_str(), (b + ".morphWheel").c_str());
            syncPair((a + ".morphCtrlPedal").c_str(), (b + ".morphCtrlPedal").c_str());
            syncPair((a + ".morphAfterTouch").c_str(), (b + ".morphAfterTouch").c_str());
        };

        syncPair("common.transposeValue", "common.transposeAmount");
        syncPair("common.splitEnabledLow", "common.splitLow");
        syncPair("common.splitEnabledMid", "common.splitMid");
        syncPair("common.splitEnabledHigh", "common.splitHigh");
        syncPair("common.sectionEnablePno", "piano.enable");
        syncPair("common.sectionEnableSyn", "synth.enable");
        syncPair("common.sectionEnableOrg", "organ.enable");
        syncPair("pianoA.kbdTouch", "piano.kbdTouch");
        syncMorphedPair("piano.layerLevelPnoA", "pianoA.level");
        syncMorphedPair("piano.layerLevelPnoB", "pianoB.level");
        syncMorphedPair("synth.layerLevelSynA", "synthA.level");
        syncMorphedPair("synth.layerLevelSynB", "synthB.level");
        syncMorphedPair("synth.layerLevelSynC", "synthC.level");
        syncMorphedPair("organ.layerLevelOrgA", "organA.level");
        syncMorphedPair("organ.layerLevelOrgB", "organB.level");
        syncPair("synthA.oscUnison", "synthASound.oscUnison");
        syncPair("synthB.oscUnison", "synthBSound.oscUnison");
        syncPair("synthC.oscUnison", "synthCSound.oscUnison");
        syncPair("synthA.vibMode", "synthASound.vibMode");
        syncPair("synthB.vibMode", "synthBSound.vibMode");
        syncPair("synthC.vibMode", "synthCSound.vibMode");
        syncPair("synthA.glideRate", "synthASound.glideRate");
        syncPair("synthB.glideRate", "synthBSound.glideRate");
        syncPair("synthC.glideRate", "synthCSound.glideRate");
        syncPair("synthA.voiceMode", "synthASound.voiceMode");
        syncPair("synthB.voiceMode", "synthBSound.voiceMode");
        syncPair("synthC.voiceMode", "synthCSound.voiceMode");
        syncPair("organ.vibratoTypeB3", "organAVibPerc.org_Preset_kVibMode");
        syncPair("organAVibPerc.org_Preset_kVibratoEnable", "organAVibPerc.org_Preset_kVibEnable");
        syncPair("organAVibPerc.org_Preset_kB3PercHarmonic", "organAVibPerc.org_Preset_kB3PercHarmThird");
        syncPair("organAVibPerc.org_Preset_kB3PercSpeed", "organAVibPerc.org_Preset_kB3PercDecayFast");
        syncPair("organAVibPerc.org_Preset_kB3PercLevel", "organAVibPerc.org_Preset_kB3PercLevelSoft");
    }

    void rebuildSnapshotLocked() {
        const int nextIdx = 1 - activeSnapIdx_.load(std::memory_order_relaxed);
        NordDspSnapshot& s = snapshots_[nextIdx];

        s.masterLevel = readMorphedLocked("common.masterLevel", 0.85f, 0.0f, 1.25f);
        s.masterClockBpm = readMorphedLocked("common.masterClockRate", 120.0f, 30.0f, 240.0f);
        s.transposeEnable = readMorphedLocked("common.transposeEnable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.transposeSemis = static_cast<int>(std::round(readMorphedLocked("common.transposeAmount", 0.0f, -6.0f, 6.0f)));
        s.splitLowEnable = readMorphedLocked("common.splitLow", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.splitMidEnable = readMorphedLocked("common.splitMid", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.splitHighEnable = readMorphedLocked("common.splitHigh", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.splitPosLow = static_cast<int>(std::round(readMorphedLocked("common.splitPosLow", 48.0f, 21.0f, 108.0f)));
        s.splitPosMid = static_cast<int>(std::round(readMorphedLocked("common.splitPosMid", 60.0f, 21.0f, 108.0f)));
        s.splitPosHigh = static_cast<int>(std::round(readMorphedLocked("common.splitPosHigh", 72.0f, 21.0f, 108.0f)));

        // Piano
        s.pianoEnable = readMorphedLocked("piano.enable", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoKbdTouch = static_cast<int>(std::round(readMorphedLocked("piano.kbdTouch", 1.0f, 0.0f, 2.0f)));
        s.pianoLayerDetune = readMorphedLocked("piano.layerDetune", 0.0f, 0.0f, 3.0f) >= 0.5f;
        s.pianoAEnable = readMorphedLocked("pianoA.enable", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoALevel = readMorphedLocked("pianoA.level", 0.85f, 0.0f, 1.0f);
        s.pianoAEq = static_cast<int>(std::round(readMorphedLocked("pianoA.eq", 0.0f, 0.0f, 5.0f)));
        s.pianoASoftRelease = readMorphedLocked("pianoA.softRelease", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoAPedalNoise = readMorphedLocked("pianoA.pedalNoise", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoAStringRes = readMorphedLocked("pianoA.acoustic", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoAUnison = static_cast<int>(std::round(readMorphedLocked("pianoA.unison", 0.0f, 0.0f, 3.0f)));
        s.pianoADynComp = static_cast<int>(std::round(readMorphedLocked("pianoA.dynComp", 0.0f, 0.0f, 2.0f)));
        s.pianoAOctaveShift = static_cast<int>(std::round(readMorphedLocked("pianoA.octaveShift", 0.0f, -2.0f, 2.0f)));

        s.pianoBEnable = readMorphedLocked("pianoB.enable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoBLevel = readMorphedLocked("pianoB.level", 0.80f, 0.0f, 1.0f);
        s.pianoBEq = static_cast<int>(std::round(readMorphedLocked("pianoB.eq", 0.0f, 0.0f, 5.0f)));
        s.pianoBSoftRelease = readMorphedLocked("pianoB.softRelease", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.pianoBUnison = static_cast<int>(std::round(readMorphedLocked("pianoB.unison", 0.0f, 0.0f, 3.0f)));
        s.pianoBDynComp = static_cast<int>(std::round(readMorphedLocked("pianoB.dynComp", 0.0f, 0.0f, 2.0f)));
        s.pianoBOctaveShift = static_cast<int>(std::round(readMorphedLocked("pianoB.octaveShift", 0.0f, -2.0f, 2.0f)));

        // Synth
        s.synthEnable = readMorphedLocked("synth.enable", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.synthAEnable = readMorphedLocked("synthA.enable", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.synthALevel = readMorphedLocked("synthA.level", 0.85f, 0.0f, 1.0f);
        s.synthAFltType = static_cast<int>(std::round(readMorphedLocked("synthASound.fltType", 1.0f, 0.0f, 5.0f)));
        s.synthAFltFreqNorm = readMorphedLocked("synthASound.fltFreq", 1.0f, 0.0f, 1.0f);
        s.synthAFltRes = readMorphedLocked("synthASound.fltRes", 0.0f, 0.0f, 1.0f);
        s.synthAFltDrive = static_cast<int>(std::round(readMorphedLocked("synthASound.fltDrive", 0.0f, 0.0f, 3.0f)));
        s.synthAFltKbdTrk = readMorphedLocked("synthASound.fltKbdTrk", 0.33f, 0.0f, 1.0f);
        s.synthAFltEnvAmt = readMorphedLocked("synthASound.fltEnvAmt", 0.0f, -1.0f, 1.0f);
        s.synthAFltEnvAtk = readMorphedLocked("synthASound.fltEnvAtk", 0.005f, 0.0005f, 10.0f);
        s.synthAFltEnvDcy = readMorphedLocked("synthASound.fltEnvDcy", 0.65f, 0.005f, 15.0f);
        s.synthAFltEnvRls = readMorphedLocked("synthASound.fltEnvRls", 0.35f, 0.005f, 15.0f);
        s.synthAAmpEnvAtk = readMorphedLocked("synthASound.ampEnvAtk", 0.003f, 0.0005f, 10.0f);
        s.synthAAmpEnvDcy = readMorphedLocked("synthASound.ampEnvDcy", 1.40f, 0.005f, 15.0f);
        s.synthAAmpEnvRls = readMorphedLocked("synthASound.ampEnvRls", 0.42f, 0.005f, 15.0f);
        s.synthAAmpEnvVel = readMorphedLocked("synthASound.ampEnvVel", 0.80f, 0.0f, 1.5f);
        s.synthAVibMode = static_cast<int>(std::round(readMorphedLocked("synthASound.vibMode", 0.0f, 0.0f, 5.0f)));
        s.synthAVibRate = readMorphedLocked("synthASound.vibRate", 5.8f, 0.5f, 14.0f);
        s.synthAVibAmt = readMorphedLocked("synthASound.vibAmt", 0.25f, 0.0f, 1.0f);
        s.synthAUnison = static_cast<int>(std::round(readMorphedLocked("synthASound.oscUnison", 0.0f, 0.0f, 3.0f)));
        s.synthAOctaveShift = static_cast<int>(std::round(readMorphedLocked("synthA.octaveShift", 0.0f, -2.0f, 2.0f)));

        // Organ
        s.organEnable = readMorphedLocked("organ.enable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.organAEnable = readMorphedLocked("organA.enable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.organBEnable = readMorphedLocked("organB.enable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.organALevel = readMorphedLocked("organA.level", 0.85f, 0.0f, 1.0f);
        s.organBLevel = readMorphedLocked("organB.level", 0.80f, 0.0f, 1.0f);
        s.organModel = static_cast<int>(std::round(readMorphedLocked("organA.model", 0.0f, 0.0f, 5.0f)));
        for (int d = 0; d < 9; ++d) {
            std::string kA = "organADrawbars.org_Preset_kDb" + std::to_string(d + 1);
            std::string kB = "organBDrawbars.org_Preset_kDb" + std::to_string(d + 1);
            s.drawbarsA[d] = readMorphedLocked(kA, (d < 3 || d == 8) ? 8.0f : 0.0f, 0.0f, 8.0f);
            s.drawbarsB[d] = readMorphedLocked(kB, (d == 2 || d == 3) ? 8.0f : 0.0f, 0.0f, 8.0f);
        }
        s.organVibEnable = readMorphedLocked("organAVibPerc.org_Preset_kVibEnable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.organVibMode = static_cast<int>(std::round(readMorphedLocked("organAVibPerc.org_Preset_kVibMode", 3.0f, 0.0f, 5.0f)));
        s.organPercEnable = readMorphedLocked("organAVibPerc.org_Preset_kB3PercEnable", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.organPercHarmThird = readMorphedLocked("organAVibPerc.org_Preset_kB3PercHarmThird", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.organPercDecayFast = readMorphedLocked("organAVibPerc.org_Preset_kB3PercDecayFast", 1.0f, 0.0f, 1.0f) >= 0.5f;
        s.organPercLevelSoft = readMorphedLocked("organAVibPerc.org_Preset_kB3PercLevelSoft", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.leslieEnable = readMorphedLocked("organ.effectsLeslieEnable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.leslieSpeed = static_cast<int>(std::round(readMorphedLocked("organ.effectsLeslieSpeed", 1.0f, 0.0f, 2.0f)));
        s.leslieDrive = readMorphedLocked("organ.effectsLeslieDrv", 0.18f, 0.0f, 1.0f);

        // Insert FX (reads from pianoAFx.* by default, synchronized with synthAFx/organFx)
        s.fx1Enable = readMorphedLocked("pianoAFx.fx1Enable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.fx1Type = static_cast<int>(std::round(readMorphedLocked("pianoAFx.fx1Type", 1.0f, 0.0f, 5.0f)));
        s.fx1Rate = readMorphedLocked("pianoAFx.fx1RateClkDiv", 0.45f, 0.0f, 1.0f);
        s.fx1Amt = readMorphedLocked("pianoAFx.fx1Amt", 0.45f, 0.0f, 1.0f);

        s.fx2Enable = readMorphedLocked("pianoAFx.fx2Enable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.fx2Type = static_cast<int>(std::round(readMorphedLocked("pianoAFx.fx2Type", 4.0f, 0.0f, 6.0f)));
        s.fx2Rate = readMorphedLocked("pianoAFx.fx2Rate", 0.35f, 0.0f, 1.0f);
        s.fx2Amt = readMorphedLocked("pianoAFx.fx2Amt", 0.45f, 0.0f, 1.0f);
        s.fx2Deep = readMorphedLocked("pianoAFx.fx2Deep", 0.0f, 0.0f, 1.0f) >= 0.5f;

        s.ampEnable = readMorphedLocked("pianoAFx.ampEnable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.ampType = static_cast<int>(std::round(readMorphedLocked("pianoAFx.ampTypeNew", 0.0f, 0.0f, 4.0f)));
        s.ampDrive = readMorphedLocked("pianoAFx.ampDrive", 0.20f, 0.0f, 1.0f);
        s.cmpAmt = readMorphedLocked("pianoAFx.cmpAmt", 0.0f, 0.0f, 1.0f);
        s.cmpFast = readMorphedLocked("pianoAFx.cmpFast", 0.0f, 0.0f, 1.0f) >= 0.5f;

        s.eqBassDb = readMorphedLocked("pianoAFx.ampBass", 0.0f, -15.0f, 15.0f);
        s.eqMidDb = readMorphedLocked("pianoAFx.ampMid", 0.0f, -15.0f, 15.0f);
        float rawMidFreq = readMorphedLocked("pianoAFx.ampMidFreq", 1200.0f, 0.0f, 8000.0f);
        if (rawMidFreq <= 1.0f) {
            // Convert normalized 0..1 into 200..8000 Hz exponential sweep
            rawMidFreq = 200.0f * std::pow(40.0f, rawMidFreq);
        }
        s.eqMidFreqHz = std::clamp(rawMidFreq, 200.0f, 8000.0f);
        s.eqTrebleDb = readMorphedLocked("pianoAFx.ampTreble", 0.0f, -15.0f, 15.0f);

        s.dlyEnable = readMorphedLocked("pianoAFx.dlyEnable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        float rawDly = readMorphedLocked("pianoAFx.dlyRateClkDiv", 0.36f, 0.02f, 1.50f);
        s.dlyTimeSec = std::clamp(rawDly, 0.02f, 1.50f);
        s.dlyFeedback = readMorphedLocked("pianoAFx.dlyFbkAmt", 0.35f, 0.0f, 0.92f);
        s.dlyMix = readMorphedLocked("pianoAFx.dlyMix", 0.28f, 0.0f, 1.0f);
        s.dlyPingPong = static_cast<int>(std::round(readMorphedLocked("pianoAFx.dlyFbkPingPong", 0.0f, 0.0f, 3.0f)));
        s.dlyAnalogMode = readMorphedLocked("pianoAFx.dlyMode", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.dlyFilterType = static_cast<int>(std::round(readMorphedLocked("pianoAFx.dlyFbkFilt", 0.0f, 0.0f, 3.0f)));

        s.rvbEnable = readMorphedLocked("pianoAFx.rvbEnable", 0.0f, 0.0f, 1.0f) >= 0.5f;
        s.rvbType = static_cast<int>(std::round(readMorphedLocked("pianoAFx.rvbType", 3.0f, 0.0f, 7.0f)));
        s.rvbAmt = readMorphedLocked("pianoAFx.rvbAmt", 0.26f, 0.0f, 1.0f);
        s.rvbColor = static_cast<int>(std::round(readMorphedLocked("pianoAFx.rvbColor", 0.0f, 0.0f, 2.0f)));
        s.rvbChorale = readMorphedLocked("pianoAFx.rvbChorale", 0.0f, 0.0f, 1.0f) >= 0.5f;

        activeSnapIdx_.store(nextIdx, std::memory_order_release);
        filtersDirty_.store(true, std::memory_order_release);
    }

    void rebuildFiltersOnAudioThread() {
        const NordDspSnapshot& s = activeSnapshot();
        const int eqMode = (s.pianoAEq > 0) ? s.pianoAEq : s.pianoBEq;

        // Section 9.2.2: Piano Timbre EQ curves
        timbreEq1_.setBypass();
        timbreEq2_.setBypass();
        switch (eqMode) {
            case 1: // Soft (-4.5 dB high shelf @ 3.2 kHz)
                timbreEq1_.setHighShelf(sampleRateF_, 3200.0f, -4.5f);
                break;
            case 2: // Mid (+3.5 dB bell @ 1.2 kHz, Q=0.9)
                timbreEq1_.setPeakingEq(sampleRateF_, 1200.0f, 0.9f, 3.5f);
                break;
            case 3: // Bright (+4.8 dB high shelf @ 2.8 kHz)
                timbreEq1_.setHighShelf(sampleRateF_, 2800.0f, 4.8f);
                break;
            case 4: // Dyno 1 (+8 dB bell @ 1.8 kHz + +6 dB high shelf @ 5.8 kHz)
                timbreEq1_.setPeakingEq(sampleRateF_, 1800.0f, 1.2f, 8.0f);
                timbreEq2_.setHighShelf(sampleRateF_, 5800.0f, 6.0f);
                break;
            case 5: // Dyno 2 (+10 dB bell @ 2.4 kHz + -3.5 dB cut @ 400 Hz)
                timbreEq1_.setPeakingEq(sampleRateF_, 2400.0f, 1.35f, 10.0f);
                timbreEq2_.setPeakingEq(sampleRateF_, 400.0f, 1.0f, -3.5f);
                break;
            default:
                break;
        }

        // Section 9.5.4: 3-Band Parametric EQ (100Hz Low Shelf, 200..8000Hz Swept Mid Q=1.4, 4kHz High Shelf)
        eqBass_.setLowShelf(sampleRateF_, 100.0f, s.eqBassDb);
        eqMid_.setPeakingEq(sampleRateF_, s.eqMidFreqHz, 1.4f, s.eqMidDb);
        eqTreble_.setHighShelf(sampleRateF_, 4000.0f, s.eqTrebleDb);

        // Section 9.5.3: Amp Sim Cabinet Filters (Twin, JC-120, Small)
        cabFilter1_.setBypass();
        cabFilter2_.setBypass();
        if (s.ampType == 1) { // Fender Twin
            cabFilter1_.setLowShelf(sampleRateF_, 110.0f, 3.5f);
            cabFilter2_.setPeakingEq(sampleRateF_, 2600.0f, 1.1f, 4.0f);
        } else if (s.ampType == 2) { // Roland JC-120
            cabFilter1_.setPeakingEq(sampleRateF_, 650.0f, 1.0f, -2.0f);
            cabFilter2_.setHighShelf(sampleRateF_, 3400.0f, 4.5f);
        } else if (s.ampType == 3) { // Small Vintage Combo
            cabFilter1_.setLowShelf(sampleRateF_, 240.0f, -8.0f);
            cabFilter2_.setPeakingEq(sampleRateF_, 1150.0f, 1.4f, 5.5f);
        }
    }

    // Section 9.3: 9-Drawbar Organ Tonewheel & B3 Percussion Synthesizer
    void renderOrganTonewheels(float* __restrict outL, float* __restrict outR, int32_t numFrames, const NordDspSnapshot& s) {
        static constexpr float kDrawbarGainTable[9] = {
            0.0f, 0.088f, 0.125f, 0.177f, 0.250f, 0.354f, 0.500f, 0.707f, 1.000f
        };
        static constexpr float kHarmonicRatios[9] = {
            0.5f,          // 16'
            1.5f,          // 5 1/3'
            1.0f,          // 8'
            2.0f,          // 4'
            3.0f,          // 2 2/3'
            4.0f,          // 2'
            5.0f,          // 1 3/5'
            6.0f,          // 1 1/3'
            8.0f           // 1'
        };

        float dbGains[9];
        const float* srcDb = s.organAEnable ? s.drawbarsA : s.drawbarsB;
        for (int d = 0; d < 9; ++d) {
            int step = std::clamp(static_cast<int>(std::round(srcDb[d])), 0, 8);
            dbGains[d] = kDrawbarGainTable[step];
        }
        // B3 Percussion steals the 9th drawbar (1') when enabled
        if (s.organModel == 0 && s.organPercEnable) {
            dbGains[8] = 0.0f;
        }

        const float percDecayTime = s.organPercDecayFast ? 0.160f : 0.420f;
        const float percDecayCoeff = std::exp(-1.0f / (percDecayTime * sampleRateF_));
        const float percHarmonic = s.organPercHarmThird ? 3.0f : 2.0f;
        const float percBaseGain = s.organPercEnable ? (s.organPercLevelSoft ? 0.22f : 0.44f) : 0.0f;
        const float orgLevel = (s.organAEnable ? s.organALevel : s.organBLevel) * 0.16f;
        const float scannerDelta = 6.8f / sampleRateF_;

        for (int32_t f = 0; f < numFrames; ++f) {
            float frameSum = 0.0f;

            // Scanner Vibrato/Chorus (V1..C3 @ 6.8 Hz)
            organScannerPhase_ += scannerDelta;
            if (organScannerPhase_ >= 1.0f) organScannerPhase_ -= 1.0f;
            float vibPitchRatio = 1.0f;
            if (s.organVibEnable) {
                float depth = (s.organVibMode >= 4) ? 0.0085f : ((s.organVibMode >= 2) ? 0.0052f : 0.0028f);
                vibPitchRatio = 1.0f + std::sin(organScannerPhase_ * kTwoPi) * depth;
            }

            for (int bank = 0; bank < 2; ++bank) {
                uint64_t mask = activeOrganNotesMask_[bank];
                while (mask != 0) {
                    int bit = __builtin_ctzll(mask);
                    int note = bank * 64 + bit;
                    mask &= (mask - 1);

                    float baseFreq = 440.0f * std::pow(2.0f, (note - 69) / 12.0f) * vibPitchRatio;
                    float ph = organPhase_[note];
                    float phDelta = baseFreq / sampleRateF_;
                    ph += phDelta;
                    if (ph >= 1.0f) ph -= 1.0f;
                    organPhase_[note] = ph;

                    float noteSig = 0.0f;
                    const float baseAngle = ph * kTwoPi;
                    for (int d = 0; d < 9; ++d) {
                        if (dbGains[d] > 0.001f) {
                            float hFreq = baseFreq * kHarmonicRatios[d];
                            if (hFreq < sampleRateF_ * 0.45f) {
                                float wave = std::sin(baseAngle * kHarmonicRatios[d]);
                                // Vox/Farfisa add transistor odd-harmonic brightness
                                if (s.organModel == 1 || s.organModel == 2) {
                                    wave = 0.7f * wave + 0.3f * std::tanh(wave * 2.4f);
                                }
                                noteSig += wave * dbGains[d];
                            }
                        }
                    }

                    if (percBaseGain > 0.001f && organPercEnv_ > 0.001f) {
                        noteSig += std::sin(baseAngle * percHarmonic) * (percBaseGain * organPercEnv_);
                    }
                    frameSum += noteSig * organNoteVel_[note];
                }
            }

            if (organPercEnv_ > 0.0001f) {
                organPercEnv_ *= percDecayCoeff;
            }

            float sig = frameSum * orgLevel;
            outL[f] += sig;
            outR[f] += sig;
        }
    }

    // Section 9.5.1: MOD 1 (0=Ring Mod, 1=Tremolo, 2=Auto-Pan, 3=Wah-Wah, 4=Auto-Wah 1, 5=Auto-Wah 2)
    void processMod1(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        smoothFx1Rate_.setTarget(s.fx1Rate);
        smoothFx1Amt_.setTarget(s.fx1Amt);

        for (int32_t f = 0; f < numFrames; ++f) {
            const float fx1Rate = smoothFx1Rate_.next();
            const float amt = smoothFx1Amt_.next();
            const float rateHz = 0.25f + fx1Rate * 14.0f;
            const float phaseInc = rateHz / sampleRateF_;

            mod1Phase_ += phaseInc;
            if (mod1Phase_ >= 1.0f) mod1Phase_ -= 1.0f;
            const float lfo = std::sin(mod1Phase_ * kTwoPi); // -1..+1
            const float lfo01 = 0.5f * (lfo + 1.0f);         // 0..1

            switch (s.fx1Type) {
                case 0: { // Ring Modulator
                    float carrierHz = 40.0f * std::pow(35.0f, fx1Rate);
                    float cInc = carrierHz / sampleRateF_;
                    mod1Phase_ += cInc;
                    if (mod1Phase_ >= 1.0f) mod1Phase_ -= 1.0f;
                    float carrier = std::sin(mod1Phase_ * kTwoPi);
                    L[f] = L[f] * (1.0f - amt) + (L[f] * carrier) * amt;
                    R[f] = R[f] * (1.0f - amt) + (R[f] * carrier) * amt;
                    break;
                }
                case 1: { // Tremolo
                    float gain = 1.0f - amt * (1.0f - lfo01);
                    L[f] *= gain;
                    R[f] *= gain;
                    break;
                }
                case 2: { // Auto-Pan
                    float pan = lfo * amt; // -1..+1
                    float gL = std::cos((pan + 1.0f) * 0.25f * kPi) * 1.414f;
                    float gR = std::sin((pan + 1.0f) * 0.25f * kPi) * 1.414f;
                    L[f] *= gL;
                    R[f] *= gR;
                    break;
                }
                case 3:   // Wah-Wah
                case 4:   // Auto-Wah 1
                case 5: { // Auto-Wah 2
                    float envIn = 0.5f * (std::abs(L[f]) + std::abs(R[f]));
                    wahEnv_ = (envIn > wahEnv_) ? (wahEnv_ * 0.96f + envIn * 0.04f) : (wahEnv_ * 0.9985f + envIn * 0.0015f);
                    float sweep = (s.fx1Type == 3) ? lfo01 : std::clamp(wahEnv_ * 4.5f * amt, 0.0f, 1.0f);
                    float cutoff = 240.0f + sweep * (s.fx1Type == 5 ? 3600.0f : 2600.0f);
                    float svfF = std::clamp(2.0f * std::sin(kPi * cutoff / sampleRateF_), 0.01f, 0.78f);
                    float svfQ = (s.fx1Type == 5) ? 0.16f : 0.24f;

                    wahLpL_ += svfF * wahBpL_;
                    float hpL = L[f] - wahLpL_ - svfQ * wahBpL_;
                    wahBpL_ += svfF * hpL;

                    wahLpR_ += svfF * wahBpR_;
                    float hpR = R[f] - wahLpR_ - svfQ * wahBpR_;
                    wahBpR_ += svfF * hpR;

                    L[f] = L[f] * (1.0f - amt) + (wahBpL_ * 1.85f) * amt;
                    R[f] = R[f] * (1.0f - amt) + (wahBpR_ * 1.85f) * amt;
                    break;
                }
                default:
                    break;
            }
        }
    }

    // Section 9.5.2: MOD 2 (0=Phaser 1, 1=Phaser 2, 2=Flanger, 3=Vibe, 4=Chorus 1, 5=Chorus 2, 6=Ensemble)
    void processMod2(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        smoothFx2Rate_.setTarget(s.fx2Rate);
        smoothFx2Amt_.setTarget(s.fx2Amt);
        const float deepScale = s.fx2Deep ? 1.45f : 1.0f;

        for (int32_t f = 0; f < numFrames; ++f) {
            const float fx2Rate = smoothFx2Rate_.next();
            const float amt = smoothFx2Amt_.next();
            const float rateHz = 0.15f + fx2Rate * 6.5f;
            const float phaseInc = rateHz / sampleRateF_;

            mod2Phase_ += phaseInc;
            if (mod2Phase_ >= 1.0f) mod2Phase_ -= 1.0f;
            mod2Phase2_ += phaseInc * 1.03f;
            if (mod2Phase2_ >= 1.0f) mod2Phase2_ -= 1.0f;
            mod2Phase3_ += phaseInc * 0.97f;
            if (mod2Phase3_ >= 1.0f) mod2Phase3_ -= 1.0f;

            const float lfoL = std::sin(mod2Phase_ * kTwoPi);
            const float lfoR = std::cos(mod2Phase_ * kTwoPi);

            if (s.fx2Type == 0 || s.fx2Type == 1 || s.fx2Type == 3) {
                // Phaser 1 (4-stage), Phaser 2 (6-stage), Vibe (asymmetric 4-stage)
                const int stages = (s.fx2Type == 1) ? 6 : 4;
                const float lfo01 = 0.5f * (lfoL + 1.0f);
                const float minF = 180.0f;
                const float maxF = (s.fx2Type == 3) ? 2400.0f : 3800.0f;
                const float fHz = minF + lfo01 * (maxF - minF);
                const float t = std::tan(kPi * std::min(fHz, sampleRateF_ * 0.42f) / sampleRateF_);
                const float a1 = (1.0f - t) / (1.0f + t);

                float yL = L[f];
                float yR = R[f];
                for (int st = 0; st < stages; ++st) {
                    float outL = a1 * yL + phaserStageL_[st];
                    phaserStageL_[st] = yL - a1 * outL;
                    yL = outL;

                    float outR = a1 * yR + phaserStageR_[st];
                    phaserStageR_[st] = yR - a1 * outR;
                    yR = outR;
                }
                float mix = std::clamp(amt * 0.75f * deepScale, 0.0f, 0.92f);
                L[f] = L[f] * (1.0f - mix * 0.5f) + yL * (mix * 0.5f);
                R[f] = R[f] * (1.0f - mix * 0.5f) + yR * (mix * 0.5f);
            } else {
                // Flanger (2), Chorus 1 (4), Chorus 2 (5), Ensemble (6) - 4-point Cubic Hermite Interpolation
                modBufL_[modWriteIdx_] = L[f];
                modBufR_[modWriteIdx_] = R[f];

                float baseMs = (s.fx2Type == 2) ? 2.2f : ((s.fx2Type == 6) ? 11.5f : 8.5f);
                float depthMs = ((s.fx2Type == 2) ? 1.8f : 3.2f) * amt * deepScale;
                float dSamplesL = std::clamp((baseMs + lfoL * depthMs) * 0.001f * sampleRateF_, 1.0f, static_cast<float>(modDelaySize_ - 4));
                float dSamplesR = std::clamp((baseMs + lfoR * depthMs) * 0.001f * sampleRateF_, 1.0f, static_cast<float>(modDelaySize_ - 4));

                float wetL = readDelayHermite(modBufL_.data(), modDelaySize_, static_cast<float>(modWriteIdx_) - dSamplesL);
                float wetR = readDelayHermite(modBufR_.data(), modDelaySize_, static_cast<float>(modWriteIdx_) - dSamplesR);

                if (s.fx2Type == 6) {
                    // 3-phase Nord Ensemble
                    float d2 = std::clamp((baseMs + std::sin(mod2Phase2_ * kTwoPi) * depthMs) * 0.001f * sampleRateF_, 1.0f, static_cast<float>(modDelaySize_ - 4));
                    float d3 = std::clamp((baseMs + std::sin(mod2Phase3_ * kTwoPi) * depthMs) * 0.001f * sampleRateF_, 1.0f, static_cast<float>(modDelaySize_ - 4));
                    wetL = 0.5f * (wetL + readDelayHermite(modBufL_.data(), modDelaySize_, static_cast<float>(modWriteIdx_) - d2));
                    wetR = 0.5f * (wetR + readDelayHermite(modBufR_.data(), modDelaySize_, static_cast<float>(modWriteIdx_) - d3));
                }

                if (s.fx2Type == 2) {
                    // Flanger feedback
                    modBufL_[modWriteIdx_] += wetL * (0.45f * amt);
                    modBufR_[modWriteIdx_] += wetR * (0.45f * amt);
                }

                if (++modWriteIdx_ >= modDelaySize_) modWriteIdx_ = 0;

                float wetGain = amt * 0.65f;
                L[f] = L[f] * (1.0f - wetGain * 0.35f) + wetL * wetGain;
                R[f] = R[f] * (1.0f - wetGain * 0.35f) + wetR * wetGain;
            }
        }
    }

    // Section 9.5.3: Fast VCA Compressor
    void processCompressor(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        const float atkTime = s.cmpFast ? 0.0008f : 0.008f;
        const float relTime = 0.085f;
        const float atkCoeff = std::exp(-1.0f / (atkTime * sampleRateF_));
        const float relCoeff = std::exp(-1.0f / (relTime * sampleRateF_));
        const float thresh = 0.55f - s.cmpAmt * 0.38f;
        const float makeup = 1.0f + s.cmpAmt * 0.65f;

        for (int32_t f = 0; f < numFrames; ++f) {
            float peak = std::max(std::abs(L[f]), std::abs(R[f]));
            vcaEnv_ = (peak > vcaEnv_)
                ? (atkCoeff * vcaEnv_ + (1.0f - atkCoeff) * peak)
                : (relCoeff * vcaEnv_ + (1.0f - relCoeff) * peak);
            float gain = 1.0f;
            if (vcaEnv_ > thresh && vcaEnv_ > 0.001f) {
                float compressed = thresh + (vcaEnv_ - thresh) * 0.28f;
                gain = (compressed / vcaEnv_);
            }
            L[f] *= gain * makeup;
            R[f] *= gain * makeup;
        }
    }

    // Section 9.5.3: Amp Sim & Tube Overdrive (0=Tube, 1=Twin, 2=JC-120, 3=Small, 4=Rotary)
    void processAmpAndCabinet(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        smoothAmpDrive_.setTarget(s.ampDrive);

        for (int32_t f = 0; f < numFrames; ++f) {
            const float ampDrv = smoothAmpDrive_.next();
            if (ampDrv > 0.01f) {
                const float driveGain = 1.0f + ampDrv * 7.5f;
                const float asymBias = 0.06f * ampDrv;
                const float normGain = 1.0f / (1.0f + ampDrv * 1.45f);
                L[f] = (std::tanh(L[f] * driveGain + asymBias) - std::tanh(asymBias)) * normGain;
                R[f] = (std::tanh(R[f] * driveGain + asymBias) - std::tanh(asymBias)) * normGain;
            }
            if (s.ampType >= 1 && s.ampType <= 3) {
                cabFilter1_.process(L[f], R[f]);
                cabFilter2_.process(L[f], R[f]);
            }
        }
    }

    // Section 9.3.2: Inertial Dual-Rotor Leslie Rotary Speaker (800 Hz crossover, Horn + Bass Drum)
    void processLeslieRotary(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        const float targetHornHz = (s.leslieSpeed == 2) ? 6.65f : ((s.leslieSpeed == 1) ? 0.80f : 0.0f);
        const float targetDrumHz = (s.leslieSpeed == 2) ? 5.75f : ((s.leslieSpeed == 1) ? 0.68f : 0.0f);

        // Inertial ramp constants (Horn: 0.9s accel / 1.4s decel; Drum: 3.8s accel / 4.5s decel)
        const float hornTau = (targetHornHz > leslieHornSpeedHz_) ? 0.9f : 1.4f;
        const float drumTau = (targetDrumHz > leslieDrumSpeedHz_) ? 3.8f : 4.5f;
        const float hornSlew = 1.0f - std::exp(-1.0f / (hornTau * sampleRateF_));
        const float drumSlew = 1.0f - std::exp(-1.0f / (drumTau * sampleRateF_));

        // 800 Hz crossover coefficient
        const float xoverAlpha = std::clamp(kTwoPi * 800.0f / (sampleRateF_ + kTwoPi * 800.0f), 0.01f, 0.5f);
        const float driveGain = 1.0f + s.leslieDrive * 3.5f;
        const float driveNorm = 1.0f / (1.0f + s.leslieDrive * 0.75f);

        for (int32_t f = 0; f < numFrames; ++f) {
            leslieHornSpeedHz_ += (targetHornHz - leslieHornSpeedHz_) * hornSlew;
            leslieDrumSpeedHz_ += (targetDrumHz - leslieDrumSpeedHz_) * drumSlew;

            leslieHornPhase_ += leslieHornSpeedHz_ / sampleRateF_;
            if (leslieHornPhase_ >= 1.0f) leslieHornPhase_ -= 1.0f;
            leslieDrumPhase_ += leslieDrumSpeedHz_ / sampleRateF_;
            if (leslieDrumPhase_ >= 1.0f) leslieDrumPhase_ -= 1.0f;

            float inMono = 0.5f * (L[f] + R[f]);
            if (s.leslieDrive > 0.01f) {
                inMono = std::tanh(inMono * driveGain) * driveNorm;
            }

            leslieLpL_ += xoverAlpha * (inMono - leslieLpL_);
            float bassIn = leslieLpL_;
            float hornIn = inMono - bassIn;

            leslieHornBuf_[leslieWriteIdx_] = hornIn;
            leslieDrumBuf_[leslieWriteIdx_] = bassIn;

            const float hornSin = std::sin(leslieHornPhase_ * kTwoPi);
            const float hornCos = std::cos(leslieHornPhase_ * kTwoPi);
            const float drumSin = std::sin(leslieDrumPhase_ * kTwoPi);
            const float drumCos = std::cos(leslieDrumPhase_ * kTwoPi);

            // Doppler modulated read taps (0.8 ms horn excursion, 0.45 ms drum excursion) with 4-point Cubic Hermite
            const float baseSamp = 0.002f * sampleRateF_;
            const float hornExc = 0.00075f * sampleRateF_;
            const float drumExc = 0.00040f * sampleRateF_;

            auto readTap = [&](const std::vector<float>& buf, float dSamp) -> float {
                float d = std::clamp(dSamp, 1.0f, static_cast<float>(leslieDelaySize_ - 4));
                return readDelayHermite(buf.data(), leslieDelaySize_, static_cast<float>(leslieWriteIdx_) - d);
            };

            float hornL = readTap(leslieHornBuf_, baseSamp + hornSin * hornExc) * (1.0f + 0.38f * hornSin);
            float hornR = readTap(leslieHornBuf_, baseSamp + hornCos * hornExc) * (1.0f + 0.38f * hornCos);
            float drumL = readTap(leslieDrumBuf_, baseSamp + drumSin * drumExc) * (1.0f + 0.22f * drumSin);
            float drumR = readTap(leslieDrumBuf_, baseSamp + drumCos * drumExc) * (1.0f + 0.22f * drumCos);

            if (++leslieWriteIdx_ >= leslieDelaySize_) leslieWriteIdx_ = 0;

            L[f] = hornL + drumL;
            R[f] = hornR + drumR;
        }
    }

    // Section 9.5.5: Delay (Stereo / Ping-Pong / Analog BBD Tape + LP/HP/BP Feedback Filter + 4-Point Cubic Hermite)
    void processDelay(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        if (maxDelayFrames_ <= 64) return;
        const float targetDelaySamples = std::clamp(s.dlyTimeSec * sampleRateF_, 64.0f, static_cast<float>(maxDelayFrames_ - 16));
        smoothDlyFeedback_.setTarget(std::clamp(s.dlyFeedback, 0.0f, 0.92f));
        smoothDlyMix_.setTarget(std::clamp(s.dlyMix, 0.0f, 1.0f));
        const float slew = s.dlyAnalogMode ? 0.0012f : 0.004f;

        for (int32_t f = 0; f < numFrames; ++f) {
            const float fbk = smoothDlyFeedback_.next();
            const float mix = smoothDlyMix_.next();
            smoothDlySamples_ += (targetDelaySamples - smoothDlySamples_) * slew;
            float effDelay = smoothDlySamples_;
            if (s.dlyAnalogMode) {
                dlyWowPhase_ += 1.8f / sampleRateF_;
                if (dlyWowPhase_ >= 1.0f) dlyWowPhase_ -= 1.0f;
                effDelay += std::sin(dlyWowPhase_ * kTwoPi) * (0.0006f * sampleRateF_);
            }

            const float rPos = static_cast<float>(dlyWriteIdx_) - effDelay;
            float dL = readDelayHermite(dlyBufL_.data(), maxDelayFrames_, rPos);
            float dR = readDelayHermite(dlyBufR_.data(), maxDelayFrames_, rPos);

            // Feedback loop filter (0=Off, 1=LP, 2=HP, 3=BP)
            if (s.dlyFilterType != 0 || s.dlyAnalogMode) {
                const float svfF = s.dlyAnalogMode ? 0.25f : 0.32f;
                const float svfQ = 0.85f;
                dlyFiltLpL_ += svfF * dlyFiltBpL_;
                float hpL = dL - dlyFiltLpL_ - svfQ * dlyFiltBpL_;
                dlyFiltBpL_ += svfF * hpL;

                dlyFiltLpR_ += svfF * dlyFiltBpR_;
                float hpR = dR - dlyFiltLpR_ - svfQ * dlyFiltBpR_;
                dlyFiltBpR_ += svfF * hpR;

                int ft = (s.dlyFilterType != 0) ? s.dlyFilterType : 1;
                if (ft == 1) { dL = dlyFiltLpL_; dR = dlyFiltLpR_; }
                else if (ft == 2) { dL = hpL; dR = hpR; }
                else if (ft == 3) { dL = dlyFiltBpL_; dR = dlyFiltBpR_; }
            }

            if (s.dlyPingPong > 0) {
                float spread = std::clamp(s.dlyPingPong / 3.0f, 0.33f, 1.0f);
                dlyBufL_[dlyWriteIdx_] = L[f] + (dR * spread + dL * (1.0f - spread)) * fbk;
                dlyBufR_[dlyWriteIdx_] = R[f] * (1.0f - spread * 0.5f) + dL * fbk;
            } else {
                dlyBufL_[dlyWriteIdx_] = L[f] + dL * fbk;
                dlyBufR_[dlyWriteIdx_] = R[f] + dR * fbk;
            }

            if (++dlyWriteIdx_ >= maxDelayFrames_) dlyWriteIdx_ = 0;

            L[f] += dL * mix;
            R[f] += dR * mix;
        }
    }

    // Section 9.5.6: Nord Stage 4 8-Algorithm Reverb (Booth, Room, Stage 1/2, Hall 1/2, Cathedral, Spring)
    void processNordReverb(float* __restrict L, float* __restrict R, int32_t numFrames, const NordDspSnapshot& s) {
        // Acoustic profiles for the 8 Nord Stage 4 algorithms
        static constexpr float kRoomSize[8]  = {0.42f, 0.58f, 0.72f, 0.78f, 0.85f, 0.90f, 0.955f, 0.76f};
        static constexpr float kBaseDamp[8]  = {0.48f, 0.38f, 0.28f, 0.24f, 0.22f, 0.18f, 0.14f,  0.32f};
        static constexpr float kPreDlyMs[8]  = {3.0f,  8.0f,  16.0f, 22.0f, 30.0f, 38.0f, 52.0f,  11.0f};
        static constexpr float kApCoeff[8]   = {0.45f, 0.48f, 0.50f, 0.52f, 0.54f, 0.55f, 0.58f,  0.68f}; // Spring uses high allpass dispersion

        const int alg = std::clamp(s.rvbType, 0, 7);
        const float feedback = std::clamp(kRoomSize[alg], 0.35f, 0.97f);
        float damp = kBaseDamp[alg];
        if (s.rvbColor == 1) damp *= 0.45f;      // Bright
        else if (s.rvbColor == 2) damp = std::min(0.75f, damp * 1.85f); // Dark

        const float apFeedback = kApCoeff[alg];
        const int predelaySamples = std::clamp(
            static_cast<int>(kPreDlyMs[alg] * 0.001f * sampleRateF_),
            1,
            std::max(2, rvbPredelaySize_ - 2)
        );
        const float wetGain = s.rvbAmt * 0.58f;

        for (int32_t f = 0; f < numFrames; ++f) {
            rvbPredelayL_[rvbPredelayIdx_] = L[f] * 0.018f;
            rvbPredelayR_[rvbPredelayIdx_] = R[f] * 0.018f;

            int rdIdx = rvbPredelayIdx_ - predelaySamples;
            if (rdIdx < 0) rdIdx += rvbPredelaySize_;
            float inL = rvbPredelayL_[rdIdx];
            float inR = rvbPredelayR_[rdIdx];
            if (++rvbPredelayIdx_ >= rvbPredelaySize_) rvbPredelayIdx_ = 0;

            float accL = 0.0f;
            float accR = 0.0f;
            for (int c = 0; c < 8; ++c) {
                // Left Comb
                auto& bL = rvbCombL_[c];
                int iL = rvbCombIdxL_[c];
                float outL = bL[iL];
                rvbCombStoreL_[c] = (outL * (1.0f - damp)) + (rvbCombStoreL_[c] * damp);
                if (std::abs(rvbCombStoreL_[c]) < 1e-18f) rvbCombStoreL_[c] = 0.0f;
                bL[iL] = inL + rvbCombStoreL_[c] * feedback;
                if (++iL >= static_cast<int>(bL.size())) iL = 0;
                rvbCombIdxL_[c] = iL;
                accL += outL;

                // Right Comb
                auto& bR = rvbCombR_[c];
                int iR = rvbCombIdxR_[c];
                float outR = bR[iR];
                rvbCombStoreR_[c] = (outR * (1.0f - damp)) + (rvbCombStoreR_[c] * damp);
                if (std::abs(rvbCombStoreR_[c]) < 1e-18f) rvbCombStoreR_[c] = 0.0f;
                bR[iR] = inR + rvbCombStoreR_[c] * feedback;
                if (++iR >= static_cast<int>(bR.size())) iR = 0;
                rvbCombIdxR_[c] = iR;
                accR += outR;
            }

            for (int a = 0; a < 4; ++a) {
                auto& apL = rvbApL_[a];
                int iL = rvbApIdxL_[a];
                float bufOutL = apL[iL];
                float outL = -accL + bufOutL;
                apL[iL] = accL + bufOutL * apFeedback;
                if (++iL >= static_cast<int>(apL.size())) iL = 0;
                rvbApIdxL_[a] = iL;
                accL = outL;

                auto& apR = rvbApR_[a];
                int iR = rvbApIdxR_[a];
                float bufOutR = apR[iR];
                float outR = -accR + bufOutR;
                apR[iR] = accR + bufOutR * apFeedback;
                if (++iR >= static_cast<int>(apR.size())) iR = 0;
                rvbApIdxR_[a] = iR;
                accR = outR;
            }

            if (s.rvbChorale) {
                rvbChoralePhase_ += 0.85f / sampleRateF_;
                if (rvbChoralePhase_ >= 1.0f) rvbChoralePhase_ -= 1.0f;
                float mod = 1.0f + 0.14f * std::sin(rvbChoralePhase_ * kTwoPi);
                accL *= mod;
                accR *= (2.0f - mod);
            }

            L[f] += accL * wetGain;
            R[f] += accR * wetGain;
        }
    }
};

} // namespace arranger

#endif // NORD_STAGE_DSP_ENGINE_H
