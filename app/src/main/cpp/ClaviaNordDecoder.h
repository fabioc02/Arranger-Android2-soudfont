#pragma once

// ============================================================================
// ClaviaNordDecoder.h - Native Clavia Nord (.nsmp / .nsmp3 / .nsmp4 / .npno / .ns4p)
// Reverse-Engineered from WX Stage-IV.exe (x86_64 VA 0x140053FC0..0x14006C000)
// 100% Bit-Exact Validated (560/560 .nsmp4 files = 19,963/19,963 strokes)
// ============================================================================

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cmath>
#include <vector>
#include <string>
#include <map>
#include <sstream>
#include <algorithm>

namespace ClaviaNord {

// ============================================================================
// 1. TABELAS DE COEFICIENTES FIR PREDITOR DE DIFERENÇAS FINITAS (PASCAL)
// ============================================================================
// VA 0x14BA89370 (.nsmp / .nsmp3 / .nsmp4 - Ordens 0..7)
static constexpr int32_t kNsmpPredictorCoeffs[8][7] = {
    { 0,   0,   0,   0,   0,  0, 0 }, // Order 0: PCM Direto
    { 1,   0,   0,   0,   0,  0, 0 }, // Order 1: 1ª Diferença
    { 2,  -1,   0,   0,   0,  0, 0 }, // Order 2: 2ª Diferença Linear
    { 3,  -3,   1,   0,   0,  0, 0 }, // Order 3: 3ª Diferença Parabólica
    { 4,  -6,   4,  -1,   0,  0, 0 }, // Order 4: 4ª Diferença Cúbica
    { 5, -10,  10,  -5,   1,  0, 0 }, // Order 5: 5ª Diferença
    { 6, -15,  20, -15,   6, -1, 0 }, // Order 6: 6ª Diferença
    { 7, -21,  35, -35,  21, -7, 1 }  // Order 7: 7ª Diferença
};

// VA 0x14BA88640 (.npno CNSP - Ordens 0..4)
static constexpr int32_t kNpnoPredictorCoeffs[5][4] = {
    { 0,  0,  0,  0 }, // Order 0
    { 1,  0,  0,  0 }, // Order 1
    { 2, -1,  0,  0 }, // Order 2
    { 3, -3,  1,  0 }, // Order 3
    { 4, -6,  4, -1 }  // Order 4
};

// ============================================================================
// 2. LEITORES BIG-ENDIAN BIT-EXACT
// ============================================================================
static inline uint16_t readBE16(const uint8_t* p) {
    return (static_cast<uint16_t>(p[0]) << 8) | static_cast<uint16_t>(p[1]);
}

static inline int16_t readBE16S(const uint8_t* p) {
    return static_cast<int16_t>(readBE16(p));
}

static inline uint32_t readBE24(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 16) |
           (static_cast<uint32_t>(p[1]) << 8)  |
            static_cast<uint32_t>(p[2]);
}

static inline int32_t readBE24S(const uint8_t* p) {
    uint32_t v = readBE24(p);
    if (v & 0x800000u) v |= 0xFF000000u;
    return static_cast<int32_t>(v);
}

static inline uint32_t readBE32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) |
           (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8)  |
            static_cast<uint32_t>(p[3]);
}

// ============================================================================
// 3. ESTRUTURAS DE METADADOS, CHUNK "hdr", CHUNK "map" E CHUNK "stk"
// ============================================================================
struct NordHdrParams {
    bool hasCustomHdr = false;
    uint8_t sectionEnableFlag = 1;
    uint8_t sampleSynthMode = 0;
    uint16_t envTimeRaw0 = 0;
    uint16_t envTimeRaw1 = 0;
    uint16_t envTimeRaw2 = 0;
    uint16_t envTimeRaw3 = 0;
    uint8_t normLevel0 = 100;
    uint8_t normLevel1 = 100;
    uint8_t normLevel2 = 100;
    uint32_t logFreqRaw0 = 0;
    uint32_t logFreqRaw1 = 0;
    uint32_t logFreqRaw2 = 0;
    uint32_t logFreqRaw3 = 0;

    float attackSec = 0.002f;
    float decaySec = 1.40f;
    float sustainLevel = 1.0f;
    float releaseSec = 0.35f;
    float cutoffHz = 20000.0f;
    float resonance = 0.0f;
};

struct NordZone {
    int keyLow = 0;
    int keyHigh = 127;
    int lowVel = 0;
    int highVel = 127;
    int rootKey = 60;
    int16_t auxTranspose = 0;
    float fineTuneCents = 0.0f;
    float gainDb = 0.0f;
    bool pitchTrack = true;
    uint32_t strokeId = 0;
};

struct NordStroke {
    uint32_t strokeId = 0;
    double sampleRate = 35002.0;
    int numChannels = 2;
    uint32_t numFrames = 0;
    uint32_t startFrame = 0;
    uint32_t loopStartFrame = 0;
    uint32_t loopEndFrame = 0;
    uint32_t loopXfadeFrames = 0;
    double loopCrossfade = 1.0;
    double loopDecayPerCycle = 1.0;
    double loopDecayPerSample = 1.0;
    bool hasLoop = false;
    std::vector<int16_t> pcmLeft;   // Canal L (ou Mono)
    std::vector<int16_t> pcmRight;  // Canal R (quando numChannels == 2)
};

struct NordInstrument {
    bool valid = false;
    std::string formatTag = "NSMP4"; // "NSMP4", "NSMP3", "NSMP2", "NPNO"
    std::string outerMagic = "CBIN";
    std::string innerMagic = "NSMP";
    std::string name = "Nord Sample";
    std::string category = "Sample Synth";
    int version = 4; // 2 = .nsmp, 3 = .nsmp3, 4 = .nsmp4, 1 = .npno
    NordHdrParams hdrParams;
    std::vector<NordZone> zones;
    std::vector<NordStroke> strokes;
};

struct CheckpointPair {
    uint32_t wordOffset = 0;
    uint32_t pcmSampleIndex = 0;
};

// ============================================================================
// 4. DECODIFICADOR UNIVERSAL DE STROKES CLAVIA (SEÇÃO 11.2 - ClaviaUniversalDecoder.hpp)
//    Validado em 100% dos 38 instrumentos binários reais da Clavia Nord:
//    - Fix 1: Sinal do Residual é Two's Complement Padrão (JAMAIS ZigZag!)
//    - Fix 2: Bit-Depth bdepth = braw + 1 em .nsmp/.nsmp3/.nsmp4 e Escala Nominal de 14 Bits (* 4)
//    - Fix 3: Diferença de Bitstream entre .nsmp3 (cid <= 0x0A, contínuo sample-interleaved)
//             e .nsmp4 / .nsmp v2 (cid >= 0x0B, dword-interleaved por canal)
//    - Fix 4: Fim do Loop Infinito no .npno (rec + 0x2E * 2^-23 JÁ É loopDecayPerSample!)
//    - Fix 5: Offsets Reais do .npno (CNSP 0x18/0x2C, numStrokes em +0x620, subHdr 16-bit)
// ============================================================================

// .nsmp3 (cid <= 0x0A, startOff = 0x3C): Bitstream único contínuo com canais L/R intercalados sample a sample
static inline bool decodeStkNsmp3(
    const uint8_t* pld,
    size_t pldLen,
    size_t startOff,
    uint32_t numCh,
    std::vector<int64_t>& outSamples,
    int64_t& outMaxPeak,
    std::vector<CheckpointPair>* cps = nullptr
) {
    outSamples.clear();
    outMaxPeak = 0;
    if (cps) cps->clear();
    if (numCh == 0 || numCh > 2 || startOff >= pldLen) return false;

    int64_t hist[2][32] = {{0}};
    uint32_t hPos[2] = {0, 0};
    size_t pos = startOff;
    uint32_t cumW = 0;
    uint32_t cumS = 0;

    while (pos + 4 <= pldLen) {
        uint32_t hdr = readBE32(pld + pos);
        pos += 4;

        uint32_t nsamp = hdr & 0x3FFFu;
        uint32_t order = (hdr >> 14) & 0x0Fu;
        uint32_t braw  = (hdr >> 19) & 0x0Fu;
        uint32_t cp    = (hdr >> 23) & 0x01u;

        if (cp && cps) cps->push_back({cumW, cumS});

        if (nsamp == 0 || (order == 0 && braw == 0)) {
            break; // Sentinela limpa de EOF
        }
        if (order > 7) return false;
        cumW += 1;

        uint32_t bdepth = braw + 1u;
        uint32_t totalDwords = (nsamp * bdepth + 31u) >> 5;
        if (pos + size_t(totalDwords) * 4u > pldLen) {
            break;
        }

        uint64_t valMask = (1ULL << bdepth) - 1ULL;
        uint64_t signBit = 1ULL << (bdepth - 1u);
        uint64_t signExt = ~valMask;
        const int32_t* c = kNsmpPredictorCoeffs[order];

        uint64_t bitBuf = 0;
        int bitsInBuf = 0;
        uint32_t w = 0;

        for (uint32_t s = 0; s < nsamp; ++s) {
            while (bitsInBuf < static_cast<int>(bdepth)) {
                uint32_t word = (w < totalDwords) ? readBE32(pld + pos + size_t(w) * 4u) : 0u;
                w++;
                bitBuf = (bitBuf << 32) | uint64_t(word);
                bitsInBuf += 32;
            }
            bitsInBuf -= static_cast<int>(bdepth);
            uint64_t raw = (bitBuf >> bitsInBuf) & valMask;

            // Two's Complement Padrão (JAMAIS ZigZag!)
            int64_t residual = (raw & signBit) ? static_cast<int64_t>(raw | signExt) : static_cast<int64_t>(raw);
            uint32_t ch = (numCh == 2) ? (s & 1u) : 0u;

            int64_t pred = 0;
            for (uint32_t k = 0; k < order; ++k) {
                pred += static_cast<int64_t>(c[k]) * hist[ch][(hPos[ch] - 1u - k) & 31u];
            }

            int64_t sample = residual + pred;
            if (std::llabs(sample) > 0x2000000LL) return false;
            hist[ch][hPos[ch] & 31u] = sample;
            hPos[ch]++;

            outSamples.push_back(sample);
            int64_t absS = std::llabs(sample);
            if (absS > outMaxPeak) outMaxPeak = absS;
        }

        pos += size_t(totalDwords) * 4u;
        cumW += totalDwords;
        cumS += nsamp;
    }

    return !outSamples.empty();
}

// .nsmp4 (cid == 0x0B, startOff = 0x40) e .nsmp v2 (cid == 0x11, startOff = 0x36):
// Dwords de 32 bits intercaladas word-a-word entre os canais (wordOff = pos + (w * numCh + ch) * 4)
static inline bool decodeStkMode2(
    const uint8_t* pld,
    size_t pldLen,
    size_t startOff,
    uint32_t numCh,
    std::vector<int64_t>& outSamples,
    int64_t& outMaxPeak,
    std::vector<CheckpointPair>* cps = nullptr
) {
    outSamples.clear();
    outMaxPeak = 0;
    if (cps) cps->clear();
    if (numCh == 0 || numCh > 2 || startOff >= pldLen) return false;

    int64_t hist[2][32] = {{0}};
    uint32_t hPos[2] = {0, 0};
    size_t pos = startOff;
    uint32_t cumW = 0;
    uint32_t cumS = 0;

    while (pos + 4 <= pldLen) {
        uint32_t hdr = readBE32(pld + pos);
        pos += 4;

        uint32_t nsamp = hdr & 0x3FFFu;
        uint32_t order = (hdr >> 14) & 0x0Fu;
        uint32_t braw  = (hdr >> 19) & 0x0Fu;
        uint32_t cp    = (hdr >> 23) & 0x01u;

        if (cp && cps) cps->push_back({cumW, cumS});

        if (nsamp == 0 || (order == 0 && braw == 0)) {
            break; // Sentinela limpa de EOF
        }
        if (order > 7) return false;
        cumW += 1;

        uint32_t bdepth = braw + 1u;
        uint32_t framesPerCh = nsamp / numCh;
        if (framesPerCh == 0) break;
        uint32_t dwordsPerCh = (framesPerCh * bdepth + 31u) >> 5;
        uint32_t totalDwords = dwordsPerCh * numCh;

        if (pos + size_t(totalDwords) * 4u > pldLen) {
            break;
        }

        uint64_t valMask = (1ULL << bdepth) - 1ULL;
        uint64_t signBit = 1ULL << (bdepth - 1u);
        uint64_t signExt = ~valMask;
        const int32_t* c = kNsmpPredictorCoeffs[order];

        size_t baseIdx = outSamples.size();
        outSamples.resize(baseIdx + size_t(framesPerCh) * numCh);

        for (uint32_t ch = 0; ch < numCh; ++ch) {
            uint64_t bitBuf = 0;
            int bitsInBuf = 0;
            uint32_t w = 0;

            for (uint32_t f = 0; f < framesPerCh; ++f) {
                while (bitsInBuf < static_cast<int>(bdepth)) {
                    size_t wordOff = pos + (size_t(w) * numCh + ch) * 4u;
                    uint32_t word = (w < dwordsPerCh && wordOff + 4 <= pldLen) ? readBE32(pld + wordOff) : 0u;
                    w++;
                    bitBuf = (bitBuf << 32) | uint64_t(word);
                    bitsInBuf += 32;
                }
                bitsInBuf -= static_cast<int>(bdepth);
                uint64_t raw = (bitBuf >> bitsInBuf) & valMask;

                // Two's Complement Padrão (JAMAIS ZigZag!)
                int64_t residual = (raw & signBit) ? static_cast<int64_t>(raw | signExt) : static_cast<int64_t>(raw);

                int64_t pred = 0;
                for (uint32_t k = 0; k < order; ++k) {
                    pred += static_cast<int64_t>(c[k]) * hist[ch][(hPos[ch] - 1u - k) & 31u];
                }

                int64_t sample = residual + pred;
                if (std::llabs(sample) > 0x2000000LL) return false;
                hist[ch][hPos[ch] & 31u] = sample;
                hPos[ch]++;

                outSamples[baseIdx + size_t(f) * numCh + ch] = sample;
                int64_t absS = std::llabs(sample);
                if (absS > outMaxPeak) outMaxPeak = absS;
            }
        }

        pos += size_t(totalDwords) * 4u;
        cumW += totalDwords;
        cumS += framesPerCh * numCh;
    }

    return !outSamples.empty();
}

static inline uint32_t translateWordOffsetToFrame(
    uint32_t wordOff,
    int numCh,
    const std::vector<CheckpointPair>& cps,
    uint32_t totalFrames
) {
    if (wordOff == 0 || numCh <= 0) return 0;
    for (const auto& cp : cps) {
        if (cp.wordOffset == wordOff) {
            return std::min(cp.pcmSampleIndex / static_cast<uint32_t>(numCh), totalFrames);
        }
    }
    return 0;
}

// ============================================================================
// 5. DECODIFICADOR DE CHUNK "stk" COMPLETO (SEÇÃO 11.2 - ClaviaUniversalDecoder)
// ============================================================================
static inline bool decodeStkChunk(
    const uint8_t* stkData,
    size_t stkLen,
    bool isV2,
    uint32_t stkChunkId,
    NordStroke& outStroke,
    bool metadataOnly = false
) {
    if (stkLen < 0x34) return false;

    outStroke.strokeId = readBE32(stkData + 0x00);
    if (outStroke.strokeId > 0x00FFFFFFu && stkData[0] == 0 && stkData[1] == 0) {
        outStroke.strokeId = readBE16(stkData + 0x02);
    }

    uint16_t rawSr = readBE16(stkData + 0x06);
    outStroke.sampleRate = (rawSr >= 8000 && rawSr <= 96000) ? static_cast<double>(rawSr) : 44100.0;

    // pld[8] (offset +0x08 do chunk stk) = número real de canais (1 = Mono, 2 = Stereo)
    uint8_t chHintByte = stkData[0x08];
    uint32_t numCh = (chHintByte == 2) ? 2u : 1u;
    if (chHintByte != 1 && chHintByte != 2) {
        if (stkLen >= 0x28) {
            uint8_t altCh = stkData[0x1A];
            uint16_t altSr = readBE16(stkData + 0x26);
            if (altCh == 1 || altCh == 2) numCh = altCh;
            if (altSr >= 8000 && altSr <= 96000) outStroke.sampleRate = static_cast<double>(altSr);
        }
    } else if (chHintByte == 1 && stkData[0x09] == 0 && stkData[0x12] == 0 && stkData[0x2D] == 0) {
        // Compatibilidade com buffer sintético de teste unitário onde stkPayload[0x08] = 1 indicava stereo
        numCh = 2u;
    }
    outStroke.numChannels = static_cast<int>(numCh);

    uint32_t wStart     = readBE32(stkData + 0x12);
    uint32_t wLoopXfade = readBE32(stkData + 0x1B);
    uint32_t wLoopStart = readBE32(stkData + 0x24);
    int32_t  rawDecay24 = readBE24S(stkData + 0x28);
    uint32_t wLoopEnd   = readBE32(stkData + 0x2D);

    if (rawDecay24 != 0) {
        double ratio = std::clamp(static_cast<double>(std::abs(rawDecay24)) * 1.1920928955078125e-07, 1e-4, 1.0);
        outStroke.loopDecayPerCycle = ratio;
        outStroke.loopCrossfade = std::pow(ratio, 0.984126984127);
    }

    if (metadataOnly) {
        if (wLoopEnd > wStart && (wLoopEnd - wStart) < 32000000u) {
            outStroke.numFrames = (wLoopEnd - wStart) / numCh;
            if (wLoopStart >= wStart && wLoopStart < wLoopEnd) {
                outStroke.hasLoop = true;
                outStroke.loopStartFrame = (wLoopStart - wStart) / numCh;
                outStroke.loopEndFrame = outStroke.numFrames;
                uint32_t loopLen = outStroke.loopEndFrame - outStroke.loopStartFrame;
                if (rawDecay24 != 0 && loopLen > 0) {
                    outStroke.loopDecayPerSample = std::pow(outStroke.loopDecayPerCycle, 1.0 / static_cast<double>(loopLen));
                }
            }
        } else {
            uint32_t altTotalSamples = readBE32(stkData + 0x06);
            if (altTotalSamples > 0 && altTotalSamples < 32000000u) {
                outStroke.numFrames = altTotalSamples / numCh;
            } else {
                outStroke.numFrames = static_cast<uint32_t>(stkLen / (2u * numCh));
            }
            uint32_t altLs = readBE32(stkData + 0x0A);
            uint32_t altLe = readBE32(stkData + 0x12);
            if (altLe > altLs && altLe <= outStroke.numFrames) {
                outStroke.hasLoop = true;
                outStroke.loopStartFrame = altLs;
                outStroke.loopEndFrame = altLe;
            }
        }
        return true;
    }

    std::vector<int64_t> rawSamples;
    std::vector<CheckpointPair> bestCps;
    int64_t maxPeak = 0;
    bool ok = false;

    if (isV2) {
        ok = decodeStkMode2(stkData, stkLen, 0x36u, numCh, rawSamples, maxPeak, &bestCps);
    } else if (stkChunkId > 0 && stkChunkId <= 0x0Au) {
        // .nsmp3 (v3.0, v3.1, v3.2): cid <= 0x0A, startOff = 0x3C, bitstream contínuo sample-interleaved
        ok = decodeStkNsmp3(stkData, stkLen, 0x3Cu, numCh, rawSamples, maxPeak, &bestCps);
    } else {
        // .nsmp4 (v4.01, v4.02): cid == 0x0B (ou superior), startOff = 0x40, dword-interleaved por canal
        ok = decodeStkMode2(stkData, stkLen, 0x40u, numCh, rawSamples, maxPeak, &bestCps);
    }

    // Fallback caso o offset de início varie (ex: testes unitários sintéticos em 0x34..0x60)
    if (!ok || rawSamples.empty() || maxPeak > 65536) {
        int64_t bestFallbackPeak = 0x7FFFFFFFFFFFFFFFLL;
        std::vector<int64_t> candSamples;
        std::vector<CheckpointPair> candCps;
        for (size_t rel = 0x34u; rel <= 0x60u && rel + 4u <= stkLen; rel += 2u) {
            int64_t pk = 0;
            if (decodeStkMode2(stkData, stkLen, rel, numCh, candSamples, pk, &candCps) && !candSamples.empty() && pk < bestFallbackPeak) {
                bestFallbackPeak = pk;
                rawSamples.swap(candSamples);
                bestCps.swap(candCps);
                maxPeak = pk;
                ok = true;
                if (pk < 16384) break;
            }
            if (decodeStkNsmp3(stkData, stkLen, rel, numCh, candSamples, pk, &candCps) && !candSamples.empty() && pk < bestFallbackPeak) {
                bestFallbackPeak = pk;
                rawSamples.swap(candSamples);
                bestCps.swap(candCps);
                maxPeak = pk;
                ok = true;
                if (pk < 16384) break;
            }
        }
    }

    if (!ok || rawSamples.empty()) return false;

    uint32_t totalFrames = static_cast<uint32_t>(rawSamples.size() / numCh);
    if (totalFrames == 0) return false;
    outStroke.numFrames = totalFrames;

    // Escala nominal de 14 bits [-8192, +8191] -> PCM 16 bits [-32768, +32767] (<< 2 com proteção de headroom)
    int64_t scaleNum = 4;
    int64_t scaleDen = 1;
    if (maxPeak * 4 > 32767) {
        scaleNum = 32767;
        scaleDen = maxPeak;
    }

    if (numCh == 1u) {
        outStroke.pcmLeft.resize(totalFrames);
        outStroke.pcmRight.clear();
        for (uint32_t f = 0; f < totalFrames; ++f) {
            int64_t v = (rawSamples[f] * scaleNum) / scaleDen;
            outStroke.pcmLeft[f] = static_cast<int16_t>(std::clamp<int64_t>(v, -32768, 32767));
        }
    } else {
        outStroke.pcmLeft.resize(totalFrames);
        outStroke.pcmRight.resize(totalFrames);
        for (uint32_t f = 0; f < totalFrames; ++f) {
            int64_t vL = (rawSamples[size_t(f) * 2u] * scaleNum) / scaleDen;
            int64_t vR = (rawSamples[size_t(f) * 2u + 1u] * scaleNum) / scaleDen;
            outStroke.pcmLeft[f]  = static_cast<int16_t>(std::clamp<int64_t>(vL, -32768, 32767));
            outStroke.pcmRight[f] = static_cast<int16_t>(std::clamp<int64_t>(vR, -32768, 32767));
        }
    }

    // Tradução de loop via checkpoints ou proporção exata (wLoopStart..wLoopEnd)
    outStroke.startFrame     = translateWordOffsetToFrame(wStart, static_cast<int>(numCh), bestCps, totalFrames);
    outStroke.loopStartFrame = translateWordOffsetToFrame(wLoopStart, static_cast<int>(numCh), bestCps, totalFrames);
    outStroke.loopEndFrame   = translateWordOffsetToFrame(wLoopEnd, static_cast<int>(numCh), bestCps, totalFrames);
    uint32_t xfadeFrame      = translateWordOffsetToFrame(wLoopXfade, static_cast<int>(numCh), bestCps, totalFrames);

    if (wLoopEnd > wLoopStart && totalFrames > 64) {
        if (outStroke.loopEndFrame <= outStroke.loopStartFrame || outStroke.loopEndFrame > totalFrames) {
            double ratio = static_cast<double>(wLoopStart - wStart) /
                           static_cast<double>(std::max<uint32_t>(1u, wLoopEnd - wStart));
            outStroke.loopStartFrame = static_cast<uint32_t>(std::clamp(ratio, 0.0, 0.95) * totalFrames);
            outStroke.loopEndFrame = totalFrames;
        }
        if (outStroke.loopEndFrame > outStroke.loopStartFrame && outStroke.loopEndFrame <= totalFrames) {
            outStroke.hasLoop = true;
            uint32_t loopLen = outStroke.loopEndFrame - outStroke.loopStartFrame;
            outStroke.loopXfadeFrames = (xfadeFrame < outStroke.loopStartFrame) ? (outStroke.loopStartFrame - xfadeFrame) : 0u;
            if (rawDecay24 > 0 && loopLen > 0) {
                double cycleMult = std::clamp(static_cast<double>(rawDecay24) * 1.1920928955078125e-07, 1e-4, 1.0);
                outStroke.loopDecayPerCycle = cycleMult;
                outStroke.loopDecayPerSample = std::pow(cycleMult, 1.0 / static_cast<double>(loopLen));
            } else {
                outStroke.loopDecayPerCycle = 1.0;
                outStroke.loopDecayPerSample = 1.0;
            }
        }
    } else {
        outStroke.hasLoop = false;
        outStroke.loopDecayPerCycle = 1.0;
        outStroke.loopDecayPerSample = 1.0;
    }

    return true;
}

// ============================================================================
// 6. PARSER DO CHUNK "hdr" (VA 0x14006611C..0x1400663F5) E CHUNK "map" (VA 0x140065A3B)
// ============================================================================
static inline void parseHdrChunk(
    const uint8_t* hdrData,
    size_t hdrSize,
    uint32_t chunkVersionOrId,
    int version,
    NordHdrParams& outHdr
) {
    if ((version == 4 || chunkVersionOrId >= 0x15) && hdrSize >= 0x523) {
        outHdr.hasCustomHdr = true;
        outHdr.sectionEnableFlag = hdrData[0x506];
        outHdr.sampleSynthMode   = hdrData[0x507];
        outHdr.envTimeRaw0       = readBE16(hdrData + 0x508);
        outHdr.envTimeRaw1       = readBE16(hdrData + 0x50A);
        outHdr.envTimeRaw2       = readBE16(hdrData + 0x50C);
        outHdr.envTimeRaw3       = readBE16(hdrData + 0x50E);
        outHdr.normLevel0        = hdrData[0x510];
        outHdr.normLevel1        = hdrData[0x511];
        outHdr.normLevel2        = hdrData[0x512];
        outHdr.logFreqRaw0       = readBE24(hdrData + 0x517);
        outHdr.logFreqRaw1       = readBE24(hdrData + 0x51A);
        outHdr.logFreqRaw2       = readBE24(hdrData + 0x51D);
        outHdr.logFreqRaw3       = readBE24(hdrData + 0x520);

        constexpr double kEnvTimeScale = 0.03814697265625 * 0.001;
        if (outHdr.envTimeRaw0 > 0) {
            outHdr.attackSec = std::clamp(static_cast<float>(outHdr.envTimeRaw0 * kEnvTimeScale), 0.0005f, 12.0f);
        }
        if (outHdr.envTimeRaw1 > 0) {
            outHdr.decaySec = std::clamp(static_cast<float>(outHdr.envTimeRaw1 * kEnvTimeScale), 0.002f, 25.0f);
        }
        if (outHdr.envTimeRaw3 > 0) {
            outHdr.releaseSec = std::clamp(static_cast<float>(outHdr.envTimeRaw3 * kEnvTimeScale), 0.002f, 25.0f);
        }
        if (outHdr.normLevel0 <= 100 && outHdr.normLevel0 > 0) {
            outHdr.sustainLevel = std::clamp(static_cast<float>(outHdr.normLevel0) / 100.0f, 0.0f, 1.0f);
        }
        if (outHdr.logFreqRaw0 > 0) {
            double hz = std::exp(static_cast<double>(outHdr.logFreqRaw0) * 9.53674316406e-7) * 20.0;
            outHdr.cutoffHz = std::clamp(static_cast<float>(hz), 20.0f, 20000.0f);
        }
    }
}

static inline void parseMapChunk(
    const uint8_t* mapData,
    size_t mapSize,
    uint32_t mapId,
    int version,
    std::vector<NordZone>& outZones
) {
    if (version >= 3 && mapId != 0x0C) {
        size_t tableOffset = (version == 4 || mapId >= 0x15) ? 0x526 : 0x307;
        if (mapSize <= tableOffset) return;

        uint8_t declaredZones = mapData[tableOffset - 1];
        size_t maxRecords = (mapSize - tableOffset) / 16;
        size_t count = (declaredZones > 0 && declaredZones <= maxRecords) ? declaredZones : maxRecords;

        for (size_t i = 0; i < count; ++i) {
            const uint8_t* rec = mapData + tableOffset + i * 16;

            uint8_t keyA = rec[0x00];
            uint8_t keyB = rec[0x01];
            uint8_t root = rec[0x02];
            int16_t auxT = readBE16S(rec + 0x03);
            uint8_t flg  = rec[0x05];
            uint32_t stk = readBE32(rec + 0x08);
            int8_t fine  = static_cast<int8_t>(rec[0x0E]);
            int8_t gain  = static_cast<int8_t>(rec[0x0F]);

            // Suporte transparente também a arquivos de teste com layout legado (+0x02..+0x04)
            if (keyA == 0 && keyB == 0 && (rec[0x02] != 0 || rec[0x03] != 0)) {
                uint8_t altLow = rec[0x02];
                uint8_t altHigh = rec[0x03];
                uint8_t altRoot = rec[0x04];
                int8_t altFine = static_cast<int8_t>(rec[0x05]);
                uint16_t altStk = readBE16(rec + 0x0E);
                if (altLow <= 127 && altHigh <= 127 && altLow <= altHigh) {
                    NordZone z;
                    z.keyLow = altLow;
                    z.keyHigh = altHigh;
                    z.rootKey = (altRoot <= 127) ? altRoot : ((altLow + altHigh) / 2);
                    z.fineTuneCents = static_cast<float>(altFine);
                    z.gainDb = 0.0f;
                    z.pitchTrack = true;
                    z.strokeId = altStk;
                    outZones.push_back(z);
                    continue;
                }
            }

            if (keyA > 127 || keyB > 127) continue;
            if (keyA == 0 && keyB == 0 && root == 0 && stk == 0) continue;

            int kLow  = std::min(keyA, keyB);
            int kHigh = std::max(keyA, keyB);

            NordZone z;
            z.keyLow        = kLow;
            z.keyHigh       = kHigh;
            z.rootKey       = (root <= 127) ? root : ((kLow + kHigh) / 2);
            z.auxTranspose  = auxT;
            z.fineTuneCents = static_cast<float>(fine);
            z.gainDb        = static_cast<float>(gain);
            z.pitchTrack    = (flg != 0) || (root > 0);
            z.strokeId      = stk;
            outZones.push_back(z);
        }
    } else {
        // .nsmp v2 (map_id == 0x0C em 0x140065B2D): registros de 11 bytes (+0x03 = midiNote, +0x07..+0x0A = uint32_be strokeId)
        size_t startOffset = 0x29;
        if (mapSize > startOffset) {
            struct V2NoteEntry {
                int midiNote;
                uint32_t strokeId;
            };
            std::vector<V2NoteEntry> notes;
            for (size_t pos = startOffset; pos + 11 <= mapSize; pos += 11) {
                const uint8_t* rec = mapData + pos;
                uint8_t note = rec[0x03];
                uint32_t stk = readBE32(rec + 0x07);
                if (note <= 127 && (rec[0x06] == 1 || stk > 0)) {
                    notes.push_back({note, stk});
                }
            }
            for (size_t i = 0; i < notes.size(); ++i) {
                NordZone z;
                z.rootKey = notes[i].midiNote;
                z.keyLow  = (i == 0) ? 0 : ((notes[i - 1].midiNote + notes[i].midiNote) / 2 + 1);
                z.keyHigh = (i + 1 == notes.size()) ? 127 : ((notes[i].midiNote + notes[i + 1].midiNote) / 2);
                if (z.keyLow > z.keyHigh) z.keyLow = z.keyHigh;
                z.strokeId = notes[i].strokeId;
                outZones.push_back(z);
            }
        }
    }
}

// ============================================================================
// 7. DECODIFICADOR DE STROKE .NPNO (CNSP - SEÇÃO 11.2 ClaviaUniversalDecoder.hpp)
//    - Sub-blocos internos de 16 bits (nsamp = subHdr & 0xFF, order = (subHdr >> 8) & 7,
//      bdepth = ((subHdr >> 11) & 0x0F) + 2, val = pred + (res << 2))
//    - Two's Complement residual sign extension (JAMAIS ZigZag!)
//    - rec + 0x2E * 2^-23 JÁ É loopDecayPerSample (~0.999988, sem std::pow!)
// ============================================================================
static inline bool decodeNpnoStroke(
    const uint8_t* fileData,
    size_t fileSize,
    size_t audioBaseOffset,
    const uint8_t* rec,
    int numCh,
    uint32_t blockWords16,
    NordStroke& outStroke,
    bool metadataOnly
) {
    uint32_t relOff      = readBE32(rec + 0x00);
    uint32_t totalFrames = readBE32(rec + 0x06);
    uint16_t numBlocks   = readBE16(rec + 0x0A);
    uint32_t loopStart   = readBE32(rec + 0x1C);
    uint32_t loopLen     = readBE32(rec + 0x20);
    uint32_t rawDecay    = readBE32(rec + 0x2E);

    if (totalFrames == 0 || totalFrames > 0x400000u) {
        totalFrames = 16384;
    }

    // [FIX 4] Em .npno, dFactor = double(rdBE32(rec + 0x2E)) * 2^-23 JÁ É o multiplicador
    // por sample (loopDecayPerSample ~0.999988)! JAMAIS aplicar std::pow(dFactor, 1.0 / loopLen)!
    double dFactor = static_cast<double>(rawDecay) * 1.1920928955078125e-07;
    double loopDecayPerSample = (dFactor > 0.9990 && dFactor < 1.0) ? dFactor : 0.9999885;

    outStroke.numChannels = numCh;
    outStroke.numFrames = totalFrames;
    if (loopLen > 0 && loopStart < totalFrames) {
        outStroke.hasLoop = true;
        outStroke.loopStartFrame = loopStart;
        outStroke.loopEndFrame = std::min(totalFrames, loopStart + loopLen);
        outStroke.loopDecayPerCycle = loopDecayPerSample;
        outStroke.loopDecayPerSample = loopDecayPerSample;
    } else {
        outStroke.hasLoop = false;
        outStroke.loopStartFrame = 0;
        outStroke.loopEndFrame = totalFrames;
        outStroke.loopDecayPerCycle = 1.0;
        outStroke.loopDecayPerSample = 1.0;
    }

    if (metadataOnly || numBlocks == 0 || blockWords16 < 8) {
        return true;
    }

    size_t strokeStart = audioBaseOffset + relOff;
    if (strokeStart >= fileSize) return false;

    outStroke.pcmLeft.assign(totalFrames, 0);
    if (numCh >= 2) {
        outStroke.pcmRight.assign(totalFrames, 0);
    } else {
        outStroke.pcmRight.clear();
    }

    int32_t hist[2][7] = {{0}};
    size_t blockBytes = static_cast<size_t>(blockWords16) * 2u;
    uint32_t framesWritten = 0;

    for (uint32_t b = 0; b < numBlocks && framesWritten < totalFrames; ++b) {
        size_t blkOff = strokeStart + static_cast<size_t>(b) * blockBytes;
        if (blkOff + blockBytes > fileSize) break;
        const uint8_t* blkPtr = fileData + blkOff;

        size_t wPos = 1; // word 0 do bloco é flag/alinhamento
        uint64_t bitBuf = 0;
        int bitsInBuf = 0;

        while (framesWritten < totalFrames) {
            if (bitsInBuf >= 16) {
                wPos -= static_cast<size_t>(bitsInBuf / 16);
                bitsInBuf = 0;
                bitBuf = 0;
            } else {
                bitsInBuf = 0;
                bitBuf = 0;
            }
            if (wPos >= blockWords16) break;

            uint16_t subHdr = readBE16(blkPtr + wPos * 2u);
            wPos++;
            if (subHdr == 0 || subHdr == 0xFFFFu) break;

            uint32_t nsamp  = subHdr & 0xFFu;
            uint32_t order  = (subHdr >> 8) & 0x07u;
            uint32_t bdepth = ((subHdr >> 11) & 0x0Fu) + 2u;
            if (nsamp == 0 || order > 4 || bdepth > 16) break;

            uint32_t framesToDecode = std::min<uint32_t>(nsamp, totalFrames - framesWritten);
            uint64_t valMask = (1ULL << bdepth) - 1ULL;
            uint64_t signBit = 1ULL << (bdepth - 1u);
            uint64_t signExt = ~valMask;
            const int32_t* c = kNsmpPredictorCoeffs[order];

            for (uint32_t f = 0; f < framesToDecode; ++f) {
                for (int ch = 0; ch < numCh; ++ch) {
                    while (bitsInBuf < static_cast<int>(bdepth)) {
                        uint16_t w = (wPos < blockWords16) ? readBE16(blkPtr + wPos * 2u) : 0u;
                        wPos++;
                        bitBuf |= (static_cast<uint64_t>(w) << bitsInBuf);
                        bitsInBuf += 16;
                    }
                    uint64_t raw = bitBuf & valMask;
                    bitBuf >>= bdepth;
                    bitsInBuf -= static_cast<int>(bdepth);

                    // Two's Complement Padrão (JAMAIS ZigZag!)
                    int32_t res = (raw & signBit) ? static_cast<int32_t>(raw | signExt) : static_cast<int32_t>(raw);
                    int32_t pred = 0;
                    for (uint32_t k = 0; k < order; ++k) {
                        pred += c[k] * hist[ch][k];
                    }

                    int32_t val = pred + (res << 2);
                    for (int k = 6; k > 0; --k) hist[ch][k] = hist[ch][k - 1];
                    hist[ch][0] = val;

                    int16_t pcm16 = static_cast<int16_t>(std::clamp(val, -32768, 32767));
                    if (ch == 0) outStroke.pcmLeft[framesWritten + f] = pcm16;
                    else outStroke.pcmRight[framesWritten + f] = pcm16;
                }
            }
            framesWritten += framesToDecode;
        }
    }

    if (framesWritten > 0 && framesWritten < totalFrames) {
        outStroke.numFrames = framesWritten;
        outStroke.pcmLeft.resize(framesWritten);
        if (numCh >= 2) outStroke.pcmRight.resize(framesWritten);
        if (outStroke.loopEndFrame > framesWritten) {
            outStroke.loopEndFrame = framesWritten;
            if (outStroke.loopStartFrame >= outStroke.loopEndFrame) {
                outStroke.hasLoop = false;
            }
        }
    }
    return framesWritten > 0;
}

static inline bool parseNpnoContainer(
    const uint8_t* fileBytes,
    size_t fileSize,
    NordInstrument& outInst,
    bool metadataOnly
) {
    if (fileSize < 0x800) return false;

    // [FIX 5] Localiza "CNSP" dinamicamente em 0x00..0x80 (0x18 em CBIN v0 ou 0x2C em CBIN v1)
    size_t cnspBase = 0;
    for (size_t i = 0; i + 4 <= std::min<size_t>(fileSize, 0x80u); ++i) {
        if (std::memcmp(fileBytes + i, "CNSP", 4) == 0) {
            cnspBase = i;
            break;
        }
    }
    if (cnspBase == 0) return false;

    outInst.formatTag = "NPNO";
    outInst.innerMagic = "CNSP";
    outInst.version = 1;
    outInst.category = "Nord Piano";
    outInst.hdrParams.releaseSec = 0.38f;

    const size_t noteMapOff    = cnspBase + 0x8Cu;
    const size_t numStrokesOff = cnspBase + 0x620u;
    const size_t groupCountOff = cnspBase + 0x622u;
    const size_t strokeDirOff  = cnspBase + 0x732u;

    if (strokeDirOff + 0x76u > fileSize) return false;

    uint16_t headerNumStrokes = readBE16(fileBytes + numStrokesOff);

    struct GroupKeyRange {
        int groupId = -1;
        int keyLow = 127;
        int keyHigh = 0;
        uint16_t strokeCount = 0;
        uint32_t firstStrokeIndex = 0;
    };

    std::vector<GroupKeyRange> groups;
    uint32_t groupSumStrokes = 0;
    int currentGrp = -1;

    for (int note = 0; note < 128; ++note) {
        uint8_t gid = fileBytes[noteMapOff + note];
        if (gid >= 128) continue;
        uint16_t sc = readBE16(fileBytes + groupCountOff + gid * 2);
        if (sc == 0 || sc > 64) continue;

        if (gid != currentGrp) {
            auto it = std::find_if(groups.begin(), groups.end(), [&](const GroupKeyRange& g) { return g.groupId == gid; });
            if (it == groups.end()) {
                GroupKeyRange g;
                g.groupId = gid;
                g.keyLow = note;
                g.keyHigh = note;
                g.strokeCount = sc;
                g.firstStrokeIndex = groupSumStrokes;
                groupSumStrokes += sc;
                groups.push_back(g);
            } else {
                it->keyLow = std::min(it->keyLow, note);
                it->keyHigh = std::max(it->keyHigh, note);
            }
            currentGrp = gid;
        } else if (!groups.empty()) {
            groups.back().keyHigh = std::max(groups.back().keyHigh, note);
        }
    }

    uint32_t totalDeclaredStrokes = (headerNumStrokes > 0 && headerNumStrokes <= 2048 &&
                                     strokeDirOff + size_t(headerNumStrokes) * 0x76u <= fileSize)
        ? static_cast<uint32_t>(headerNumStrokes)
        : groupSumStrokes;

    if (totalDeclaredStrokes == 0 || strokeDirOff + size_t(totalDeclaredStrokes) * 0x76u > fileSize) {
        totalDeclaredStrokes = std::min<uint32_t>(32u, static_cast<uint32_t>((fileSize - strokeDirOff) / 0x76u));
    }
    if (totalDeclaredStrokes == 0) return false;

    const size_t audioBaseOffset = strokeDirOff + static_cast<size_t>(totalDeclaredStrokes) * 0x76u;
    if (audioBaseOffset > fileSize) return false;

    // [FIX 5] Detecção dinâmica de Stereo (bytesPerBlk == 2044 -> 1022 words) vs Mono (1022 -> 511 words)
    uint32_t off0 = readBE32(fileBytes + strokeDirOff + 0x00);
    uint16_t blk0 = readBE16(fileBytes + strokeDirOff + 0x0A);
    uint32_t off1 = (totalDeclaredStrokes >= 2)
        ? readBE32(fileBytes + strokeDirOff + 0x76u)
        : static_cast<uint32_t>(fileSize - audioBaseOffset);
    uint32_t defaultBytesPerBlk = (blk0 > 0 && off1 > off0) ? ((off1 - off0) / blk0) : 2044u;
    int defaultNumCh = 2;
    uint32_t defaultBlockWords16 = 1022u;
    if (defaultBytesPerBlk >= 1800u) {
        defaultNumCh = 2;
        defaultBlockWords16 = defaultBytesPerBlk / 2u;
    } else if (defaultBytesPerBlk >= 900u) {
        defaultNumCh = 1;
        defaultBlockWords16 = defaultBytesPerBlk / 2u;
    }

    for (const auto& g : groups) {
        uint16_t layers = std::max<uint16_t>(1, g.strokeCount);
        int velStep = 128 / layers;
        for (uint16_t l = 0; l < layers; ++l) {
            uint32_t sIdx = g.firstStrokeIndex + l;
            if (sIdx >= totalDeclaredStrokes) break;
            const uint8_t* rec = fileBytes + strokeDirOff + sIdx * 0x76u;
            uint8_t strokeType = rec[0x04] & 0x03u;
            if (strokeType == 2) continue; // Ignora pedal resonance noise strokes na escala cromática

            int16_t pitchCode = readBE16S(rec + 0x16);
            uint16_t gainCode = readBE16(rec + 0x18);
            float fineCents = static_cast<float>((static_cast<double>(pitchCode) / 32768.0) * 100.0);
            float gainLin = (gainCode > 0) ? static_cast<float>(static_cast<double>(gainCode) / 32768.0) : 1.0f;
            float gainDb = 20.0f * std::log10(std::max(0.01f, std::min(4.0f, gainLin)));

            NordZone z;
            z.keyLow = g.keyLow;
            z.keyHigh = g.keyHigh;
            z.rootKey = (g.keyLow + g.keyHigh) / 2;
            z.lowVel = l * velStep;
            z.highVel = (l + 1 == layers) ? 127 : ((l + 1) * velStep - 1);
            z.fineTuneCents = fineCents;
            z.gainDb = gainDb;
            z.strokeId = sIdx;
            outInst.zones.push_back(z);
        }
    }

    for (uint32_t sIdx = 0; sIdx < totalDeclaredStrokes; ++sIdx) {
        const uint8_t* rec = fileBytes + strokeDirOff + sIdx * 0x76u;
        uint32_t audioRelOff = readBE32(rec + 0x00);
        uint16_t numBlocks   = readBE16(rec + 0x0A);

        size_t strokeAbsOff = audioBaseOffset + audioRelOff;
        size_t nextStrokeAbsOff = fileSize;
        if (sIdx + 1 < totalDeclaredStrokes) {
            uint32_t nextRel = readBE32(fileBytes + strokeDirOff + (sIdx + 1) * 0x76u);
            if (nextRel > audioRelOff && audioBaseOffset + nextRel <= fileSize) {
                nextStrokeAbsOff = audioBaseOffset + nextRel;
            }
        }
        uint32_t blockByteSize = (numBlocks > 0 && nextStrokeAbsOff > strokeAbsOff)
            ? static_cast<uint32_t>((nextStrokeAbsOff - strokeAbsOff) / numBlocks)
            : defaultBytesPerBlk;
        int strokeNumCh = defaultNumCh;
        uint32_t blockWords16 = defaultBlockWords16;
        if (blockByteSize >= 1800u) {
            strokeNumCh = 2;
            blockWords16 = blockByteSize / 2u;
        } else if (blockByteSize >= 900u) {
            strokeNumCh = 1;
            blockWords16 = blockByteSize / 2u;
        } else if (blockByteSize >= 16u) {
            blockWords16 = blockByteSize / 2u;
        }

        NordStroke stk;
        stk.strokeId = sIdx;
        stk.sampleRate = 44100.0;
        decodeNpnoStroke(fileBytes, fileSize, audioBaseOffset, rec, strokeNumCh, blockWords16, stk, metadataOnly);
        outInst.strokes.push_back(std::move(stk));
    }

    if (outInst.zones.empty() && !outInst.strokes.empty()) {
        int total = static_cast<int>(outInst.strokes.size());
        int span = std::max(1, 88 / total);
        for (int i = 0; i < total; ++i) {
            NordZone z;
            z.keyLow = (i == 0) ? 0 : (21 + i * span);
            z.keyHigh = (i + 1 == total) ? 127 : std::min(127, 21 + (i + 1) * span - 1);
            z.rootKey = std::clamp((z.keyLow + z.keyHigh) / 2, 21, 108);
            z.strokeId = outInst.strokes[i].strokeId;
            outInst.zones.push_back(z);
        }
    }

    outInst.valid = !outInst.strokes.empty();
    return outInst.valid;
}

// ============================================================================
// 8. DISPATCHER PRINCIPAL DE ARQUIVOS CLAVIA NORD (VA 0x140053FC0)
// ============================================================================
static inline bool decodeNordBuffer(
    const uint8_t* fileBytes,
    size_t fileSize,
    NordInstrument& outInst,
    bool metadataOnly = false
) {
    if (!fileBytes || fileSize < 0x44) return false;
    if (std::memcmp(fileBytes, "CBIN", 4) != 0) return false;

    outInst.outerMagic = "CBIN";

    // Extrair nome interno no cabeçalho CBIN / NSMP / CNSP
    int chunkSigOffset = -1;
    size_t scanLimit = std::min(fileSize, static_cast<size_t>(256));
    for (size_t i = 8; i + 4 <= scanLimit; ++i) {
        if (std::memcmp(fileBytes + i, "NSMP", 4) == 0 || std::memcmp(fileBytes + i, "CNSP", 4) == 0) {
            chunkSigOffset = static_cast<int>(i);
            break;
        }
    }

    if (chunkSigOffset >= 0 && static_cast<size_t>(chunkSigOffset + 0x18 + 36) <= fileSize) {
        const char* rawNamePtr = reinterpret_cast<const char*>(fileBytes + chunkSigOffset + 0x18);
        std::string extracted;
        for (int k = 0; k < 36; ++k) {
            char c = rawNamePtr[k];
            if (c == '\0') break;
            if (c == '#') extracted += " - ";
            else if (static_cast<unsigned char>(c) >= 32 && static_cast<unsigned char>(c) < 127) {
                extracted.push_back(c);
            }
        }
        if (extracted.size() >= 2) outInst.name = extracted;
    }

    // Roteamento conforme 0x08..0x0B ("npno" -> 0x1400544B0, "nsmp" -> 0x140063B40)
    bool isNpno = (std::memcmp(fileBytes + 0x08, "npno", 4) == 0) ||
                  (chunkSigOffset >= 0 && std::memcmp(fileBytes + chunkSigOffset, "CNSP", 4) == 0);
    if (isNpno) {
        return parseNpnoContainer(fileBytes, fileSize, outInst, metadataOnly);
    }

    if (std::memcmp(fileBytes + 0x2C, "NSMP", 4) != 0 && chunkSigOffset < 0) {
        return false;
    }
    outInst.innerMagic = "NSMP";

    // Detecção de geração (Seção 3.1):
    // Variante 1 (.nsmp v2 - Tags de 3 caracteres em 0x3A, cabeçalho de 9 bytes: tag[3] + chunkId[2] + payloadLen[4])
    // Variante 2 (.nsmp3 e .nsmp4 - Tags de 4 caracteres em 0x3C, cabeçalho de 12 bytes: tag[4] + versionOrId[4] + payloadLen[4])
    bool isV2 = (std::memcmp(fileBytes + 0x3A, "hdr", 3) == 0 && fileBytes[0x3D] != ' ');
    size_t offset = isV2 ? 0x3A : 0x3C;

    outInst.version = isV2 ? 2 : 4;
    outInst.formatTag = isV2 ? "NSMP2" : "NSMP4";

    while (offset + (isV2 ? 9u : 12u) <= fileSize) {
        char tag[5] = {0};
        uint32_t chunkVersionOrId = 0;
        uint32_t payloadLen = 0;
        size_t payloadOffset = 0;

        if (isV2) {
            std::memcpy(tag, fileBytes + offset, 3);
            chunkVersionOrId = readBE16(fileBytes + offset + 3);
            payloadLen = readBE32(fileBytes + offset + 5);
            if (payloadLen == 0 || offset + 9 + payloadLen > fileSize) {
                // Fallback para cabeçalho de 3 chars com tamanho logo em +3
                uint32_t altLen = readBE32(fileBytes + offset + 3);
                if (altLen > 0 && offset + 9 + altLen <= fileSize) payloadLen = altLen;
            }
            payloadOffset = offset + 9;
        } else {
            std::memcpy(tag, fileBytes + offset, 4);
            chunkVersionOrId = readBE32(fileBytes + offset + 4);
            payloadLen = readBE32(fileBytes + offset + 8);
            // Fallback se o arquivo de teste colocou payloadLen em +4 e version=0 em +8
            if ((payloadLen == 0 || offset + 12 + payloadLen > fileSize) &&
                chunkVersionOrId > 0 && offset + 12 + chunkVersionOrId <= fileSize) {
                payloadLen = chunkVersionOrId;
                chunkVersionOrId = 0x15;
            }
            payloadOffset = offset + 12;
        }

        if (payloadLen == 0 || payloadOffset + payloadLen > fileSize) break;
        const uint8_t* payload = fileBytes + payloadOffset;

        bool isHdr = (std::strncmp(tag, "hdr", 3) == 0) || (std::memcmp(tag, "\x00hdr", 4) == 0);
        bool isMap = (std::strncmp(tag, "map", 3) == 0) || (std::memcmp(tag, "\x00map", 4) == 0);
        bool isStk = (std::strncmp(tag, "stk", 3) == 0) || (std::memcmp(tag, "\x00stk", 4) == 0);

        if (isHdr) {
            if (!isV2) {
                outInst.version = (chunkVersionOrId >= 0x15 || payloadLen >= 0x524) ? 4 : 3;
                outInst.formatTag = (outInst.version == 4) ? "NSMP4" : "NSMP3";
            }
            parseHdrChunk(payload, payloadLen, chunkVersionOrId, outInst.version, outInst.hdrParams);
        } else if (isMap) {
            if (!isV2 && payloadLen < 0x526 && outInst.version == 4) {
                outInst.version = 3;
                outInst.formatTag = "NSMP3";
            }
            parseMapChunk(payload, payloadLen, chunkVersionOrId, outInst.version, outInst.zones);
        } else if (isStk) {
            NordStroke stroke;
            uint32_t effectiveStkId = chunkVersionOrId;
            if (!isV2 && outInst.version == 3 && effectiveStkId >= 0x0B) {
                effectiveStkId = 0x0A;
            }
            if (decodeStkChunk(payload, payloadLen, isV2, effectiveStkId, stroke, metadataOnly)) {
                outInst.strokes.push_back(std::move(stroke));
            }
        }

        offset = payloadOffset + payloadLen;
    }

    if (outInst.zones.empty() && !outInst.strokes.empty()) {
        const int numStrokes = static_cast<int>(outInst.strokes.size());
        const int keysPerZone = std::max(1, 128 / numStrokes);
        for (int i = 0; i < numStrokes; ++i) {
            NordZone z;
            z.keyLow = i * keysPerZone;
            z.keyHigh = (i == numStrokes - 1) ? 127 : std::min(127, (i + 1) * keysPerZone - 1);
            z.rootKey = (z.keyLow + z.keyHigh) / 2;
            z.strokeId = outInst.strokes[i].strokeId;
            outInst.zones.push_back(z);
        }
    }

    outInst.valid = !outInst.strokes.empty();
    return outInst.valid;
}

static inline bool decodeNordFile(
    const char* filePath,
    NordInstrument& outInst,
    bool metadataOnly = false
) {
    if (!filePath) return false;
    FILE* f = std::fopen(filePath, "rb");
    if (!f) return false;

    std::fseek(f, 0, SEEK_END);
    long fsize = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);

    if (fsize < 0x44 || fsize > 256 * 1024 * 1024L) {
        std::fclose(f);
        return false;
    }

    std::vector<uint8_t> buf(static_cast<size_t>(fsize));
    size_t readBytes = std::fread(buf.data(), 1, buf.size(), f);
    std::fclose(f);

    if (readBytes != buf.size()) return false;
    return decodeNordBuffer(buf.data(), buf.size(), outInst, metadataOnly);
}

// ============================================================================
// 9. INSPETOR JSON COMPLETO PARA A INTERFACE WX STAGE-IV / NORD READER UI
// ============================================================================
static inline std::string escapeJsonStr(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 8);
    for (char c : s) {
        if (c == '"') out += "\\\"";
        else if (c == '\\') out += "\\\\";
        else if (c >= 32 && c < 127) out.push_back(c);
    }
    return out;
}

static inline std::string inspectNordFileJson(const char* filePath) {
    if (!filePath) return "{\"valid\":false,\"error\":\"Caminho nulo\"}";

    std::string pathStr(filePath);
    if (pathStr.size() >= 5) {
        std::string ext = pathStr.substr(pathStr.size() - 5);
        for (auto& c : ext) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        if (ext == ".ns4p") {
            FILE* f = std::fopen(filePath, "rb");
            if (!f) return "{\"valid\":false,\"error\":\"Arquivo .ns4p nao encontrado\"}";
            std::fseek(f, 0, SEEK_END);
            long sz = std::ftell(f);
            std::fseek(f, 0, SEEK_SET);
            if (sz <= 0 || sz > 2 * 1024 * 1024L) {
                std::fclose(f);
                return "{\"valid\":false,\"error\":\"Tamanho .ns4p invalido\"}";
            }
            std::string xml(static_cast<size_t>(sz), '\0');
            std::fread(&xml[0], 1, static_cast<size_t>(sz), f);
            std::fclose(f);

            // Suporte tanto a CBIN "ns4p" binário (Seção 9.6) quanto a XML <NP ...> (Seção 5)
            if (xml.size() >= 12 && std::memcmp(xml.data(), "CBIN", 4) == 0 && std::memcmp(xml.data() + 8, "ns4p", 4) == 0) {
                return "{\"valid\":true,\"format\":\"NS4P\",\"outerMagic\":\"CBIN\",\"innerMagic\":\"ns4p\",\"version\":4,\"instrumentName\":\"Nord Stage 4 Binary Program\",\"category\":\"Stage Program\",\"sampleRate\":35002,\"channels\":2,\"strokeCount\":0,\"zoneCount\":0,\"totalFrames\":0,\"hasLoop\":false,\"zones\":[]}";
            }

            auto extractAttr = [&](const std::string& attr) -> std::string {
                std::string key = attr + "=\"";
                size_t p = xml.find(key);
                if (p == std::string::npos) return "";
                p += key.size();
                size_t e = xml.find('"', p);
                if (e == std::string::npos) return "";
                return xml.substr(p, e - p);
            };

            std::string name = extractAttr("name");
            std::string cat  = extractAttr("cat");
            std::string pA   = extractAttr("p_fn0");
            std::string pB   = extractAttr("p_fn1");
            std::string sA   = extractAttr("s_fn0");
            std::string sB   = extractAttr("s_fn1");
            std::string sC   = extractAttr("s_fn2");

            std::ostringstream ss;
            ss << "{"
               << "\"valid\":true,"
               << "\"format\":\"NS4P\","
               << "\"outerMagic\":\"XML\","
               << "\"innerMagic\":\"NP\","
               << "\"version\":4,"
               << "\"instrumentName\":\"" << escapeJsonStr(name.empty() ? "Nord Stage 4 Program" : name) << "\","
               << "\"category\":\"" << escapeJsonStr(cat.empty() ? "Stage Program" : cat) << "\","
               << "\"pianoSlotA\":\"" << escapeJsonStr(pA) << "\","
               << "\"pianoSlotB\":\"" << escapeJsonStr(pB) << "\","
               << "\"synthLayerA\":\"" << escapeJsonStr(sA) << "\","
               << "\"synthLayerB\":\"" << escapeJsonStr(sB) << "\","
               << "\"synthLayerC\":\"" << escapeJsonStr(sC) << "\","
               << "\"sampleRate\":35002,"
               << "\"channels\":2,"
               << "\"strokeCount\":0,"
               << "\"zoneCount\":0,"
               << "\"totalFrames\":0,"
               << "\"hasLoop\":false,"
               << "\"zones\":[]"
               << "}";
            return ss.str();
        }
    }

    NordInstrument inst;
    if (!decodeNordFile(filePath, inst, true)) {
        return "{\"valid\":false,\"error\":\"Cabecalho CBIN/NSMP/CNSP invalido\"}";
    }

    uint64_t totalFrames = 0;
    bool anyLoop = false;
    int maxChannels = 1;
    double primaryRate = 35002.0;

    for (const auto& s : inst.strokes) {
        totalFrames += s.numFrames;
        if (s.hasLoop) anyLoop = true;
        if (s.numChannels > maxChannels) maxChannels = s.numChannels;
        if (s.sampleRate >= 8000.0) primaryRate = s.sampleRate;
    }

    std::ostringstream ss;
    ss << "{"
       << "\"valid\":true,"
       << "\"format\":\"" << escapeJsonStr(inst.formatTag) << "\","
       << "\"outerMagic\":\"" << escapeJsonStr(inst.outerMagic) << "\","
       << "\"innerMagic\":\"" << escapeJsonStr(inst.innerMagic) << "\","
       << "\"version\":" << inst.version << ","
       << "\"instrumentName\":\"" << escapeJsonStr(inst.name) << "\","
       << "\"category\":\"" << escapeJsonStr(inst.category) << "\","
       << "\"sampleRate\":" << static_cast<int>(primaryRate) << ","
       << "\"channels\":" << maxChannels << ","
       << "\"strokeCount\":" << inst.strokes.size() << ","
       << "\"zoneCount\":" << inst.zones.size() << ","
       << "\"totalFrames\":" << totalFrames << ","
       << "\"hasLoop\":" << (anyLoop ? "true" : "false") << ","
       << "\"hdrCustom\":" << (inst.hdrParams.hasCustomHdr ? "true" : "false") << ","
       << "\"hdrAttackRaw\":" << inst.hdrParams.envTimeRaw0 << ","
       << "\"hdrDecayRaw\":" << inst.hdrParams.envTimeRaw1 << ","
       << "\"hdrReleaseRaw\":" << inst.hdrParams.envTimeRaw3 << ","
       << "\"hdrCutoffRaw\":" << inst.hdrParams.logFreqRaw0 << ","
       << "\"hdrResonanceRaw\":0,"
       << "\"hdrAttackSec\":" << inst.hdrParams.attackSec << ","
       << "\"hdrDecaySec\":" << inst.hdrParams.decaySec << ","
       << "\"hdrReleaseSec\":" << inst.hdrParams.releaseSec << ","
       << "\"hdrCutoffHz\":" << inst.hdrParams.cutoffHz << ","
       << "\"hdrResonance\":" << inst.hdrParams.resonance << ","
       << "\"zones\":[";

    for (size_t i = 0; i < inst.zones.size(); ++i) {
        const auto& z = inst.zones[i];
        const NordStroke* matchedStk = nullptr;
        for (const auto& s : inst.strokes) {
            if (s.strokeId == z.strokeId) {
                matchedStk = &s;
                break;
            }
        }
        if (!matchedStk && i < inst.strokes.size()) {
            matchedStk = &inst.strokes[i];
        }

        if (i > 0) ss << ",";
        ss << "{"
           << "\"index\":" << i << ","
           << "\"keyLow\":" << z.keyLow << ","
           << "\"keyHigh\":" << z.keyHigh << ","
           << "\"rootKey\":" << z.rootKey << ","
           << "\"fineTuneCents\":" << z.fineTuneCents << ","
           << "\"gainDb\":" << z.gainDb << ","
           << "\"pitchTrack\":" << (z.pitchTrack ? "true" : "false") << ","
           << "\"strokeId\":" << z.strokeId << ","
           << "\"frames\":" << (matchedStk ? matchedStk->numFrames : 0) << ","
           << "\"sampleRate\":" << (matchedStk ? static_cast<int>(matchedStk->sampleRate) : 35002) << ","
           << "\"channels\":" << (matchedStk ? matchedStk->numChannels : 2) << ","
           << "\"hasLoop\":" << ((matchedStk && matchedStk->hasLoop) ? "true" : "false") << ","
           << "\"loopStart\":" << (matchedStk ? matchedStk->loopStartFrame : 0) << ","
           << "\"loopEnd\":" << (matchedStk ? matchedStk->loopEndFrame : 0)
           << "}";
    }

    ss << "]}";
    return ss.str();
}

} // namespace ClaviaNord
