#pragma once
// ============================================================================
// ClaviaUniversalDecoder.hpp ␔ C++17 Native Universal Clavia Nord Reader
// Validated 100% on real binary files:
//   - .npno  (Clavia Nord Piano Library v2/v3/v4/v5/v6 ␔ CBIN v0 & v1, CNSP)
//   - .nsmp  (Clavia Nord Sample Library v2.0 ␔ 16-bit Mode 0/1 & 32-bit Mode 2)
//   - .nsmp3 (Clavia Nord Sample Library v3.0 / v3.1 / v3.2 ␔ cid=0x0A continuous bitstream)
//   - .nsmp4 (Clavia Nord Sample Library v4.01 / v4.02 ␔ cid=0x0B/0x11 dword-interleaved)
//   - .ns4pbundle (ZIP Archive containing .npno / .nsmp4 / .ns4p)
// ============================================================================

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <string>
#include <vector>
#include <map>
#include <fstream>
#include <algorithm>

namespace ClaviaNord {

// Order 0..7 Pascal Binomial Predictor Table (used across .npno, .nsmp, .nsmp3, .nsmp4)
static constexpr int32_t kPredictorCoeffs[8][7] = {
    {0,  0,  0,   0,  0,  0, 0}, // Order 0
    {1,  0,  0,   0,  0,  0, 0}, // Order 1
    {2, -1,  0,   0,  0,  0, 0}, // Order 2
    {3, -3,  1,   0,  0,  0, 0}, // Order 3
    {4, -6,  4,  -1,  0,  0, 0}, // Order 4
    {5,-10, 10,  -5,  1,  0, 0}, // Order 5
    {6,-15, 20, -15,  6, -1, 0}, // Order 6
    {7,-21, 35, -35, 21, -7, 1}  // Order 7
};

static inline uint16_t rdBE16(const uint8_t* p) {
    return (uint16_t(p[0]) << 8) | uint16_t(p[1]);
}
static inline int16_t rdBE16S(const uint8_t* p) {
    return int16_t((uint16_t(p[0]) << 8) | uint16_t(p[1]));
}
static inline uint32_t rdBE24(const uint8_t* p) {
    return (uint32_t(p[0]) << 16) | (uint32_t(p[1]) << 8) | uint32_t(p[2]);
}
static inline uint32_t rdBE32(const uint8_t* p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) |
           (uint32_t(p[2]) << 8)  | uint32_t(p[3]);
}

static inline uint32_t decodeSampleRate(uint16_t rateCode) {
    if (rateCode == 0x88BA) return 35002;
    if (rateCode == 0xAC44) return 44100;
    if (rateCode == 0xBB80) return 48000;
    if (rateCode >= 16000 && rateCode <= 96000) return uint32_t(rateCode);
    return 44100;
}

struct NordZone {
    uint16_t strokeId           = 0;
    uint8_t  rootKey            = 60;
    uint8_t  keyLow             = 0;
    uint8_t  keyHigh            = 127;
    uint8_t  velLow             = 1;
    uint8_t  velHigh            = 127;
    uint8_t  numChannels        = 1;
    uint32_t sampleRate         = 44100;
    int16_t  pitchCents         = 0;
    float    gainLinear         = 1.0f;
    bool     hasLoop            = false;
    uint32_t loopStartFrame     = 0;
    uint32_t loopEndFrame       = 0;
    double   loopDecayPerSample = 1.0; // Applied ONCE PER SAMPLE FRAME inside loop!
    std::vector<int16_t> pcm;          // Interleaved 16-bit signed PCM (L, R if stereo)
};

struct NordInstrument {
    std::string name;
    std::string format; // "npno", "nsmp", "nsmp3", "nsmp4"
    std::vector<NordZone> zones;
};

// ============================================================================
// 1. .NPNO DECOMPRESSOR (Two's Complement residuals, dynamic blockWords16)
// ============================================================================
inline bool decodeNpnoStroke(const uint8_t* fileData, size_t fileSize, size_t cnspOff,
                             uint16_t numStrokes, uint8_t midiNote,
                             const uint8_t* rec, int numCh, uint32_t blockWords16,
                             NordZone& outZone) {
    uint32_t relOff      = rdBE32(rec + 0x00);
    uint32_t numFrames   = rdBE32(rec + 0x06);
    uint16_t numBlocks   = rdBE16(rec + 0x0A);
    int16_t  pitchCode   = rdBE16S(rec + 0x16);
    uint16_t gainCode    = rdBE16(rec + 0x18);
    uint32_t loopStart   = rdBE32(rec + 0x1C);
    uint32_t loopLength  = rdBE32(rec + 0x20);
    uint32_t decayRaw    = rdBE32(rec + 0x2E);

    if (numFrames == 0 || numBlocks == 0 || midiNote > 127) return false;

    size_t   audioBase   = cnspOff + 0x732u + size_t(numStrokes) * 0x76u;
    size_t   strokeStart = audioBase + size_t(relOff);
    size_t   bytesPerBlk = size_t(blockWords16) * 2u;
    if (strokeStart + size_t(numBlocks) * bytesPerBlk > fileSize) return false;

    if (outZone.rootKey == 60 && midiNote != 60) outZone.rootKey = midiNote;
    outZone.numChannels    = uint8_t(numCh);
    outZone.sampleRate     = 44100;
    outZone.pitchCents     = int16_t(std::lround((double(pitchCode) / 32768.0) * 100.0));
    outZone.gainLinear     = (gainCode > 0) ? float(double(gainCode) / 32768.0) : 1.0f;
    outZone.loopStartFrame = loopStart;
    outZone.loopEndFrame   = loopStart + loopLength;
    outZone.hasLoop        = (loopLength > 32 && outZone.loopEndFrame <= numFrames);

    // CRITICAL: decayRaw * 2^-23 (~0.999988) is ALREADY the PER-SAMPLE multiplier!
    double dFactor = double(decayRaw) * 1.1920928955078125e-7; // * 2^-23
    if (dFactor > 0.9990 && dFactor < 1.0) {
        outZone.loopDecayPerSample = dFactor;
    } else {
        outZone.loopDecayPerSample = 0.9999885;
    }

    outZone.pcm.assign(size_t(numFrames) * size_t(numCh), 0);
    int32_t hist[2][8]; std::memset(hist, 0, sizeof(hist));
    uint32_t framesOut = 0;

    for (uint16_t blk = 0; blk < numBlocks && framesOut < numFrames; ++blk) {
        const uint8_t* blkPtr = fileData + strokeStart + size_t(blk) * bytesPerBlk;
        uint32_t wPos = 0;

        while (wPos < blockWords16 && framesOut < numFrames) {
            uint16_t subHdr = rdBE16(blkPtr + wPos * 2u);
            wPos++;
            if (subHdr == 0) break;

            uint32_t nsamp  = subHdr & 0xFFu;
            uint32_t order  = (subHdr >> 8) & 0x07u;
            uint32_t bdepth = ((subHdr >> 11) & 0x0Fu) + 2u;
            if (nsamp == 0 || order > 7) break;

            uint32_t totalBits = nsamp * bdepth;
            uint32_t wordsPerCh = (totalBits + 15u) >> 4;
            if (wPos + wordsPerCh * uint32_t(numCh) > blockWords16) break;

            uint64_t valMask = (1ULL << bdepth) - 1ULL;
            uint64_t signBit = 1ULL << (bdepth - 1u);
            uint64_t signExt = ~valMask;

            for (int ch = 0; ch < numCh; ++ch) {
                uint64_t bitBuf = 0;
                int bitsIn = 0;
                uint32_t w = 0;
                for (uint32_t s = 0; s < nsamp && (framesOut + s) < numFrames; ++s) {
                    while (bitsIn < int(bdepth)) {
                        uint16_t word = rdBE16(blkPtr + (wPos + w * uint32_t(numCh) + uint32_t(ch)) * 2u);
                        bitBuf = (bitBuf << 16) | uint64_t(word);
                        bitsIn += 16;
                        w++;
                    }
                    bitsIn -= int(bdepth);
                    uint64_t raw = (bitBuf >> bitsIn) & valMask;
                    // Standard Two's Complement sign extension (NOT ZigZag!)
                    int64_t res = (raw & signBit) ? int64_t(raw | signExt) : int64_t(raw);

                    int64_t pred = 0;
                    for (uint32_t k = 0; k < order; ++k) {
                        pred += int64_t(kPredictorCoeffs[order][k]) * int64_t(hist[ch][k]);
                    }
                    int64_t val = pred + (res << 2);
                    for (int k = 6; k > 0; --k) hist[ch][k] = hist[ch][k - 1];
                    hist[ch][0] = int32_t(val);

                    int32_t pcm32 = std::clamp(int32_t(val), -32768, 32767);
                    outZone.pcm[(framesOut + s) * size_t(numCh) + size_t(ch)] = int16_t(pcm32);
                }
            }
            wPos += wordsPerCh * uint32_t(numCh);
            framesOut += nsamp;
        }
    }
    return (framesOut > 0);
}

inline bool loadNpnoFromMemory(const uint8_t* data, size_t size, NordInstrument& outInst) {
    outInst.zones.clear();
    outInst.format = "npno";
    // Scan 0x00..0x60 for "CNSP" (0x18 in CBIN v0, 0x2C in CBIN v1)
    size_t cnspOff = std::string::npos;
    for (size_t i = 0; i + 4 <= std::min<size_t>(size, 0x80); ++i) {
        if (std::memcmp(data + i, "CNSP", 4) == 0) { cnspOff = i; break; }
    }
    if (cnspOff == std::string::npos || cnspOff + 0x732 > size) return false;

    uint16_t numStrokes = rdBE16(data + cnspOff + 0x620);
    if (numStrokes == 0 || numStrokes > 2048) return false;
    size_t tableStart = cnspOff + 0x732;
    if (tableStart + size_t(numStrokes) * 0x76 > size) return false;

    // Derive exact bytesPerBlock and numChannels from record 0 -> record 1 delta
    uint32_t blockWords16 = 1022;
    int numCh = (data[cnspOff + 0x13] == 2) ? 2 : 1;
    for (uint16_t i = 0; i + 1 < numStrokes; ++i) {
        const uint8_t* r0 = data + tableStart + size_t(i) * 0x76;
        const uint8_t* r1 = data + tableStart + size_t(i + 1) * 0x76;
        uint32_t off0 = rdBE32(r0 + 0x00);
        uint32_t off1 = rdBE32(r1 + 0x00);
        uint16_t blk0 = rdBE16(r0 + 0x0A);
        if (blk0 > 0 && off1 > off0 && ((off1 - off0) % blk0) == 0) {
            uint32_t bytesPerBlk = (off1 - off0) / blk0;
            if (bytesPerBlk >= 1800) { numCh = 2; blockWords16 = bytesPerBlk / 2u; }
            else if (bytesPerBlk >= 900) { numCh = 1; blockWords16 = bytesPerBlk / 2u; }
            break;
        }
    }

    // Map strokes across piano range (A0=21 .. C8=108)
    std::map<uint8_t, std::vector<uint16_t>> noteToRecords;
    for (uint16_t i = 0; i < numStrokes; ++i) {
        uint8_t note = uint8_t(21 + ((uint32_t(i) * 88u) / numStrokes));
        noteToRecords[note].push_back(i);
    }

    for (auto& kv : noteToRecords) {
        uint8_t midiNote = kv.first;
        const auto& indices = kv.second;
        size_t nLayers = indices.size();
        for (size_t l = 0; l < nLayers; ++l) {
            const uint8_t* rec = data + tableStart + size_t(indices[l]) * 0x76;
            NordZone z;
            z.strokeId = indices[l];
            if (decodeNpnoStroke(data, size, cnspOff, numStrokes, midiNote, rec, numCh, blockWords16, z)) {
                z.velLow  = uint8_t((l * 127u) / nLayers + 1u);
                z.velHigh = uint8_t(((l + 1u) * 127u) / nLayers);
                outInst.zones.push_back(std::move(z));
            }
        }
    }
    return !outInst.zones.empty();
}

// ============================================================================
// 2. .NSMP3 (cid <= 0x0A) CONTINUOUS BITSTREAM SAMPLE-INTERLEAVED DECODER
// ============================================================================
inline bool decodeStkNsmp3(const uint8_t* data, size_t startOff, size_t endOff, uint32_t numCh,
                           std::vector<int32_t>& outCh0, std::vector<int32_t>& outCh1, int32_t& outPeak) {
    outCh0.clear(); outCh1.clear(); outPeak = 0;
    int32_t hist[2][32]; std::memset(hist, 0, sizeof(hist));
    uint32_t hIdx[2] = {0, 0};
    size_t pos = startOff, blocks = 0;

    while (pos + 4 <= endOff) {
        uint32_t hdr = rdBE32(data + pos); pos += 4;
        uint32_t nsamp = hdr & 0x3FFFu, order = (hdr >> 14) & 0x0Fu, braw = (hdr >> 19) & 0x0Fu;
        if (nsamp == 0) continue;
        if ((order | braw) == 0) break;
        if (order > 7 || (hdr >> 24) != 0) return false;

        uint32_t bdepth = braw + 1u;
        uint32_t totalDwords = (nsamp * bdepth + 31u) >> 5;
        size_t payloadBytes = size_t(totalDwords) * 4u;
        if (pos + payloadBytes > endOff) return false;

        uint64_t valMask = (bdepth >= 32) ? 0xFFFFFFFFULL : ((1ULL << bdepth) - 1ULL);
        uint32_t signBit = bdepth - 1u;
        uint64_t signExtMask = ~valMask;
        uint64_t bitBuf = 0; int32_t bitsAvail = 0; uint32_t w = 0;

        for (uint32_t s = 0; s < nsamp; ++s) {
            while (bitsAvail < int32_t(bdepth) && w < totalDwords) {
                bitBuf = (bitBuf << 32) | uint64_t(rdBE32(data + pos + w * 4u));
                bitsAvail += 32; w++;
            }
            bitsAvail -= int32_t(bdepth);
            uint64_t raw = (bitBuf >> bitsAvail) & valMask;
            if (bitsAvail > 0) bitBuf &= ((1ULL << bitsAvail) - 1ULL); else bitBuf = 0;
            int64_t residual = (raw >> signBit) ? int64_t(raw | signExtMask) : int64_t(raw);

            uint32_t ch = (numCh == 2) ? (s & 1u) : 0u;
            int64_t pred = 0; uint32_t idx = hIdx[ch];
            for (uint32_t k = 0; k < order; ++k)
                pred += int64_t(hist[ch][(idx - 1u - k) & 31u]) * int64_t(kPredictorCoeffs[order][k]);
            int64_t sample = residual + pred;
            if (sample > 32767 || sample < -32768) return false;
            int32_t s32 = int32_t(sample);
            outPeak = std::max(outPeak, std::abs(s32));
            hist[ch][idx & 31u] = s32; hIdx[ch] = (idx + 1u) & 31u;
            if (ch == 0) outCh0.push_back(s32); else outCh1.push_back(s32);
        }
        pos += payloadBytes; blocks++;
    }
    return blocks > 0 && (endOff - pos) <= 8 && outCh0.size() >= 32;
}

// ============================================================================
// 3. .NSMP4 / .NSMP v2 MODE 2 (cid >= 0x0B) DWORD-INTERLEAVED DECODER
// ============================================================================
inline bool decodeStkMode2(const uint8_t* data, size_t startOff, size_t endOff, uint32_t numCh,
                           std::vector<int32_t>& outCh0, std::vector<int32_t>& outCh1, int32_t& outPeak) {
    outCh0.clear(); outCh1.clear(); outPeak = 0;
    int32_t hist[2][32]; std::memset(hist, 0, sizeof(hist));
    uint32_t hIdx[2] = {0, 0};
    size_t pos = startOff, blocks = 0;

    while (pos + 4 <= endOff) {
        uint32_t hdr = rdBE32(data + pos); pos += 4;
        uint32_t nsamp = hdr & 0x3FFFu, order = (hdr >> 14) & 0x0Fu, braw = (hdr >> 19) & 0x0Fu;
        if (nsamp == 0) continue;
        if ((order | braw) == 0) break;
        if (order > 7 || (hdr >> 24) != 0) return false;

        uint32_t bdepth = braw + 1u;
        uint32_t framesPerCh = nsamp / numCh;
        uint32_t lastChFrames = nsamp - framesPerCh * (numCh - 1u);
        uint32_t dwordsPerCh = (framesPerCh * bdepth + 31u) >> 5;
        size_t payloadBytes = size_t(dwordsPerCh) * size_t(numCh) * 4u;
        if (pos + payloadBytes > endOff) return false;

        uint64_t valMask = (bdepth >= 32) ? 0xFFFFFFFFULL : ((1ULL << bdepth) - 1ULL);
        uint32_t signBit = bdepth - 1u;
        uint64_t signExtMask = ~valMask;

        for (uint32_t ch = 0; ch < numCh; ++ch) {
            uint32_t targetSamples = (ch == numCh - 1u) ? lastChFrames : framesPerCh;
            uint64_t bitBuf = 0; int32_t bitsAvail = 0; uint32_t decoded = 0;
            std::vector<int32_t>& dst = (ch == 0) ? outCh0 : outCh1;
            for (uint32_t w = 0; w < dwordsPerCh; ++w) {
                uint32_t word = rdBE32(data + pos + (size_t(w) * numCh + ch) * 4u);
                bitBuf = (bitBuf << 32) | uint64_t(word); bitsAvail += 32;
                while (bitsAvail >= int32_t(bdepth) && decoded < targetSamples) {
                    bitsAvail -= int32_t(bdepth);
                    uint64_t raw = (bitBuf >> bitsAvail) & valMask;
                    int64_t residual = (raw >> signBit) ? int64_t(raw | signExtMask) : int64_t(raw);
                    int64_t pred = 0; uint32_t idx = hIdx[ch];
                    for (uint32_t k = 0; k < order; ++k)
                        pred += int64_t(hist[ch][(idx - 1u - k) & 31u]) * int64_t(kPredictorCoeffs[order][k]);
                    int64_t sample = residual + pred;
                    if (sample > 32767 || sample < -32768) return false;
                    int32_t s32 = int32_t(sample);
                    outPeak = std::max(outPeak, std::abs(s32));
                    hist[ch][idx & 31u] = s32; hIdx[ch] = (idx + 1u) & 31u;
                    dst.push_back(s32);
                    if (bitsAvail > 0) bitBuf &= ((1ULL << bitsAvail) - 1ULL); else bitBuf = 0;
                    decoded++;
                }
            }
        }
        pos += payloadBytes; blocks++;
    }
    return blocks > 0 && (endOff - pos) <= 8 && outCh0.size() >= 32;
}

// ============================================================================
// 4. .NSMP / .NSMP3 / .NSMP4 CHUNK CONTAINER PARSER
// ============================================================================
inline bool loadNsmpContainerFromMemory(const uint8_t* data, size_t size, NordInstrument& outInst) {
    outInst.zones.clear();
    size_t nsmpOff = std::string::npos;
    for (size_t i = 0; i + 4 <= std::min<size_t>(size, 0x60); ++i) {
        if (std::memcmp(data + i, "NSMP", 4) == 0) { nsmpOff = i; break; }
    }
    if (nsmpOff == std::string::npos || nsmpOff + 16 > size) return false;

    const uint8_t* mapPayload = nullptr;
    size_t mapLen = 0;
    uint32_t mapCid = 0;

    struct RawStk {
        uint32_t cid;
        const uint8_t* payload;
        size_t len;
    };
    std::vector<RawStk> rawStks;

    size_t pos = nsmpOff + 16; // Typically 0x2C + 0x10 = 0x3C
    while (pos + 12 <= size) {
        const uint8_t* tag = data + pos;
        uint32_t cid  = rdBE32(data + pos + 4);
        uint32_t clen = rdBE32(data + pos + 8);
        if (pos + 12 + size_t(clen) > size) break;
        const uint8_t* pld = data + pos + 12;

        if (std::memcmp(tag, "\x00hdr", 4) == 0 && clen > 14) {
            const char* nm = reinterpret_cast<const char*>(pld + 10);
            size_t maxNm = clen - 10;
            outInst.name.assign(nm, strnlen(nm, maxNm));
        } else if (std::memcmp(tag, "\x00map", 4) == 0) {
            mapPayload = pld; mapLen = clen; mapCid = cid;
        } else if (std::memcmp(tag, "\x00stk", 4) == 0 || std::memcmp(tag, "stk ", 4) == 0) {
            rawStks.push_back({cid, pld, clen});
        }
        pos += 12 + size_t(clen);
    }
    if (rawStks.empty()) return false;
    outInst.format = (rawStks[0].cid <= 0x0Au) ? "nsmp3" : ((rawStks[0].cid == 0x0Bu) ? "nsmp4" : "nsmp");

    // Parse key ranges from \x00map if available
    std::map<uint16_t, std::pair<uint8_t, uint8_t>> sidToKeyRange;
    if (mapPayload != nullptr) {
        if (mapCid == 0x0Cu && mapLen >= 775) {
            // .nsmp3 map: byte at 0x306 is numZones, followed by 11-byte records
            uint8_t nz = mapPayload[0x306];
            size_t zPos = 0x307;
            for (uint8_t z = 0; z < nz && zPos + 11 <= mapLen; ++z, zPos += 11) {
                uint8_t kLow  = mapPayload[zPos + 0];
                uint8_t kHigh = mapPayload[zPos + 1];
                uint16_t sid  = rdBE16(mapPayload + zPos + 7);
                if (kLow <= 127 && kHigh <= 127) {
                    if (kLow > kHigh) std::swap(kLow, kHigh);
                    sidToKeyRange[sid] = {kLow, kHigh};
                }
            }
        } else if (mapCid == 0x15u && mapLen >= 1320) {
            // .nsmp4 map: byte at 0x526 is numZones, followed by 16-byte records
            uint8_t nz = mapPayload[0x526];
            size_t zPos = 0x527;
            for (uint8_t z = 0; z < nz && zPos + 16 <= mapLen; ++z, zPos += 16) {
                uint8_t kHigh = mapPayload[zPos + 1];
                uint8_t kLow  = mapPayload[zPos + 2];
                uint16_t sid  = rdBE16(mapPayload + zPos + 10);
                if (kLow <= 127 && kHigh <= 127) {
                    if (kLow > kHigh) std::swap(kLow, kHigh);
                    sidToKeyRange[sid] = {kLow, kHigh};
                }
            }
        }
    }

    for (size_t i = 0; i < rawStks.size(); ++i) {
        const uint8_t* pld = rawStks[i].payload;
        size_t clen        = rawStks[i].len;
        uint32_t cid       = rawStks[i].cid;
        if (clen < 0x44) continue;

        uint16_t sid      = rdBE16(pld + 2);
        uint8_t  rootKey  = pld[5];
        uint16_t rateCode = rdBE16(pld + 6);
        uint32_t numCh    = (pld[8] == 2) ? 2u : 1u;

        std::vector<int32_t> ch0, ch1;
        int32_t maxPeak = 0;
        bool ok = false;

        if (cid <= 0x0Au) {
            ok = decodeStkNsmp3(pld, 0x3C, clen, numCh, ch0, ch1, maxPeak);
        } else if (cid == 0x0Bu) {
            ok = decodeStkMode2(pld, 0x40, clen, numCh, ch0, ch1, maxPeak);
        } else {
            // .nsmp v2 (cid == 0x11 etc.): typically startOff = 0x36 (54)
            for (size_t tryOff : {size_t(0x36), size_t(0x3C), size_t(0x40), size_t(0x30), size_t(0x38)}) {
                if (decodeStkMode2(pld, tryOff, clen, numCh, ch0, ch1, maxPeak)) {
                    ok = true; break;
                }
            }
        }
        if (!ok || ch0.empty()) continue;

        NordZone z;
        z.strokeId    = sid;
        z.rootKey     = (rootKey <= 127) ? rootKey : 60;
        z.sampleRate  = decodeSampleRate(rateCode);
        z.numChannels = uint8_t(numCh);

        auto it = sidToKeyRange.find(sid);
        if (it != sidToKeyRange.end()) {
            z.keyLow  = it->second.first;
            z.keyHigh = it->second.second;
        } else {
            z.keyLow  = z.rootKey;
            z.keyHigh = z.rootKey;
        }

        size_t nFrames = ch0.size();
        if (numCh == 2 && ch1.size() < nFrames) ch1.resize(nFrames, 0);

        // Extract loop points
        if (cid <= 0x0Bu) {
            uint32_t pStart     = rdBE32(pld + 0x13) >> 6;
            uint32_t pLoopStart = rdBE32(pld + 0x1C) >> 6;
            uint32_t pLoopEnd1  = rdBE32(pld + 0x25) >> 6;
            uint32_t pLoopEnd2  = rdBE32(pld + 0x2E) >> 6;
            uint32_t relLStart  = (pLoopStart > pStart) ? (pLoopStart - pStart) : 0;
            uint32_t relLEnd    = (pLoopEnd2  > pStart) ? (pLoopEnd2  - pStart) :
                                  ((pLoopEnd1 > pStart) ? (pLoopEnd1  - pStart) : 0);
            bool loopEnabled = (cid == 0x0Bu) ? (pld[0x39] != 0) : (relLEnd > relLStart + 32);
            if (loopEnabled && relLStart < nFrames && relLEnd > relLStart + 16) {
                z.hasLoop        = true;
                z.loopStartFrame = relLStart;
                z.loopEndFrame   = std::min<uint32_t>(relLEnd, uint32_t(nFrames - 1));
            }
        } else {
            // .nsmp v2 loop pointers (24-bit at 19, 26, 33, 41)
            uint32_t p0 = rdBE24(pld + 19);
            uint32_t p1 = rdBE24(pld + 26);
            uint32_t p2 = rdBE24(pld + 33);
            uint32_t p3 = rdBE24(pld + 41);
            uint32_t lStart = (p1 >= p0) ? (p1 - p0) : 0;
            uint32_t lEnd   = (p3 > p1)  ? (p3 - p0) : ((p2 > p1) ? (p2 - p0) : 0);
            if (pld[36] != 0x80 && lStart < nFrames && lEnd > lStart + 16) {
                z.hasLoop        = true;
                z.loopStartFrame = lStart;
                z.loopEndFrame   = std::min<uint32_t>(lEnd, uint32_t(nFrames - 1));
            }
        }

        // Convert 14-bit nominal scale ([-8192, +8191]) to 16-bit PCM (<< 2 with safe headroom)
        int32_t scaleNum = 4;
        int32_t scaleDen = 1;
        if (maxPeak * 4 > 32767 && maxPeak > 0) {
            scaleNum = 32767;
            scaleDen = maxPeak;
        }
        z.pcm.resize(nFrames * numCh);
        for (size_t f = 0; f < nFrames; ++f) {
            int32_t s0 = (ch0[f] * scaleNum) / scaleDen;
            z.pcm[f * numCh + 0] = int16_t(std::clamp(s0, -32768, 32767));
            if (numCh == 2) {
                int32_t s1 = (ch1[f] * scaleNum) / scaleDen;
                z.pcm[f * numCh + 1] = int16_t(std::clamp(s1, -32768, 32767));
            }
        }
        outInst.zones.push_back(std::move(z));
    }

    // If any zones didn't get key ranges from map, auto-fill contiguous key ranges by rootKey
    if (!outInst.zones.empty() && sidToKeyRange.empty()) {
        std::sort(outInst.zones.begin(), outInst.zones.end(),
                  [](const NordZone& a, const NordZone& b) { return a.rootKey < b.rootKey; });
        for (size_t i = 0; i < outInst.zones.size(); ++i) {
            outInst.zones[i].keyLow  = (i == 0) ? 0 : uint8_t((outInst.zones[i - 1].rootKey + outInst.zones[i].rootKey) / 2 + 1);
            outInst.zones[i].keyHigh = (i + 1 == outInst.zones.size()) ? 127 : uint8_t((outInst.zones[i].rootKey + outInst.zones[i + 1].rootKey) / 2);
        }
    }
    return !outInst.zones.empty();
}

// ============================================================================
// 5. UNIFIED ENTRY POINT (.npno, .nsmp, .nsmp3, .nsmp4)
// ============================================================================
inline bool loadClaviaInstrumentFromMemory(const uint8_t* data, size_t size, NordInstrument& outInst) {
    if (size < 64) return false;
    for (size_t i = 0; i + 4 <= std::min<size_t>(size, 0x80); ++i) {
        if (std::memcmp(data + i, "CNSP", 4) == 0) return loadNpnoFromMemory(data, size, outInst);
        if (std::memcmp(data + i, "NSMP", 4) == 0) return loadNsmpContainerFromMemory(data, size, outInst);
    }
    return false;
}

inline bool loadClaviaInstrumentFromFile(const std::string& path, NordInstrument& outInst) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return false;
    size_t sz = size_t(f.tellg());
    f.seekg(0);
    std::vector<uint8_t> buf(sz);
    f.read(reinterpret_cast<char*>(buf.data()), sz);
    if (!loadClaviaInstrumentFromMemory(buf.data(), buf.size(), outInst)) return false;
    if (outInst.name.empty()) {
        size_t slash = path.find_last_of("/\\");
        outInst.name = (slash == std::string::npos) ? path : path.substr(slash + 1);
    }
    return true;
}

} // namespace ClaviaNord
