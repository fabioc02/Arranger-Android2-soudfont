#ifndef CLAVIA_UNIVERSAL_DECODER_HPP
#define CLAVIA_UNIVERSAL_DECODER_HPP

#include <cstdint>
#include <vector>
#include <string>
#include <cmath>
#include <cstring>
#include <algorithm>
#include <map>

namespace clavia {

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

class ClaviaUniversalDecoder {
public:
    static inline uint16_t rdBE16(const uint8_t* p) {
        return (static_cast<uint16_t>(p[0]) << 8) | static_cast<uint16_t>(p[1]);
    }

    static inline uint32_t rdBE32(const uint8_t* p) {
        return (static_cast<uint32_t>(p[0]) << 24) |
               (static_cast<uint32_t>(p[1]) << 16) |
               (static_cast<uint32_t>(p[2]) << 8)  |
               static_cast<uint32_t>(p[3]);
    }

    static inline int64_t predictSample(int order, const int64_t h[8]) {
        switch (order) {
            case 0: return 0;
            case 1: return h[0];
            case 2: return 2 * h[0] - h[1];
            case 3: return 3 * h[0] - 3 * h[1] + h[2];
            case 4: return 4 * h[0] - 6 * h[1] + 4 * h[2] - h[3];
            case 5: return 5 * h[0] - 10 * h[1] + 10 * h[2] - 5 * h[3] + h[4];
            case 6: return 6 * h[0] - 15 * h[1] + 20 * h[2] - 15 * h[3] + 6 * h[4] - h[5];
            case 7: return 7 * h[0] - 21 * h[1] + 35 * h[2] - 35 * h[3] + 21 * h[4] - 7 * h[5] + h[6];
            default: return h[0];
        }
    }

    struct BitReaderInterleaved32 {
        const uint8_t* base = nullptr;
        size_t totalSize = 0;
        size_t bytePos = 0;
        size_t strideBytes = 4;
        uint64_t bitBuf = 0;
        int bitsInBuf = 0;

        void init(const uint8_t* ptr, size_t size, size_t startOffset, int numCh, int chIdx) {
            base = ptr;
            totalSize = size;
            strideBytes = (numCh == 2) ? 8 : 4;
            bytePos = startOffset + static_cast<size_t>(chIdx) * 4;
            bitBuf = 0;
            bitsInBuf = 0;
        }

        inline void refill() {
            while (bitsInBuf <= 32 && bytePos + 4 <= totalSize) {
                uint32_t w = rdBE32(base + bytePos);
                bytePos += strideBytes;
                bitBuf = (bitBuf << 32) | static_cast<uint64_t>(w);
                bitsInBuf += 32;
            }
        }

        inline int32_t readSigned(int nbits) {
            if (nbits <= 0) return 0;
            if (bitsInBuf < nbits) refill();
            if (bitsInBuf < nbits) return 0;
            bitsInBuf -= nbits;
            uint32_t raw = static_cast<uint32_t>((bitBuf >> bitsInBuf) & ((1ULL << nbits) - 1ULL));
            int32_t signBit = 1 << (nbits - 1);
            return static_cast<int32_t>((raw ^ signBit) - signBit);
        }
    };

    struct BitReaderContinuous32 {
        const uint8_t* base = nullptr;
        size_t totalSize = 0;
        size_t bytePos = 0;
        uint64_t bitBuf = 0;
        int bitsInBuf = 0;
        size_t wordsRead = 0;

        void init(const uint8_t* ptr, size_t size, size_t startOffset) {
            base = ptr;
            totalSize = size;
            bytePos = startOffset;
            bitBuf = 0;
            bitsInBuf = 0;
            wordsRead = 0;
        }

        inline bool canReadWords(size_t nWords = 1) const {
            return (bitsInBuf >= static_cast<int>(nWords * 32)) ||
                   (bytePos + nWords * 4 <= totalSize);
        }

        inline void refill() {
            while (bitsInBuf <= 32 && bytePos + 4 <= totalSize) {
                uint32_t w = rdBE32(base + bytePos);
                bytePos += 4;
                wordsRead++;
                bitBuf = (bitBuf << 32) | static_cast<uint64_t>(w);
                bitsInBuf += 32;
            }
        }

        inline uint32_t readU32() {
            if (bitsInBuf < 32) refill();
            if (bitsInBuf < 32) return 0;
            bitsInBuf -= 32;
            return static_cast<uint32_t>((bitBuf >> bitsInBuf) & 0xFFFFFFFFULL);
        }

        inline int32_t readSigned(int nbits) {
            if (nbits <= 0) return 0;
            if (bitsInBuf < nbits) refill();
            if (bitsInBuf < nbits) return 0;
            bitsInBuf -= nbits;
            uint32_t raw = static_cast<uint32_t>((bitBuf >> bitsInBuf) & ((1ULL << nbits) - 1ULL));
            int32_t signBit = 1 << (nbits - 1);
            return static_cast<int32_t>((raw ^ signBit) - signBit);
        }
    };

    static bool decodeFile(const uint8_t* data, size_t size, std::vector<DecodedZone>& outZones) {
        outZones.clear();
        if (!data || size < 64) return false;

        if (std::memcmp(data, "CBIN", 4) == 0) {
            if (size >= 0x34 && (std::memcmp(data + 0x18, "CNSP", 4) == 0 ||
                                 std::memcmp(data + 0x2C, "CNSP", 4) == 0)) {
                return decodeNpno(data, size, outZones);
            }
            if (size >= 0x38 && std::memcmp(data + 0x2C, "NSMP", 4) == 0) {
                return decodeNsmpContainer(data, size, outZones);
            }
        }

        for (size_t off = 0; off + 64 < size; ++off) {
            if (data[off] == 'C' && data[off + 1] == 'B' &&
                data[off + 2] == 'I' && data[off + 3] == 'N') {
                if (off + 0x34 <= size &&
                    (std::memcmp(data + off + 0x18, "CNSP", 4) == 0 ||
                     std::memcmp(data + off + 0x2C, "CNSP", 4) == 0)) {
                    if (decodeNpno(data + off, size - off, outZones) && !outZones.empty()) {
                        return true;
                    }
                }
                if (off + 0x38 <= size && std::memcmp(data + off + 0x2C, "NSMP", 4) == 0) {
                    if (decodeNsmpContainer(data + off, size - off, outZones) && !outZones.empty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

private:
    struct StkChunkInfo {
        uint16_t cid = 0;
        uint32_t strokeId = 0;
        const uint8_t* payload = nullptr;
        size_t payloadSize = 0;
    };

    static void scaleAndStore14BitTo16Bit(const std::vector<int64_t>& ch0,
                                          const std::vector<int64_t>& ch1,
                                          int numCh,
                                          size_t nFrames,
                                          DecodedZone& z) {
        int64_t peak = 1;
        for (size_t i = 0; i < nFrames; ++i) {
            peak = std::max(peak, std::abs(ch0[i]));
            if (numCh == 2) peak = std::max(peak, std::abs(ch1[i]));
        }
        double scale = 4.0;
        if (peak * 4 > 32767) {
            scale = 32767.0 / static_cast<double>(peak);
        }
        z.pcmLeft.resize(nFrames);
        z.pcmRight.resize(nFrames);
        for (size_t i = 0; i < nFrames; ++i) {
            int32_t sL = static_cast<int32_t>(std::llround(ch0[i] * scale));
            z.pcmLeft[i] = static_cast<int16_t>(std::clamp(sL, -32768, 32767));
            if (numCh == 2) {
                int32_t sR = static_cast<int32_t>(std::llround(ch1[i] * scale));
                z.pcmRight[i] = static_cast<int16_t>(std::clamp(sR, -32768, 32767));
            } else {
                z.pcmRight[i] = z.pcmLeft[i];
            }
        }
    }

    static void resolveLoopPointsFromCheckpoints(
        const uint8_t* pld,
        size_t psize,
        size_t nFrames,
        const std::vector<std::pair<uint32_t, uint32_t>>& checkpoints,
        DecodedZone& z) {

        z.hasLoop = false;
        z.loopStartFrame = 0;
        z.loopEndFrame = (nFrames > 0) ? static_cast<uint32_t>(nFrames - 1) : 0;
        z.loopDecayPerSample = 0.0f;

        if (psize < 0x3A || nFrames <= 64) return;

        uint32_t wStart     = rdBE32(pld + 0x12);
        uint32_t wLoopStart = rdBE32(pld + 0x1B);
        uint32_t wLoopEnd1  = rdBE32(pld + 0x24);
        uint32_t decayRaw   = rdBE32(pld + 0x28);
        uint32_t wLoopEnd2  = rdBE32(pld + 0x2D);
        uint8_t  loopFlag   = pld[0x39];

        if (loopFlag == 0 || wLoopStart < wStart || wLoopEnd2 <= wStart) {
            return;
        }

        uint32_t w0 = 0;
        for (const auto& cp : checkpoints) {
            if (cp.second == 0) {
                w0 = cp.first;
                break;
            }
        }

        uint32_t targetLoopStartW = w0 + (wLoopStart - wStart);
        uint32_t targetLoopEnd1W  = w0 + (wLoopEnd1  - wStart);
        uint32_t targetLoopEnd2W  = w0 + (wLoopEnd2  - wStart);

        auto findCheckpointFrame = [&](uint32_t targetW, uint32_t& outFrame) -> bool {
            uint32_t bestDiff = 0xFFFFFFFFU;
            uint32_t bestFrame = 0;
            for (const auto& cp : checkpoints) {
                uint32_t diff = (cp.first > targetW) ? (cp.first - targetW) : (targetW - cp.first);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    bestFrame = cp.second;
                }
            }
            if (bestDiff <= 2) {
                outFrame = bestFrame;
                return true;
            }
            return false;
        };

        uint32_t lStartFrame = 0;
        uint32_t lEndFrame = static_cast<uint32_t>(nFrames - 1);

        if (!findCheckpointFrame(targetLoopStartW, lStartFrame)) {
            uint32_t totalW = (wLoopEnd2 > wStart) ? (wLoopEnd2 - wStart) : 1;
            lStartFrame = static_cast<uint32_t>(
                (static_cast<uint64_t>(wLoopStart - wStart) * nFrames) / totalW);
        }

        uint32_t chosenEndW = (wLoopEnd1 > wLoopStart) ? targetLoopEnd1W : targetLoopEnd2W;
        if (!findCheckpointFrame(chosenEndW, lEndFrame)) {
            uint32_t totalW = (wLoopEnd2 > wStart) ? (wLoopEnd2 - wStart) : 1;
            uint32_t relEndW = (wLoopEnd1 > wLoopStart) ? (wLoopEnd1 - wStart) : (wLoopEnd2 - wStart);
            lEndFrame = static_cast<uint32_t>((static_cast<uint64_t>(relEndW) * nFrames) / totalW);
        }

        if (lEndFrame >= nFrames) lEndFrame = static_cast<uint32_t>(nFrames - 1);
        if (lStartFrame < lEndFrame) {
            z.hasLoop = true;
            z.loopStartFrame = lStartFrame;
            z.loopEndFrame = lEndFrame;
            if (decayRaw > 0 && decayRaw < 0x00800000) {
                z.loopDecayPerSample = static_cast<float>(decayRaw) * 1.1920928955078125e-7f;
            }
        }
    }

    static bool tryDecodeNsmp4AtOffset(
        const uint8_t* pld,
        size_t psize,
        size_t startOff,
        int numCh,
        std::vector<int64_t>& ch0,
        std::vector<int64_t>& ch1,
        std::vector<std::pair<uint32_t, uint32_t>>& checkpoints0) {

        ch0.clear();
        ch1.clear();
        checkpoints0.clear();

        for (int ch = 0; ch < numCh; ++ch) {
            std::vector<int64_t>& out = (ch == 0) ? ch0 : ch1;
            int64_t hist[8] = {0, 0, 0, 0, 0, 0, 0, 0};
            size_t stride = (numCh == 2) ? 8 : 4;
            size_t pos = startOff + static_cast<size_t>(ch) * 4;
            uint32_t cumW = 0;

            while (pos + 4 <= psize) {
                uint32_t hdr = rdBE32(pld + pos);
                pos += stride;

                int cp    = (hdr >> 23) & 1;
                int nsamp = (hdr >> 11) & 0xFFF;
                int order = (hdr >> 8)  & 0x7;
                int shift = (hdr >> 4)  & 0xF;
                int nbits = hdr & 0xF;

                if (order > 7 || (hdr >> 24) != 0) return false;

                if (nsamp == 0) {
                    if (ch == 0 && cp) {
                        checkpoints0.push_back({cumW, static_cast<uint32_t>(out.size())});
                    }
                    cumW += 1;
                    continue;
                }

                if (ch == 0 && cp) {
                    checkpoints0.push_back({cumW, static_cast<uint32_t>(out.size())});
                }

                BitReaderInterleaved32 br;
                br.init(pld, psize, pos, numCh, 0);

                for (int i = 0; i < nsamp; ++i) {
                    int64_t pred = predictSample(order, hist);
                    int32_t res = (nbits > 0) ? br.readSigned(nbits) : 0;
                    int64_t val = pred + (static_cast<int64_t>(res) << shift);
                    if (val < -32768 || val > 32767) return false;
                    for (int k = 7; k > 0; --k) hist[k] = hist[k - 1];
                    hist[0] = val;
                    out.push_back(val);
                }

                size_t wordsConsumed = (static_cast<size_t>(nsamp) * nbits + 31) / 32;
                pos += wordsConsumed * stride;
                cumW += 1 + static_cast<uint32_t>(wordsConsumed);

                if (ch == 0 && cp) {
                    checkpoints0.push_back({cumW, static_cast<uint32_t>(out.size())});
                }
            }
        }

        size_t nFrames = (numCh == 2) ? std::min(ch0.size(), ch1.size()) : ch0.size();
        return nFrames > 64;
    }

    static bool decodeNsmpStroke(const StkChunkInfo& stk, DecodedZone& z) {
        const uint8_t* pld = stk.payload;
        size_t psize = stk.payloadSize;
        if (psize <= 0x40) return false;

        int numCh = ((pld[0x0D] & 0x0F) == 1) ? 2 : 1;
        z.strokeId = static_cast<int>(stk.strokeId);
        z.numChannels = numCh;
        z.sampleRate = 44100;

        std::vector<int64_t> ch0;
        std::vector<int64_t> ch1;
        std::vector<std::pair<uint32_t, uint32_t>> checkpoints;

        if (stk.cid <= 0x000A) {
            int64_t hist[2][8] = {{0}, {0}};
            BitReaderContinuous32 br;
            br.init(pld, psize, 0x3C);

            while (br.canReadWords(1)) {
                uint32_t cumWBefore = static_cast<uint32_t>(br.wordsRead);
                uint32_t hdr = br.readU32();
                int cp    = (hdr >> 23) & 1;
                int nsamp = (hdr >> 11) & 0xFFF;
                int order = (hdr >> 8)  & 0x7;
                int shift = (hdr >> 4)  & 0xF;
                int nbits = hdr & 0xF;

                if (order > 7 || (hdr >> 24) != 0) break;

                if (nsamp == 0) {
                    if (cp) {
                        checkpoints.push_back({cumWBefore, static_cast<uint32_t>(ch0.size())});
                    }
                    continue;
                }

                if (cp) {
                    checkpoints.push_back({cumWBefore, static_cast<uint32_t>(ch0.size())});
                }

                for (int i = 0; i < nsamp; ++i) {
                    int c = (numCh == 2) ? (i & 1) : 0;
                    int64_t pred = predictSample(order, hist[c]);
                    int32_t res = (nbits > 0) ? br.readSigned(nbits) : 0;
                    int64_t val = pred + (static_cast<int64_t>(res) << shift);
                    val = std::clamp<int64_t>(val, -32768, 32767);
                    for (int k = 7; k > 0; --k) hist[c][k] = hist[c][k - 1];
                    hist[c][0] = val;
                    if (c == 0) ch0.push_back(val);
                    else ch1.push_back(val);
                }

                int rem = br.bitsInBuf & 31;
                if (rem != 0) {
                    br.bitsInBuf -= rem;
                }
                if (cp) {
                    checkpoints.push_back({static_cast<uint32_t>(br.wordsRead),
                                           static_cast<uint32_t>(ch0.size())});
                }
            }
        } else {
            bool ok = tryDecodeNsmp4AtOffset(pld, psize, 0x40, numCh, ch0, ch1, checkpoints);
            if (!ok) {
                for (size_t off = 0x60; off <= 0x17C && off + 16 < psize; off += 4) {
                    if (tryDecodeNsmp4AtOffset(pld, psize, off, numCh, ch0, ch1, checkpoints)) {
                        ok = true;
                        break;
                    }
                }
            }
            if (!ok) return false;
        }

        size_t nFrames = (numCh == 2) ? std::min(ch0.size(), ch1.size()) : ch0.size();
        if (nFrames <= 64) return false;

        scaleAndStore14BitTo16Bit(ch0, ch1, numCh, nFrames, z);
        resolveLoopPointsFromCheckpoints(pld, psize, nFrames, checkpoints, z);
        return true;
    }

    static bool decodeNsmpContainer(const uint8_t* data, size_t size, std::vector<DecodedZone>& outZones) {
        const uint8_t* mapPayload = nullptr;
        size_t mapSize = 0;
        uint16_t mapCid = 0;
        std::vector<StkChunkInfo> stkChunks;

        size_t pos = 0x34;
        while (pos + 8 <= size) {
            const uint8_t* tag = data + pos;
            uint32_t csize = rdBE32(data + pos + 4);
            if (csize < 2 || pos + 8 + csize > size) break;

            const uint8_t* pld = data + pos + 8;
            uint16_t cid = rdBE16(pld);

            if (std::memcmp(tag, "\x00map", 4) == 0) {
                mapPayload = pld;
                mapSize = csize;
                mapCid = cid;
            } else if (std::memcmp(tag, "\x00stk", 4) == 0 && csize > 0x40) {
                StkChunkInfo info;
                info.cid = cid;
                info.strokeId = rdBE32(pld + 0x04);
                info.payload = pld;
                info.payloadSize = csize;
                stkChunks.push_back(info);
            }
            pos += 8 + csize;
        }

        if (stkChunks.empty()) return false;

        std::map<uint32_t, DecodedZone> decodedByStroke;
        for (const auto& stk : stkChunks) {
            DecodedZone z;
            if (decodeNsmpStroke(stk, z)) {
                decodedByStroke[stk.strokeId] = std::move(z);
            }
        }
        if (decodedByStroke.empty()) return false;

        if (mapPayload && mapSize > 0x30) {
            if (mapCid == 0x0015 && mapSize > 0x526) {
                int nz = mapPayload[0x525];
                size_t mpos = 0x526;
                for (int i = 0; i < nz && mpos + 16 <= mapSize; ++i, mpos += 16) {
                    const uint8_t* rec = mapPayload + mpos;
                    int root = rec[0];
                    int hi   = rec[1];
                    int lo   = rec[2];
                    uint32_t sid = rdBE32(rec + 8);
                    auto it = decodedByStroke.find(sid);
                    if (it != decodedByStroke.end()) {
                        DecodedZone z = it->second;
                        z.rootKey = std::clamp(root, 0, 127);
                        z.keyLow  = std::clamp(std::min(lo, hi), 0, 127);
                        z.keyHigh = std::clamp(std::max(lo, hi), 0, 127);
                        outZones.push_back(std::move(z));
                    }
                }
            } else if (mapCid == 0x000C && mapSize > 0x307) {
                int nz = mapPayload[0x306];
                size_t mpos = 0x307;
                struct V3Rec { int root; int hi; uint32_t sid; };
                std::vector<V3Rec> recs;
                for (int i = 0; i < nz && mpos + 11 <= mapSize; ++i, mpos += 11) {
                    const uint8_t* rec = mapPayload + mpos;
                    recs.push_back({rec[0], rec[1], rdBE32(rec + 5)});
                }
                for (size_t i = 0; i < recs.size(); ++i) {
                    int lo = (i + 1 < recs.size()) ? (recs[i + 1].hi + 1) : 0;
                    int hi = recs[i].hi;
                    auto it = decodedByStroke.find(recs[i].sid);
                    if (it != decodedByStroke.end()) {
                        DecodedZone z = it->second;
                        z.rootKey = std::clamp(recs[i].root, 0, 127);
                        z.keyLow  = std::clamp(std::min(lo, hi), 0, 127);
                        z.keyHigh = std::clamp(std::max(lo, hi), 0, 127);
                        outZones.push_back(std::move(z));
                    }
                }
            } else {
                size_t mpos = 0x29;
                while (mpos + 11 <= mapSize) {
                    const uint8_t* rec = mapPayload + mpos;
                    int lo   = rec[0];
                    int root = rec[1];
                    int hi   = rec[2];
                    uint32_t sid = rdBE16(rec + 7);
                    auto it = decodedByStroke.find(sid);
                    if (it != decodedByStroke.end() && lo <= hi && hi <= 127) {
                        DecodedZone z = it->second;
                        z.rootKey = std::clamp(root, 0, 127);
                        z.keyLow  = std::clamp(lo, 0, 127);
                        z.keyHigh = std::clamp(hi, 0, 127);
                        outZones.push_back(std::move(z));
                    }
                    mpos += 11;
                }
            }
        }

        if (outZones.empty()) {
            int count = static_cast<int>(decodedByStroke.size());
            int idx = 0;
            for (auto& kv : decodedByStroke) {
                DecodedZone z = std::move(kv.second);
                int span = std::max(1, 88 / std::max(1, count));
                int lo = 21 + idx * span;
                int hi = (idx == count - 1) ? 108 : (lo + span - 1);
                z.keyLow = std::clamp(lo, 0, 127);
                z.keyHigh = std::clamp(hi, 0, 127);
                z.rootKey = (z.keyLow + z.keyHigh) / 2;
                outZones.push_back(std::move(z));
                idx++;
            }
        }

        return !outZones.empty();
    }

    static bool decodeNpno(const uint8_t* data, size_t size, std::vector<DecodedZone>& outZones) {
        if (size < 0x800) return false;
        int numStrokes = rdBE16(data + 0x620);
        if (numStrokes <= 0 || numStrokes > 2048) return false;

        struct NpnoStrokeMeta {
            uint32_t strokeId;
            int rootKey;
            size_t startByte;
            size_t endByte;
            uint32_t loopStartFrame;
            uint32_t loopEndFrame;
            float decayPerSample;
        };

        std::vector<NpnoStrokeMeta> metas;
        size_t recOff = 0x732;
        for (int i = 0; i < numStrokes && recOff + 0x76 <= size; ++i, recOff += 0x76) {
            const uint8_t* rec = data + recOff;
            NpnoStrokeMeta m;
            m.strokeId       = rdBE32(rec + 0x04);
            m.rootKey        = std::clamp<int>(rec[0x0C], 0, 127);
            m.startByte      = static_cast<size_t>(rdBE32(rec + 0x14)) * 64ULL;
            m.loopStartFrame = rdBE32(rec + 0x1D) / 64U;
            m.loopEndFrame   = rdBE32(rec + 0x26) / 64U;
            uint32_t dRaw    = rdBE32(rec + 0x2E);
            m.decayPerSample = static_cast<float>(dRaw) * 1.1920928955078125e-7f;
            m.endByte        = static_cast<size_t>(rdBE32(rec + 0x35)) * 64ULL;
            if (m.startByte < size && m.endByte <= size && m.endByte > m.startByte + 128) {
                metas.push_back(m);
            }
        }
        if (metas.empty()) return false;

        for (size_t idx = 0; idx < metas.size(); ++idx) {
            const auto& m = metas[idx];
            DecodedZone z;
            z.strokeId = static_cast<int>(m.strokeId);
            z.rootKey = m.rootKey;
            z.keyLow = m.rootKey;
            z.keyHigh = m.rootKey;
            z.numChannels = 2;
            z.sampleRate = 44100;

            const uint8_t* ptr = data + m.startByte;
            size_t len = m.endByte - m.startByte;
            int blockWords16 = 1022;
            size_t macroBytes = static_cast<size_t>(blockWords16 * 2 * 2 + 8);
            if (len < macroBytes) blockWords16 = 511;
            macroBytes = static_cast<size_t>(blockWords16 * 2 * 2 + 8);

            int64_t hist[2][8] = {{0}, {0}};
            for (size_t mpos = 0; mpos + macroBytes <= len; mpos += macroBytes) {
                for (int ch = 0; ch < 2; ++ch) {
                    const uint8_t* chPtr = ptr + mpos + static_cast<size_t>(ch * blockWords16 * 2);
                    size_t chBytes = static_cast<size_t>(blockWords16 * 2);
                    uint64_t bitBuf = 0;
                    int bitsInBuf = 0;
                    size_t bpos = 0;

                    auto readBits = [&](int n) -> uint32_t {
                        while (bitsInBuf < n && bpos + 2 <= chBytes) {
                            uint16_t w = rdBE16(chPtr + bpos);
                            bpos += 2;
                            bitBuf = (bitBuf << 16) | w;
                            bitsInBuf += 16;
                        }
                        if (bitsInBuf < n) return 0;
                        bitsInBuf -= n;
                        return static_cast<uint32_t>((bitBuf >> bitsInBuf) & ((1ULL << n) - 1ULL));
                    };

                    while (bpos + 2 <= chBytes || bitsInBuf >= 16) {
                        uint32_t subHdr = readBits(16);
                        if (subHdr == 0) break;
                        int nsamp = ((subHdr >> 10) & 0x3F) + 1;
                        int order = (subHdr >> 7) & 0x7;
                        int shift = (subHdr >> 3) & 0xF;
                        int nbits = (subHdr & 0x7) + 1;

                        for (int s = 0; s < nsamp; ++s) {
                            uint32_t raw = readBits(nbits);
                            int32_t sb = 1 << (nbits - 1);
                            int32_t sv = static_cast<int32_t>((raw ^ sb) - sb);
                            int64_t res = static_cast<int64_t>(sv) << shift;
                            int64_t pred = predictSample(order, hist[ch]);
                            int64_t val = std::clamp<int64_t>(pred + (res << 2), -32768, 32767);
                            for (int k = 7; k > 0; --k) hist[ch][k] = hist[ch][k - 1];
                            hist[ch][0] = val;
                            if (ch == 0) z.pcmLeft.push_back(static_cast<int16_t>(val));
                            else z.pcmRight.push_back(static_cast<int16_t>(val));
                        }
                    }
                }
            }

            size_t nFrames = std::min(z.pcmLeft.size(), z.pcmRight.size());
            if (nFrames > 64) {
                z.pcmLeft.resize(nFrames);
                z.pcmRight.resize(nFrames);
                if (m.loopStartFrame < m.loopEndFrame && m.loopEndFrame < nFrames) {
                    z.hasLoop = true;
                    z.loopStartFrame = m.loopStartFrame;
                    z.loopEndFrame = m.loopEndFrame;
                    z.loopDecayPerSample = m.decayPerSample;
                }
                outZones.push_back(std::move(z));
            }
        }
        return !outZones.empty();
    }
};

} // namespace clavia

#endif // CLAVIA_UNIVERSAL_DECODER_HPP
