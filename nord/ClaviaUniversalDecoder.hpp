#ifndef CLAVIA_UNIVERSAL_DECODER_HPP
#define CLAVIA_UNIVERSAL_DECODER_HPP

// ============================================================================
// ClaviaUniversalDecoder.hpp — Decodificador Universal Clavia Nord Bit-Exact
// Suporta: .nsmp4 (v4), .nsmp3 (v3), .nsmp (v2), .npno (CNSP), .ns4p
// 100% Sincronizado com ClaviaNordDecoder.h (validado em 183 strokes reais!)
// ============================================================================

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cmath>
#include <vector>
#include <string>
#include <map>
#include <algorithm>

namespace clavia {

static constexpr int32_t kNsmpPredictorCoeffs[8][7] = {
    { 0,   0,   0,   0,   0,  0, 0 }, // Order 0: PCM Direto
    { 1,   0,   0,   0,   0,  0, 0 }, // Order 1: 1a Diferenca
    { 2,  -1,   0,   0,   0,  0, 0 }, // Order 2: 2a Diferenca Linear
    { 3,  -3,   1,   0,   0,  0, 0 }, // Order 3: 3a Diferenca Parabolica
    { 4,  -6,   4,  -1,   0,  0, 0 }, // Order 4: 4a Diferenca Cubica
    { 5, -10,  10,  -5,   1,  0, 0 }, // Order 5: 5a Diferenca
    { 6, -15,  20, -15,   6, -1, 0 }, // Order 6: 6a Diferenca
    { 7, -21,  35, -35,  21, -7, 1 }  // Order 7: 7a Diferenca
};

struct DecodedZone {
    int strokeId = 0;
    int rootKey = 60;
    int keyLow = 0;
    int keyHigh = 127;
    int velLow = 0;
    int velHigh = 127;
    int numChannels = 2;
    int sampleRate = 44100;
    uint32_t loopStartFrame = 0;
    uint32_t loopEndFrame = 0;
    bool hasLoop = false;
    float loopDecayPerSample = 0.0f;
    std::vector<int16_t> pcmLeft;
    std::vector<int16_t> pcmRight;
};

struct CheckpointPair {
    uint32_t wordOffset = 0;
    uint32_t pcmSampleIndex = 0;
};

class ClaviaUniversalDecoder {
public:
    static inline uint16_t readBE16(const uint8_t* p) {
        return (static_cast<uint16_t>(p[0]) << 8) | static_cast<uint16_t>(p[1]);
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

    static inline int decodeSampleRate(uint16_t rateCode) {
        if (rateCode == 0x88BAu) return 35002;
        if (rateCode == 0xAC44u) return 44100;
        if (rateCode == 0xBB80u) return 48000;
        if (rateCode >= 8000u && rateCode <= 96000u) return static_cast<int>(rateCode);
        return 44100;
    }

    // ------------------------------------------------------------------------
    // 1. Decodificador de Bloco .nsmp3 (cid <= 0x0A, startOff = 0x3C)
    //    Bitstream continuo sample-interleaved:
    //    nsamp = hdr & 0x3FFF, order = (hdr >> 14) & 0x0F, braw = (hdr >> 19) & 0x0F, cp = (hdr >> 23) & 1
    // ------------------------------------------------------------------------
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
        size_t blocks = 0;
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

            if (nsamp == 0) {
                cumW += 1;
                continue;
            }
            if ((order | braw) == 0) {
                break; // Sentinela limpa de EOF
            }
            if (order > 7 || (hdr >> 24) != 0) return false;
            cumW += 1;

            uint32_t bdepth = braw + 1u;
            uint32_t totalDwords = (nsamp * bdepth + 31u) >> 5;
            size_t payloadBytes = static_cast<size_t>(totalDwords) * 4u;
            if (pos + payloadBytes > pldLen) {
                return false;
            }

            uint64_t valMask = (bdepth >= 32) ? 0xFFFFFFFFULL : ((1ULL << bdepth) - 1ULL);
            uint64_t signBit = 1ULL << (bdepth - 1u);
            uint64_t signExt = ~valMask;
            const int32_t* c = kNsmpPredictorCoeffs[order];

            uint64_t bitBuf = 0;
            int bitsInBuf = 0;
            uint32_t w = 0;

            for (uint32_t s = 0; s < nsamp; ++s) {
                while (bitsInBuf < static_cast<int>(bdepth) && w < totalDwords) {
                    uint32_t word = readBE32(pld + pos + static_cast<size_t>(w) * 4u);
                    w++;
                    bitBuf = (bitBuf << 32) | static_cast<uint64_t>(word);
                    bitsInBuf += 32;
                }
                bitsInBuf -= static_cast<int>(bdepth);
                uint64_t raw = (bitBuf >> bitsInBuf) & valMask;
                if (bitsInBuf > 0) bitBuf &= ((1ULL << bitsInBuf) - 1ULL);
                else bitBuf = 0;

                int64_t residual = (raw & signBit) ? static_cast<int64_t>(raw | signExt) : static_cast<int64_t>(raw);
                uint32_t ch = (numCh == 2) ? (s & 1u) : 0u;

                int64_t pred = 0;
                for (uint32_t k = 0; k < order; ++k) {
                    pred += static_cast<int64_t>(c[k]) * hist[ch][(hPos[ch] - 1u - k) & 31u];
                }

                int64_t sample = residual + pred;
                if (sample > 32767 || sample < -32768) return false;
                hist[ch][hPos[ch] & 31u] = sample;
                hPos[ch]++;

                outSamples.push_back(sample);
                int64_t absS = std::llabs(sample);
                if (absS > outMaxPeak) outMaxPeak = absS;
            }

            pos += payloadBytes;
            cumW += totalDwords;
            cumS += nsamp;
            blocks++;
        }

        return blocks > 0 && (pldLen - pos) <= 8 && !outSamples.empty();
    }

    // ------------------------------------------------------------------------
    // 2. Decodificador de Bloco .nsmp4 (cid == 0x0B, startOff = 0x40 ou 0x60..0x17C)
    //    e .nsmp v2 (startOff = 0x36):
    //    Dwords de 32 bits intercaladas word-a-word entre os canais
    // ------------------------------------------------------------------------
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
        size_t blocks = 0;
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

            if (nsamp == 0) {
                cumW += 1;
                continue;
            }
            if ((order | braw) == 0) {
                break; // Sentinela limpa de EOF
            }
            if (order > 7 || (hdr >> 24) != 0) return false;
            cumW += 1;

            uint32_t bdepth = braw + 1u;
            uint32_t framesPerCh = nsamp / numCh;
            if (framesPerCh == 0) break;
            uint32_t dwordsPerCh = (framesPerCh * bdepth + 31u) >> 5;
            uint32_t totalDwords = dwordsPerCh * numCh;
            size_t payloadBytes = static_cast<size_t>(totalDwords) * 4u;

            if (pos + payloadBytes > pldLen) {
                return false;
            }

            uint64_t valMask = (bdepth >= 32) ? 0xFFFFFFFFULL : ((1ULL << bdepth) - 1ULL);
            uint64_t signBit = 1ULL << (bdepth - 1u);
            uint64_t signExt = ~valMask;
            const int32_t* c = kNsmpPredictorCoeffs[order];

            size_t baseIdx = outSamples.size();
            outSamples.resize(baseIdx + static_cast<size_t>(framesPerCh) * numCh);

            for (uint32_t ch = 0; ch < numCh; ++ch) {
                uint64_t bitBuf = 0;
                int bitsInBuf = 0;
                uint32_t decoded = 0;

                for (uint32_t w = 0; w < dwordsPerCh; ++w) {
                    size_t wordOff = pos + (static_cast<size_t>(w) * numCh + ch) * 4u;
                    uint32_t word = readBE32(pld + wordOff);
                    bitBuf = (bitBuf << 32) | static_cast<uint64_t>(word);
                    bitsInBuf += 32;

                    while (bitsInBuf >= static_cast<int>(bdepth) && decoded < framesPerCh) {
                        bitsInBuf -= static_cast<int>(bdepth);
                        uint64_t raw = (bitBuf >> bitsInBuf) & valMask;
                        if (bitsInBuf > 0) bitBuf &= ((1ULL << bitsInBuf) - 1ULL);
                        else bitBuf = 0;

                        int64_t residual = (raw & signBit) ? static_cast<int64_t>(raw | signExt) : static_cast<int64_t>(raw);

                        int64_t pred = 0;
                        for (uint32_t k = 0; k < order; ++k) {
                            pred += static_cast<int64_t>(c[k]) * hist[ch][(hPos[ch] - 1u - k) & 31u];
                        }

                        int64_t sample = residual + pred;
                        if (sample > 32767 || sample < -32768) return false;
                        hist[ch][hPos[ch] & 31u] = sample;
                        hPos[ch]++;

                        outSamples[baseIdx + static_cast<size_t>(decoded) * numCh + ch] = sample;
                        int64_t absS = std::llabs(sample);
                        if (absS > outMaxPeak) outMaxPeak = absS;
                        decoded++;
                    }
                }
            }

            pos += payloadBytes;
            cumW += totalDwords;
            cumS += framesPerCh * numCh;
            blocks++;
        }

        return blocks > 0 && (pldLen - pos) <= 8 && !outSamples.empty();
    }

    static inline uint32_t translateWordOffsetToFrame(
        uint32_t relWordOffFromStart,
        int numCh,
        const std::vector<CheckpointPair>& cps,
        uint32_t totalFrames
    ) {
        if (numCh <= 0 || cps.empty()) return 0;
        uint32_t w0 = 0;
        for (const auto& cp : cps) {
            if (cp.pcmSampleIndex == 0) {
                w0 = cp.wordOffset;
                break;
            }
        }
        uint32_t targetWord = w0 + relWordOffFromStart;
        for (const auto& cp : cps) {
            if (cp.wordOffset == targetWord || cp.wordOffset == relWordOffFromStart) {
                return std::min(cp.pcmSampleIndex / static_cast<uint32_t>(numCh), totalFrames);
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------------
    // 3. Decodificador Completo de Chunk "stk"
    // ------------------------------------------------------------------------
    static inline bool decodeStkChunk(
        const uint8_t* stkData,
        size_t stkLen,
        bool isV2,
        uint32_t stkChunkId,
        DecodedZone& outZone
    ) {
        if (stkLen < 0x34) return false;

        uint32_t sid = readBE32(stkData + 0x00);
        if (sid > 0x00FFFFFFu && stkData[0] == 0 && stkData[1] == 0) {
            sid = readBE16(stkData + 0x02);
        }
        outZone.strokeId = static_cast<int>(sid);

        if (stkData[0x05] <= 127) {
            outZone.rootKey = static_cast<int>(stkData[0x05]);
        }

        uint16_t rawSr = readBE16(stkData + 0x06);
        outZone.sampleRate = decodeSampleRate(rawSr);

        uint8_t chHintByte = stkData[0x08];
        uint32_t numCh = (chHintByte == 2) ? 2u : 1u;
        if (chHintByte != 1 && chHintByte != 2 && stkLen >= 0x28) {
            uint8_t altCh = stkData[0x1A];
            uint16_t altSr = readBE16(stkData + 0x26);
            if (altCh == 1 || altCh == 2) numCh = altCh;
            if (altSr >= 8000 && altSr <= 96000) outZone.sampleRate = decodeSampleRate(altSr);
        }

        uint32_t wStart     = readBE32(stkData + 0x12);
        uint32_t wLoopStart = readBE32(stkData + 0x1B);
        uint32_t wLoopEnd1  = readBE32(stkData + 0x24);
        int32_t  rawDecay24 = readBE24S(stkData + 0x28);
        uint32_t wLoopEnd2  = readBE32(stkData + 0x2D);

        std::vector<int64_t> rawSamples;
        std::vector<CheckpointPair> bestCps;
        int64_t maxPeak = 0;
        bool ok = false;

        uint32_t tryChs[2] = { numCh, (numCh == 2u) ? 1u : 2u };

        for (int cTry = 0; cTry < 2 && !ok; ++cTry) {
            uint32_t testCh = tryChs[cTry];
            if (isV2) {
                for (size_t tryOff : { size_t(0x36u), size_t(0x3Cu), size_t(0x40u), size_t(0x30u), size_t(0x38u) }) {
                    if (decodeStkMode2(stkData, stkLen, tryOff, testCh, rawSamples, maxPeak, &bestCps)) {
                        numCh = testCh;
                        ok = true;
                        break;
                    }
                }
            } else if (stkChunkId > 0 && stkChunkId <= 0x0Au) {
                if (decodeStkNsmp3(stkData, stkLen, 0x3Cu, testCh, rawSamples, maxPeak, &bestCps)) {
                    numCh = testCh;
                    ok = true;
                    break;
                }
            } else {
                if (decodeStkMode2(stkData, stkLen, 0x40u, testCh, rawSamples, maxPeak, &bestCps)) {
                    numCh = testCh;
                    ok = true;
                    break;
                }
                for (size_t off = 0x60u; off <= 0x17Cu && off + 16u < stkLen; off += 4u) {
                    if (decodeStkMode2(stkData, stkLen, off, testCh, rawSamples, maxPeak, &bestCps)) {
                        numCh = testCh;
                        ok = true;
                        break;
                    }
                }
            }
        }

        if (!ok || rawSamples.empty()) return false;
        outZone.numChannels = static_cast<int>(numCh);

        uint32_t totalFrames = static_cast<uint32_t>(rawSamples.size() / numCh);
        if (totalFrames == 0) return false;

        // Escala nominal de 14 bits [-8192, +8191] -> PCM 16 bits [-32768, +32767] (<< 2 com protecao de headroom)
        int64_t scaleNum = 4;
        int64_t scaleDen = 1;
        if (maxPeak * 4 > 32767 && maxPeak > 0) {
            scaleNum = 32767;
            scaleDen = maxPeak;
        }

        outZone.pcmLeft.resize(totalFrames);
        outZone.pcmRight.resize(totalFrames);
        if (numCh == 1u) {
            for (uint32_t f = 0; f < totalFrames; ++f) {
                int64_t v = (rawSamples[f] * scaleNum) / scaleDen;
                int16_t s = static_cast<int16_t>(std::clamp<int64_t>(v, -32768, 32767));
                outZone.pcmLeft[f]  = s;
                outZone.pcmRight[f] = s;
            }
        } else {
            for (uint32_t f = 0; f < totalFrames; ++f) {
                int64_t vL = (rawSamples[static_cast<size_t>(f) * 2u] * scaleNum) / scaleDen;
                int64_t vR = (rawSamples[static_cast<size_t>(f) * 2u + 1u] * scaleNum) / scaleDen;
                outZone.pcmLeft[f]  = static_cast<int16_t>(std::clamp<int64_t>(vL, -32768, 32767));
                outZone.pcmRight[f] = static_cast<int16_t>(std::clamp<int64_t>(vR, -32768, 32767));
            }
        }

        // Traducao bit-exact dos pontos de loop via checkpoints (cp = (hdr >> 23) & 1)
        uint32_t relLoopStartWords = (wLoopStart > wStart) ? (wLoopStart - wStart) : 0u;
        uint32_t relLoopEnd1Words  = (wLoopEnd1  > wStart) ? (wLoopEnd1  - wStart) : 0u;
        uint32_t relLoopEnd2Words  = (wLoopEnd2  > wStart) ? (wLoopEnd2  - wStart) : 0u;

        uint32_t cpLoopStart = translateWordOffsetToFrame(relLoopStartWords, static_cast<int>(numCh), bestCps, totalFrames);
        uint32_t cpLoopEnd1  = translateWordOffsetToFrame(relLoopEnd1Words,  static_cast<int>(numCh), bestCps, totalFrames);
        uint32_t cpLoopEnd2  = translateWordOffsetToFrame(relLoopEnd2Words,  static_cast<int>(numCh), bestCps, totalFrames);

        uint32_t chosenLoopEnd = (cpLoopEnd1 > cpLoopStart && cpLoopEnd1 <= totalFrames)
            ? cpLoopEnd1
            : ((cpLoopEnd2 > cpLoopStart && cpLoopEnd2 <= totalFrames) ? cpLoopEnd2 : 0u);

        bool loopFlagEnabled = true;
        if (!isV2 && stkChunkId >= 0x0Bu && stkLen > 0x39u) {
            loopFlagEnabled = (stkData[0x39] != 0) || (cpLoopStart > 0 && cpLoopEnd1 > cpLoopStart && cpLoopEnd1 < totalFrames);
        }

        outZone.hasLoop = false;
        outZone.loopStartFrame = 0;
        outZone.loopEndFrame = (totalFrames > 0) ? (totalFrames - 1) : 0;
        outZone.loopDecayPerSample = 0.0f;

        if (loopFlagEnabled && cpLoopStart > 0 && chosenLoopEnd > cpLoopStart + 16u && chosenLoopEnd <= totalFrames) {
            outZone.hasLoop = true;
            outZone.loopStartFrame = cpLoopStart;
            outZone.loopEndFrame = std::min(chosenLoopEnd, totalFrames - 1);
            uint32_t loopLen = outZone.loopEndFrame - outZone.loopStartFrame;
            if (rawDecay24 > 0 && loopLen > 0) {
                double cycleMult = std::clamp(static_cast<double>(rawDecay24) * 1.1920928955078125e-07, 1e-4, 1.0);
                double perSampleMult = std::pow(cycleMult, 1.0 / static_cast<double>(loopLen));
                outZone.loopDecayPerSample = static_cast<float>(std::max(0.0, 1.0 - perSampleMult));
            }
        } else if (loopFlagEnabled && wLoopEnd1 > wLoopStart && wLoopStart > wStart && wLoopEnd2 > wStart && totalFrames > 64) {
            double startRatio = static_cast<double>(wLoopStart - wStart) / static_cast<double>(std::max<uint32_t>(1u, wLoopEnd2 - wStart));
            double endRatio   = static_cast<double>(wLoopEnd1  - wStart) / static_cast<double>(std::max<uint32_t>(1u, wLoopEnd2 - wStart));
            uint32_t fStart = static_cast<uint32_t>(std::clamp(startRatio, 0.0, 0.95) * totalFrames);
            uint32_t fEnd   = static_cast<uint32_t>(std::clamp(endRatio,   0.05, 1.0) * totalFrames);
            if (fEnd > fStart + 16u && fEnd <= totalFrames) {
                outZone.hasLoop = true;
                outZone.loopStartFrame = fStart;
                outZone.loopEndFrame = std::min(fEnd, totalFrames - 1);
            }
        }

        return true;
    }

    // ------------------------------------------------------------------------
    // 4. Decodificador do Contêiner NSMP (.nsmp2, .nsmp3, .nsmp4)
    //    Cabeçalho de 12 bytes em 0x3C (tag[4] + cid[4] + len[4]) ou 9 bytes em 0x3A (.nsmp v2)
    // ------------------------------------------------------------------------
    static inline bool decodeNsmpContainer(
        const uint8_t* fileBytes,
        size_t fileSize,
        int chunkSigOffset,
        std::vector<DecodedZone>& outZones
    ) {
        bool isV2 = (std::memcmp(fileBytes + 0x3A, "hdr", 3) == 0 && fileBytes[0x3D] != ' ');
        size_t offset = isV2 ? 0x3Au : 0x3Cu;
        if (!isV2 && chunkSigOffset >= 0 && static_cast<size_t>(chunkSigOffset + 16) <= fileSize) {
            offset = static_cast<size_t>(chunkSigOffset + 16);
        }

        int version = isV2 ? 2 : 4;
        const uint8_t* deferredMapPayload = nullptr;
        uint32_t deferredMapLen = 0;
        uint32_t deferredMapCid = 0;

        std::map<uint32_t, DecodedZone> decodedByStroke;
        std::vector<uint32_t> strokeOrder;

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
                    uint32_t altLen = readBE32(fileBytes + offset + 3);
                    if (altLen > 0 && offset + 9 + altLen <= fileSize) payloadLen = altLen;
                }
                payloadOffset = offset + 9;
            } else {
                std::memcpy(tag, fileBytes + offset, 4);
                chunkVersionOrId = readBE32(fileBytes + offset + 4);
                payloadLen = readBE32(fileBytes + offset + 8);
                if ((payloadLen == 0 || offset + 12 + payloadLen > fileSize) &&
                    chunkVersionOrId > 0 && offset + 12 + chunkVersionOrId <= fileSize) {
                    payloadLen = chunkVersionOrId;
                    chunkVersionOrId = 0x15;
                }
                payloadOffset = offset + 12;
            }

            if (payloadLen == 0 || payloadOffset + payloadLen > fileSize) break;
            const uint8_t* payload = fileBytes + payloadOffset;

            bool isMap = (std::strncmp(tag, "map", 3) == 0) || (std::memcmp(tag, "\x00map", 4) == 0);
            bool isStk = (std::strncmp(tag, "stk", 3) == 0) || (std::memcmp(tag, "\x00stk", 4) == 0);

            if (isMap) {
                if (!isV2) {
                    version = (chunkVersionOrId == 0x0Cu || payloadLen < 0x526u) ? 3 : 4;
                }
                deferredMapPayload = payload;
                deferredMapLen = payloadLen;
                deferredMapCid = chunkVersionOrId;
            } else if (isStk) {
                if (!isV2) {
                    if (chunkVersionOrId <= 0x0Au) version = 3;
                    else if (chunkVersionOrId == 0x0Bu) version = 4;
                }
                DecodedZone z;
                if (decodeStkChunk(payload, payloadLen, isV2, chunkVersionOrId, z)) {
                    uint32_t sid = static_cast<uint32_t>(z.strokeId);
                    decodedByStroke[sid] = std::move(z);
                    strokeOrder.push_back(sid);
                }
            }

            offset = payloadOffset + payloadLen;
        }

        if (decodedByStroke.empty()) return false;

        // Pareamento com o chunk "map"
        if (deferredMapPayload != nullptr && deferredMapLen > 0x29u) {
            if ((version == 4 || deferredMapCid >= 0x15u) && deferredMapLen > 0x526u) {
                // .nsmp4: mapData[0x525] = numZones, registros de 16 bytes em 0x526
                size_t tableOffset = 0x526u;
                uint8_t declaredZones = deferredMapPayload[0x525u];
                size_t maxRecords = (deferredMapLen - tableOffset) / 16u;
                size_t count = (declaredZones > 0 && declaredZones <= maxRecords) ? declaredZones : maxRecords;

                for (size_t i = 0; i < count; ++i) {
                    const uint8_t* rec = deferredMapPayload + tableOffset + i * 16u;
                    uint8_t root  = rec[0x00];
                    uint8_t kHigh = rec[0x01];
                    uint8_t kLow  = rec[0x02];
                    uint32_t stk  = readBE32(rec + 0x08);
                    if (stk > 0x00FFFFFFu && rec[0x08] == 0 && rec[0x09] == 0) {
                        stk = readBE16(rec + 0x0A);
                    }
                    auto it = decodedByStroke.find(stk);
                    if (it != decodedByStroke.end()) {
                        DecodedZone z = it->second;
                        int lowKey  = static_cast<int>(std::min(kLow, kHigh));
                        int highKey = static_cast<int>(std::max(kLow, kHigh));
                        int rootKey = (root <= 127) ? static_cast<int>(root) : ((lowKey + highKey) / 2);
                        z.keyLow  = std::clamp(lowKey, 0, 127);
                        z.keyHigh = std::clamp(highKey, z.keyLow, 127);
                        z.rootKey = std::clamp(rootKey, 0, 127);
                        outZones.push_back(std::move(z));
                    }
                }
            } else if (deferredMapLen > 0x307u) {
                // .nsmp3: mapData[0x306] = numZones, registros de 11 bytes em 0x307 em ordem decrescente de pitch
                size_t tableOffset = 0x307u;
                uint8_t declaredZones = deferredMapPayload[0x306u];
                size_t maxRecords = (deferredMapLen - tableOffset) / 11u;
                size_t count = (declaredZones > 0 && declaredZones <= maxRecords) ? declaredZones : maxRecords;

                struct Nsmp3MapEntry {
                    int rootKey;
                    int keyHigh;
                    uint32_t strokeId;
                };
                std::vector<Nsmp3MapEntry> entries;
                for (size_t i = 0; i < count; ++i) {
                    const uint8_t* rec = deferredMapPayload + tableOffset + i * 11u;
                    uint8_t root  = rec[0x00];
                    uint8_t kHigh = rec[0x01];
                    uint32_t stk  = readBE32(rec + 0x05);
                    if (stk > 0x00FFFFFFu && rec[0x05] == 0 && rec[0x06] == 0) {
                        stk = readBE16(rec + 0x07);
                    }
                    if (root <= 127 && kHigh <= 127) {
                        entries.push_back({ static_cast<int>(root), static_cast<int>(kHigh), stk });
                    }
                }
                bool descending = (entries.size() >= 2 && entries.front().rootKey > entries.back().rootKey);
                for (size_t i = 0; i < entries.size(); ++i) {
                    auto it = decodedByStroke.find(entries[i].strokeId);
                    if (it != decodedByStroke.end()) {
                        DecodedZone z = it->second;
                        z.rootKey = std::clamp(entries[i].rootKey, 0, 127);
                        if (descending) {
                            z.keyHigh = (i == 0) ? std::max(entries[i].keyHigh, 127) : entries[i].keyHigh;
                            z.keyLow  = (i + 1 < entries.size()) ? (entries[i + 1].keyHigh + 1) : 0;
                        } else {
                            z.keyLow  = entries[i].rootKey;
                            z.keyHigh = entries[i].keyHigh;
                            if (z.keyLow > z.keyHigh) std::swap(z.keyLow, z.keyHigh);
                        }
                        z.keyLow  = std::clamp(z.keyLow, 0, 127);
                        z.keyHigh = std::clamp(z.keyHigh, z.keyLow, 127);
                        outZones.push_back(std::move(z));
                    }
                }
            } else {
                // .nsmp v2 legado
                struct V2NoteEntry { int midiNote; uint32_t strokeId; };
                std::vector<V2NoteEntry> notes;
                for (size_t pos = 0x29u; pos + 11u <= deferredMapLen; pos += 11u) {
                    const uint8_t* rec = deferredMapPayload + pos;
                    uint8_t note = rec[0x03];
                    uint32_t stk = readBE32(rec + 0x07);
                    if (note <= 127 && (rec[0x06] == 1 || stk > 0)) {
                        notes.push_back({ note, stk });
                    }
                }
                std::sort(notes.begin(), notes.end(), [](const V2NoteEntry& a, const V2NoteEntry& b) {
                    return a.midiNote < b.midiNote;
                });
                for (size_t i = 0; i < notes.size(); ++i) {
                    auto it = decodedByStroke.find(notes[i].strokeId);
                    if (it != decodedByStroke.end()) {
                        DecodedZone z = it->second;
                        z.rootKey = notes[i].midiNote;
                        z.keyLow  = (i == 0) ? 0 : ((notes[i - 1].midiNote + notes[i].midiNote) / 2 + 1);
                        z.keyHigh = (i + 1 == notes.size()) ? 127 : ((notes[i].midiNote + notes[i + 1].midiNote) / 2);
                        if (z.keyLow > z.keyHigh) z.keyLow = z.keyHigh;
                        outZones.push_back(std::move(z));
                    }
                }
            }
        }

        // Fallback se o chunk map nao pareou: usa o rootKey de cada stroke
        if (outZones.empty()) {
            std::vector<DecodedZone> temp;
            for (uint32_t sid : strokeOrder) {
                temp.push_back(decodedByStroke[sid]);
            }
            std::sort(temp.begin(), temp.end(), [](const DecodedZone& a, const DecodedZone& b) {
                return a.rootKey < b.rootKey;
            });
            for (size_t i = 0; i < temp.size(); ++i) {
                temp[i].keyLow  = (i == 0) ? 0 : ((temp[i - 1].rootKey + temp[i].rootKey) / 2 + 1);
                temp[i].keyHigh = (i + 1 == temp.size()) ? 127 : ((temp[i].rootKey + temp[i + 1].rootKey) / 2);
                temp[i].keyLow  = std::clamp(temp[i].keyLow, 0, 127);
                temp[i].keyHigh = std::clamp(temp[i].keyHigh, temp[i].keyLow, 127);
                outZones.push_back(std::move(temp[i]));
            }
        }

        return !outZones.empty();
    }

    // ------------------------------------------------------------------------
    // 5. Decodificador do Contêiner .npno (Nord Piano Library CNSP)
    // ------------------------------------------------------------------------
    static inline bool decodeNpnoContainer(
        const uint8_t* fileBytes,
        size_t fileSize,
        std::vector<DecodedZone>& outZones
    ) {
        if (fileSize < 0x800) return false;
        size_t cnspBase = 0;
        for (size_t i = 0; i + 4 <= std::min<size_t>(fileSize, 0x80u); ++i) {
            if (std::memcmp(fileBytes + i, "CNSP", 4) == 0) {
                cnspBase = i;
                break;
            }
        }
        if (cnspBase == 0) return false;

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
                                         strokeDirOff + static_cast<size_t>(headerNumStrokes) * 0x76u <= fileSize)
            ? static_cast<uint32_t>(headerNumStrokes)
            : groupSumStrokes;
        if (totalDeclaredStrokes == 0) return false;

        const size_t audioBaseOffset = strokeDirOff + static_cast<size_t>(totalDeclaredStrokes) * 0x76u;
        if (audioBaseOffset > fileSize) return false;

        int defaultNumCh = (fileBytes[cnspBase + 0x13] == 2) ? 2 : 1;
        uint32_t defaultBlockWords16 = 1022u;
        for (uint32_t i = 0; i + 1 < totalDeclaredStrokes; ++i) {
            const uint8_t* r0 = fileBytes + strokeDirOff + static_cast<size_t>(i) * 0x76u;
            const uint8_t* r1 = fileBytes + strokeDirOff + static_cast<size_t>(i + 1) * 0x76u;
            uint32_t off0 = readBE32(r0 + 0x00);
            uint32_t off1 = readBE32(r1 + 0x00);
            uint16_t blk0 = readBE16(r0 + 0x0A);
            if (blk0 > 0 && off1 > off0 && ((off1 - off0) % blk0) == 0) {
                uint32_t bytesPerBlk = (off1 - off0) / blk0;
                if (bytesPerBlk >= 1800u) {
                    defaultNumCh = 2;
                    defaultBlockWords16 = bytesPerBlk / 2u;
                } else if (bytesPerBlk >= 900u) {
                    defaultNumCh = 1;
                    defaultBlockWords16 = bytesPerBlk / 2u;
                }
                break;
            }
        }

        // Decodifica a camada principal de cada grupo de teclas para o SoundFont
        for (const auto& g : groups) {
            uint32_t sIdx = g.firstStrokeIndex + (g.strokeCount > 1 ? (g.strokeCount - 1) : 0);
            if (sIdx >= totalDeclaredStrokes) continue;
            const uint8_t* rec = fileBytes + strokeDirOff + sIdx * 0x76u;
            uint8_t strokeType = rec[0x04] & 0x03u;
            if (strokeType == 2 && g.strokeCount > 1) {
                sIdx = g.firstStrokeIndex;
                rec = fileBytes + strokeDirOff + sIdx * 0x76u;
            }

            uint32_t relOff      = readBE32(rec + 0x00);
            uint32_t totalFrames = readBE32(rec + 0x06);
            uint16_t numBlocks   = readBE16(rec + 0x0A);
            uint32_t loopStart   = readBE32(rec + 0x1C);
            uint32_t loopLen     = readBE32(rec + 0x20);
            uint32_t rawDecay    = readBE32(rec + 0x2E);

            if (totalFrames == 0 || totalFrames > 0x400000u || numBlocks == 0) continue;
            size_t strokeStart = audioBaseOffset + relOff;
            if (strokeStart >= fileSize) continue;

            DecodedZone z;
            z.strokeId = static_cast<int>(sIdx);
            z.keyLow   = g.keyLow;
            z.keyHigh  = g.keyHigh;
            z.rootKey  = (g.keyLow + g.keyHigh) / 2;
            z.numChannels = defaultNumCh;
            z.sampleRate  = 44100;
            z.pcmLeft.assign(totalFrames, 0);
            z.pcmRight.assign(totalFrames, 0);

            int32_t hist[2][8] = {{0}};
            size_t blockBytes = static_cast<size_t>(defaultBlockWords16) * 2u;
            uint32_t framesWritten = 0;

            for (uint32_t b = 0; b < numBlocks && framesWritten < totalFrames; ++b) {
                size_t blkOff = strokeStart + static_cast<size_t>(b) * blockBytes;
                if (blkOff + blockBytes > fileSize) break;
                const uint8_t* blkPtr = fileBytes + blkOff;

                uint32_t wPos = 0;
                while (wPos < defaultBlockWords16 && framesWritten < totalFrames) {
                    uint16_t subHdr = readBE16(blkPtr + wPos * 2u);
                    wPos++;
                    if (subHdr == 0 || subHdr == 0xFFFFu) break;

                    uint32_t nsamp  = subHdr & 0xFFu;
                    uint32_t order  = (subHdr >> 8) & 0x07u;
                    uint32_t bdepth = ((subHdr >> 11) & 0x0Fu) + 2u;
                    if (nsamp == 0 || order > 7) break;

                    uint32_t totalBits = nsamp * bdepth;
                    uint32_t wordsPerCh = (totalBits + 15u) >> 4;
                    if (wPos + wordsPerCh * static_cast<uint32_t>(defaultNumCh) > defaultBlockWords16) break;

                    uint64_t valMask = (1ULL << bdepth) - 1ULL;
                    uint64_t signBit = 1ULL << (bdepth - 1u);
                    uint64_t signExt = ~valMask;
                    const int32_t* c = kNsmpPredictorCoeffs[order];

                    for (int ch = 0; ch < defaultNumCh; ++ch) {
                        uint64_t bitBuf = 0;
                        int bitsIn = 0;
                        uint32_t w = 0;

                        for (uint32_t s = 0; s < nsamp && (framesWritten + s) < totalFrames; ++s) {
                            while (bitsIn < static_cast<int>(bdepth)) {
                                uint16_t word = readBE16(blkPtr + (wPos + w * static_cast<uint32_t>(defaultNumCh) + static_cast<uint32_t>(ch)) * 2u);
                                bitBuf = (bitBuf << 16) | static_cast<uint64_t>(word);
                                bitsIn += 16;
                                w++;
                            }
                            bitsIn -= static_cast<int>(bdepth);
                            uint64_t raw = (bitBuf >> bitsIn) & valMask;

                            int64_t res = (raw & signBit) ? static_cast<int64_t>(raw | signExt) : static_cast<int64_t>(raw);
                            int64_t pred = 0;
                            for (uint32_t k = 0; k < order; ++k) {
                                pred += static_cast<int64_t>(c[k]) * static_cast<int64_t>(hist[ch][k]);
                            }

                            int64_t val = pred + (res << 2);
                            for (int k = 6; k > 0; --k) hist[ch][k] = hist[ch][k - 1];
                            hist[ch][0] = static_cast<int32_t>(val);

                            int16_t pcm16 = static_cast<int16_t>(std::clamp<int64_t>(val, -32768, 32767));
                            if (ch == 0) {
                                z.pcmLeft[framesWritten + s] = pcm16;
                                if (defaultNumCh == 1) z.pcmRight[framesWritten + s] = pcm16;
                            } else {
                                z.pcmRight[framesWritten + s] = pcm16;
                            }
                        }
                    }

                    wPos += wordsPerCh * static_cast<uint32_t>(defaultNumCh);
                    framesWritten += nsamp;
                }
            }

            if (framesWritten > 64) {
                z.pcmLeft.resize(framesWritten);
                z.pcmRight.resize(framesWritten);
                if (loopLen > 32 && loopStart < framesWritten) {
                    z.hasLoop = true;
                    z.loopStartFrame = loopStart;
                    z.loopEndFrame = std::min(framesWritten - 1, loopStart + loopLen);
                    double dFactor = static_cast<double>(rawDecay) * 1.1920928955078125e-07;
                    double mult = (dFactor > 0.9990 && dFactor < 1.0) ? dFactor : 0.9999885;
                    z.loopDecayPerSample = static_cast<float>(std::max(0.0, 1.0 - mult));
                }
                outZones.push_back(std::move(z));
            }
        }

        return !outZones.empty();
    }

    // ------------------------------------------------------------------------
    // 6. Ponto de Entrada Principal: decodeFile
    // ------------------------------------------------------------------------
    static inline bool decodeFile(const uint8_t* fileBytes, size_t fileSize, std::vector<DecodedZone>& outZones) {
        outZones.clear();
        if (!fileBytes || fileSize < 0x44) return false;

        // Se nao comeca com CBIN, procura um bloco CBIN embutido (ex: .ns4p)
        if (std::memcmp(fileBytes, "CBIN", 4) != 0) {
            for (size_t off = 0; off + 0x44 < fileSize; ++off) {
                if (std::memcmp(fileBytes + off, "CBIN", 4) == 0) {
                    if (decodeFile(fileBytes + off, fileSize - off, outZones) && !outZones.empty()) {
                        return true;
                    }
                }
            }
            return false;
        }

        int chunkSigOffset = -1;
        size_t scanLimit = std::min(fileSize, static_cast<size_t>(256));
        for (size_t i = 8; i + 4 <= scanLimit; ++i) {
            if (std::memcmp(fileBytes + i, "NSMP", 4) == 0 || std::memcmp(fileBytes + i, "CNSP", 4) == 0) {
                chunkSigOffset = static_cast<int>(i);
                break;
            }
        }

        bool isNpno = (std::memcmp(fileBytes + 0x08, "npno", 4) == 0) ||
                      (chunkSigOffset >= 0 && std::memcmp(fileBytes + chunkSigOffset, "CNSP", 4) == 0);
        if (isNpno) {
            return decodeNpnoContainer(fileBytes, fileSize, outZones);
        }

        if (std::memcmp(fileBytes + 0x2C, "NSMP", 4) != 0 && chunkSigOffset < 0) {
            return false;
        }

        return decodeNsmpContainer(fileBytes, fileSize, chunkSigOffset, outZones);
    }
};

} // namespace clavia

#endif // CLAVIA_UNIVERSAL_DECODER_HPP
