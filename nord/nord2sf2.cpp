
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cmath>
#include <vector>
#include <string>
#include <fstream>
#include <algorithm>
#include <map>
#include <sys/stat.h>

static constexpr int32_t kNsmpPredictorCoeffs[8][7] = {
    {0,   0,   0,   0,  0,  0, 0},
    {1,   0,   0,   0,  0,  0, 0},
    {2,  -1,   0,   0,  0,  0, 0},
    {3,  -3,   1,   0,  0,  0, 0},
    {4,  -6,   4,  -1,  0,  0, 0},
    {5, -10,  10,  -5,  1,  0, 0},
    {6, -15,  20, -15,  6, -1, 0},
    {7, -21,  35, -35, 21, -7, 1}
};

static inline uint16_t rdBE16(const uint8_t* p) {
    return (uint16_t(p[0]) << 8) | uint16_t(p[1]);
}
static inline uint32_t rdBE32(const uint8_t* p) {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}

bool decodeStkMode2(
    const uint8_t* data,
    size_t startOff,
    size_t endOff,
    uint32_t numCh,
    std::vector<int32_t>& outCh0,
    std::vector<int32_t>& outCh1)
{
    outCh0.clear();
    outCh1.clear();
    int32_t hist[2][32];
    std::memset(hist, 0, sizeof(hist));
    uint32_t hIdx[2] = {0, 0};

    size_t pos = startOff;
    size_t blocks = 0;

    while (pos + 4 <= endOff) {
        uint32_t hdr = rdBE32(data + pos);
        pos += 4;

        uint32_t nsamp = hdr & 0x3FFFu;
        uint32_t order = (hdr >> 14) & 0x0Fu;
        uint32_t braw  = (hdr >> 19) & 0x0Fu;

        if (nsamp == 0) continue;
        if ((order | braw) == 0) break;
        if (order > 7 || (hdr >> 24) != 0) return false;

        uint32_t bdepth = braw + 1;
        uint32_t framesPerCh = nsamp / numCh;
        uint32_t lastChFrames = nsamp - framesPerCh * (numCh - 1);
        uint32_t dwordsPerCh = (framesPerCh * bdepth + 31u) >> 5;
        size_t payloadBytes = size_t(dwordsPerCh) * size_t(numCh) * 4u;
        if (pos + payloadBytes > endOff) return false;

        uint64_t valMask = (bdepth >= 32) ? 0xFFFFFFFFULL : ((1ULL << bdepth) - 1ULL);
        uint32_t signBit = bdepth - 1;
        uint64_t signExtMask = ~valMask;

        for (uint32_t ch = 0; ch < numCh; ++ch) {
            uint32_t targetSamples = (ch == numCh - 1) ? lastChFrames : framesPerCh;
            uint64_t bitBuf = 0;
            int32_t bitsAvail = 0;
            uint32_t decoded = 0;
            std::vector<int32_t>& dst = (ch == 0) ? outCh0 : outCh1;

            for (uint32_t w = 0; w < dwordsPerCh; ++w) {
                size_t wordOff = pos + (size_t(w) * size_t(numCh) + size_t(ch)) * 4u;
                uint32_t word = rdBE32(data + wordOff);
                bitBuf = (bitBuf << 32) | uint64_t(word);
                bitsAvail += 32;

                while (bitsAvail >= int32_t(bdepth) && decoded < targetSamples) {
                    bitsAvail -= int32_t(bdepth);
                    uint64_t raw = (bitBuf >> bitsAvail) & valMask;
                    int64_t residual = (raw >> signBit)
                        ? int64_t(raw | signExtMask)
                        : int64_t(raw);

                    int64_t pred = 0;
                    uint32_t idx = hIdx[ch];
                    for (uint32_t k = 0; k < order; ++k) {
                        pred += int64_t(hist[ch][(idx - 1 - k) & 31u]) * int64_t(kNsmpPredictorCoeffs[order][k]);
                    }

                    int64_t sample = residual + pred;
                    if (uint64_t(sample + 0x4000000LL) > 0x8000000ULL) return false;

                    hist[ch][idx & 31u] = int32_t(sample);
                    hIdx[ch] = (idx + 1) & 31u;
                    dst.push_back(int32_t(sample));

                    if (bitsAvail > 0) bitBuf &= ((1ULL << bitsAvail) - 1ULL);
                    else bitBuf = 0;
                    decoded++;
                }
            }
        }
        pos += payloadBytes;
        blocks++;
    }
    return blocks > 0 && (endOff - pos) <= 8 && outCh0.size() >= 64;
}

struct NordZone {
    uint8_t keyLow;
    uint8_t keyHigh;
    uint8_t rootKey;
    int8_t  fineTuneRaw;
    int8_t  gainRaw;
    uint32_t strokeId;
};

struct DecodedStroke {
    uint32_t strokeId;
    uint32_t sampleRate;
    uint32_t numChannels;
    std::vector<int16_t> ch0;
    std::vector<int16_t> ch1;
};

// Helpers para escrita RIFF / SF2 Little-Endian
struct ByteWriter {
    std::vector<uint8_t> buf;
    void u8(uint8_t v) { buf.push_back(v); }
    void i8(int8_t v)  { buf.push_back(uint8_t(v)); }
    void u16(uint16_t v) {
        buf.push_back(v & 0xFF);
        buf.push_back((v >> 8) & 0xFF);
    }
    void i16(int16_t v) { u16(uint16_t(v)); }
    void u32(uint32_t v) {
        buf.push_back(v & 0xFF);
        buf.push_back((v >> 8) & 0xFF);
        buf.push_back((v >> 16) & 0xFF);
        buf.push_back((v >> 24) & 0xFF);
    }
    void str4(const char* s) {
        buf.insert(buf.end(), s, s + 4);
    }
    void fixedStr20(const std::string& s) {
        for (size_t i = 0; i < 20; ++i) {
            buf.push_back(i < s.size() ? uint8_t(s[i]) : 0);
        }
    }
    void bytes(const void* p, size_t n) {
        const uint8_t* b = reinterpret_cast<const uint8_t*>(p);
        buf.insert(buf.end(), b, b + n);
    }
    void chunk(const char* id, const std::vector<uint8_t>& payload) {
        str4(id);
        uint32_t sz = uint32_t(payload.size());
        u32(sz);
        buf.insert(buf.end(), payload.begin(), payload.end());
        if (sz & 1) u8(0);
    }
};

void writeWavFile(const std::string& path, uint32_t sr, uint32_t nch, const std::vector<int16_t>& ch0, const std::vector<int16_t>& ch1) {
    size_t nframes = ch0.size();
    uint32_t dataBytes = uint32_t(nframes * nch * 2);
    ByteWriter w;
    w.str4("RIFF");
    w.u32(36 + dataBytes);
    w.str4("WAVE");
    w.str4("fmt ");
    w.u32(16);
    w.u16(1); // PCM
    w.u16(uint16_t(nch));
    w.u32(sr);
    w.u32(sr * nch * 2);
    w.u16(uint16_t(nch * 2));
    w.u16(16);
    w.str4("data");
    w.u32(dataBytes);
    if (nch == 1) {
        w.bytes(ch0.data(), nframes * 2);
    } else {
        std::vector<int16_t> inter(nframes * 2);
        for (size_t i = 0; i < nframes; ++i) {
            inter[i * 2]     = ch0[i];
            inter[i * 2 + 1] = (i < ch1.size()) ? ch1[i] : ch0[i];
        }
        w.bytes(inter.data(), inter.size() * 2);
    }
    std::ofstream f(path, std::ios::binary);
    f.write(reinterpret_cast<const char*>(w.buf.data()), w.buf.size());
}

bool convertNsmp4ToSf2Sfz(const std::string& nsmpPath, const std::string& outDir, const std::string& baseName) {
    std::ifstream f(nsmpPath, std::ios::binary | std::ios::ate);
    if (!f) return false;
    size_t sz = f.tellg();
    if (sz < 0x80) return false;
    std::vector<uint8_t> b(sz);
    f.seekg(0);
    f.read(reinterpret_cast<char*>(b.data()), sz);

    std::vector<NordZone> zones;
    std::map<uint32_t, DecodedStroke> strokes;
    std::vector<uint32_t> strokeOrder;

    int32_t globalMaxAbs = 1;
    struct RawStroke {
        uint32_t id;
        uint32_t sr;
        uint32_t nch;
        std::vector<int32_t> c0;
        std::vector<int32_t> c1;
    };
    std::vector<RawStroke> rawStrokes;

    size_t pos = 0x3C;
    while (pos + 12 <= sz) {
        char tag[5] = {0};
        std::memcpy(tag, b.data() + pos, 4);
        uint32_t cid  = rdBE32(b.data() + pos + 4);
        uint32_t clen = rdBE32(b.data() + pos + 8);
        if (pos + 12 + clen > sz) break;
        const uint8_t* pld = b.data() + pos + 12;

        if (std::memcmp(tag, "\x00map", 4) == 0 || std::memcmp(tag, "map ", 4) == 0) {
            size_t cntOff = (cid >= 0x15) ? 0x525 : 0x306;
            size_t tblOff = (cid >= 0x15) ? 0x526 : 0x307;
            if (tblOff < clen) {
                uint8_t nz = pld[cntOff];
                for (uint8_t z = 0; z < nz; ++z) {
                    size_t zo = tblOff + size_t(z) * 16u;
                    if (zo + 16 > clen) break;
                    NordZone nzRec;
                    nzRec.keyLow      = pld[zo + 0];
                    nzRec.keyHigh     = pld[zo + 1];
                    nzRec.rootKey     = pld[zo + 2];
                    nzRec.fineTuneRaw = int8_t(pld[zo + 3]);
                    nzRec.gainRaw     = int8_t(pld[zo + 4]);
                    nzRec.strokeId    = rdBE32(pld + zo + 8);
                    if (nzRec.keyLow > nzRec.keyHigh) std::swap(nzRec.keyLow, nzRec.keyHigh);
                    zones.push_back(nzRec);
                }
            }
        } else if (std::memcmp(tag, "\x00stk", 4) == 0 || std::memcmp(tag, "stk ", 4) == 0) {
            if (clen >= 0x64) {
                uint32_t stkid = rdBE32(pld + 0);
                uint16_t rawSr = rdBE16(pld + 6);
                uint32_t sr = (rawSr < 8000) ? 35002u : uint32_t(rawSr);
                uint8_t chFlag = pld[8];
                uint32_t chOrder[2] = { (chFlag == 2) ? 2u : 1u, (chFlag == 2) ? 1u : 2u };
                bool ok = false;
                std::vector<int32_t> c0, c1;
                uint32_t usedCh = 1;

                for (int ctry = 0; ctry < 2 && !ok; ++ctry) {
                    uint32_t nch = chOrder[ctry];
                    for (size_t soff = 0x60; soff <= 0x17C && soff + 4 < clen; soff += 4) {
                        if (decodeStkMode2(pld, soff, clen, nch, c0, c1)) {
                            ok = true;
                            usedCh = nch;
                            break;
                        }
                    }
                }
                if (ok && !c0.empty()) {
                    for (int32_t v : c0) globalMaxAbs = std::max(globalMaxAbs, std::abs(v));
                    for (int32_t v : c1) globalMaxAbs = std::max(globalMaxAbs, std::abs(v));
                    rawStrokes.push_back({stkid, sr, usedCh, std::move(c0), std::move(c1)});
                }
            }
        }
        pos += 12 + clen;
    }

    if (rawStrokes.empty()) return false;

    // Fator de normalizacao global do instrumento para -1.0 dBFS (29200 / 32767)
    double normGain = 29200.0 / double(globalMaxAbs);
    if (normGain > 6.0) normGain = 6.0; // Limitar ganho maximo em +15.5 dB para nao levantar ruido

    for (auto& rs : rawStrokes) {
        size_t n = rs.c0.size();
        if (rs.nch == 2 && rs.c1.size() < n) n = rs.c1.size();

        // Trim de silencio absoluto no ataque (> 25 em escala normalizada)
        size_t startIdx = 0;
        while (startIdx + 16 < n) {
            int32_t a0 = int32_t(std::abs(rs.c0[startIdx]) * normGain);
            int32_t a1 = (rs.nch == 2) ? int32_t(std::abs(rs.c1[startIdx]) * normGain) : 0;
            if (std::max(a0, a1) > 25) break;
            startIdx++;
        }
        if (startIdx > 4) startIdx -= 4;

        size_t outLen = n - startIdx;
        if (outLen < 32) { startIdx = 0; outLen = n; }

        DecodedStroke ds;
        ds.strokeId = rs.id;
        ds.sampleRate = rs.sr;
        ds.numChannels = rs.nch;
        ds.ch0.resize(outLen);
        if (rs.nch == 2) ds.ch1.resize(outLen);

        // Fade-out suave nos ultimos 35 ms
        size_t fadeLen = std::min<size_t>(outLen / 4, (rs.sr * 35) / 1000);

        for (size_t i = 0; i < outLen; ++i) {
            double env = 1.0;
            if (fadeLen > 0 && i >= outLen - fadeLen) {
                env = double(outLen - 1 - i) / double(fadeLen);
            }
            int32_t v0 = int32_t(std::lround(rs.c0[startIdx + i] * normGain * env));
            ds.ch0[i] = int16_t(std::clamp<int32_t>(v0, -32768, 32767));
            if (rs.nch == 2) {
                int32_t v1 = int32_t(std::lround(rs.c1[startIdx + i] * normGain * env));
                ds.ch1[i] = int16_t(std::clamp<int32_t>(v1, -32768, 32767));
            }
        }
        strokes[ds.strokeId] = std::move(ds);
        strokeOrder.push_back(rs.id);
    }

    // Se map nao tiver zonas validas, distribuir strokes uniformemente pelo teclado
    std::vector<NordZone> validZones;
    for (const auto& z : zones) {
        if (strokes.count(z.strokeId)) validZones.push_back(z);
    }
    if (validZones.empty()) {
        size_t ns = strokeOrder.size();
        for (size_t i = 0; i < ns; ++i) {
            uint8_t k0 = uint8_t((i * 128) / ns);
            uint8_t k1 = uint8_t(((i + 1) * 128) / ns - 1);
            uint8_t rk = uint8_t((int(k0) + int(k1)) / 2);
            validZones.push_back({k0, k1, rk, 0, 127, strokeOrder[i]});
        }
    }

    // 1. Gravar pasta _samples/*.wav e arquivo .sfz
    std::string smpDirName = baseName + "_samples";
    std::string smpDirPath = outDir + "/" + smpDirName;
    mkdir(smpDirPath.c_str(), 0755);

    std::string sfzPath = outDir + "/" + baseName + ".sfz";
    std::ofstream sfz(sfzPath);
    sfz << "// Clavia Nord Stage 4 Native Decoded SoundFont (" << baseName << ")\n";
    sfz << "<global>\nloop_mode=no_loop\nampeg_release=0.85\n\n";

    // Construir pool de samples SF2 e headers shdr
    struct Sf2SampleHdr {
        std::string name;
        uint32_t start;
        uint32_t end;
        uint32_t startLoop;
        uint32_t endLoop;
        uint32_t sampleRate;
        uint8_t  origPitch;
        int8_t   pitchAdj;
        uint16_t sampleLink;
        uint16_t sampleType; // 1=mono, 2=right, 4=left
    };

    struct Sf2InstZone {
        uint8_t keyLow;
        uint8_t keyHigh;
        uint8_t rootKey;
        int16_t pan;      // -500 (L), +500 (R), 0 (Mono)
        uint16_t sampleIdx;
    };

    std::vector<int16_t> smplPool;
    std::vector<Sf2SampleHdr> shdrs;
    std::vector<Sf2InstZone> izones;

    for (size_t zi = 0; zi < validZones.size(); ++zi) {
        const auto& z = validZones[zi];
        const auto& ds = strokes[z.strokeId];

        char wavName[64];
        std::snprintf(wavName, sizeof(wavName), "zone_%03zu_k%03u_%03u_r%03u.wav",
                      zi + 1, unsigned(z.keyLow), unsigned(z.keyHigh), unsigned(z.rootKey));
        writeWavFile(smpDirPath + "/" + wavName, ds.sampleRate, ds.numChannels, ds.ch0, ds.ch1);

        sfz << "<region>\n"
            << "sample=" << smpDirName << "/" << wavName << "\n"
            << "lokey=" << unsigned(z.keyLow) << " hikey=" << unsigned(z.keyHigh)
            << " pitch_keycenter=" << unsigned(z.rootKey) << "\n\n";

        if (ds.numChannels == 1) {
            uint32_t sStart = uint32_t(smplPool.size());
            smplPool.insert(smplPool.end(), ds.ch0.begin(), ds.ch0.end());
            uint32_t sEnd = uint32_t(smplPool.size());
            for (int p = 0; p < 46; ++p) smplPool.push_back(0);

            uint16_t sIdx = uint16_t(shdrs.size());
            char sName[24];
            std::snprintf(sName, sizeof(sName), "Z%03zu_M_%03u", zi + 1, unsigned(z.rootKey));
            shdrs.push_back({sName, sStart, sEnd, sStart + 8, sEnd - 8, ds.sampleRate, z.rootKey, 0, 0, 1});
            izones.push_back({z.keyLow, z.keyHigh, z.rootKey, 0, sIdx});
        } else {
            // Left channel
            uint32_t sStartL = uint32_t(smplPool.size());
            smplPool.insert(smplPool.end(), ds.ch0.begin(), ds.ch0.end());
            uint32_t sEndL = uint32_t(smplPool.size());
            for (int p = 0; p < 46; ++p) smplPool.push_back(0);

            // Right channel
            uint32_t sStartR = uint32_t(smplPool.size());
            smplPool.insert(smplPool.end(), ds.ch1.begin(), ds.ch1.end());
            uint32_t sEndR = uint32_t(smplPool.size());
            for (int p = 0; p < 46; ++p) smplPool.push_back(0);

            uint16_t idxL = uint16_t(shdrs.size());
            uint16_t idxR = uint16_t(shdrs.size() + 1);
            char sNameL[24], sNameR[24];
            std::snprintf(sNameL, sizeof(sNameL), "Z%03zu_L_%03u", zi + 1, unsigned(z.rootKey));
            std::snprintf(sNameR, sizeof(sNameR), "Z%03zu_R_%03u", zi + 1, unsigned(z.rootKey));

            shdrs.push_back({sNameL, sStartL, sEndL, sStartL + 8, sEndL - 8, ds.sampleRate, z.rootKey, 0, idxR, 4});
            shdrs.push_back({sNameR, sStartR, sEndR, sStartR + 8, sEndR - 8, ds.sampleRate, z.rootKey, 0, idxL, 2});

            izones.push_back({z.keyLow, z.keyHigh, z.rootKey, -500, idxL});
            izones.push_back({z.keyLow, z.keyHigh, z.rootKey, +500, idxR});
        }
    }
    sfz.close();

    // 2. Montar arquivo .sf2 completo (RIFF sfbk)
    ByteWriter infoList;
    infoList.str4("INFO");
    {
        ByteWriter ifil; ifil.u16(2); ifil.u16(1);
        infoList.chunk("ifil", ifil.buf);
        ByteWriter isng; isng.bytes("EMU8000\0", 8);
        infoList.chunk("isng", isng.buf);
        std::string inamStr = baseName + "\0";
        if (inamStr.size() & 1) inamStr.push_back('\0');
        ByteWriter inam; inam.bytes(inamStr.data(), inamStr.size());
        infoList.chunk("INAM", inam.buf);
    }

    ByteWriter sdtaList;
    sdtaList.str4("sdta");
    {
        ByteWriter smpl;
        smpl.bytes(smplPool.data(), smplPool.size() * 2);
        sdtaList.chunk("smpl", smpl.buf);
    }

    ByteWriter pdtaList;
    pdtaList.str4("pdta");
    {
        // phdr (38 bytes * 2)
        ByteWriter phdr;
        phdr.fixedStr20(baseName.substr(0, 20));
        phdr.u16(0); phdr.u16(0); phdr.u16(0);
        phdr.u32(0); phdr.u32(0); phdr.u32(0);
        phdr.fixedStr20("EOP");
        phdr.u16(0); phdr.u16(0); phdr.u16(1);
        phdr.u32(0); phdr.u32(0); phdr.u32(0);
        pdtaList.chunk("phdr", phdr.buf);

        // pbag (4 bytes * 2)
        ByteWriter pbag;
        pbag.u16(0); pbag.u16(0);
        pbag.u16(1); pbag.u16(0);
        pdtaList.chunk("pbag", pbag.buf);

        // pmod (10 bytes)
        ByteWriter pmod;
        for (int i = 0; i < 10; ++i) pmod.u8(0);
        pdtaList.chunk("pmod", pmod.buf);

        // pgen (4 bytes * 2): instrument = 0
        ByteWriter pgen;
        pgen.u16(41); pgen.u16(0);
        pgen.u16(0);  pgen.u16(0);
        pdtaList.chunk("pgen", pgen.buf);

        // inst (22 bytes * 2)
        ByteWriter inst;
        inst.fixedStr20(baseName.substr(0, 20));
        inst.u16(0);
        inst.fixedStr20("EOI");
        inst.u16(uint16_t(izones.size()));
        pdtaList.chunk("inst", inst.buf);

        // ibag & igen (6 generators por zona: keyRange=43, pan=17, releaseVolEnv=38, sampleModes=54, overridingRootKey=58, sampleID=53)
        ByteWriter ibag, igen;
        uint16_t genIdx = 0;
        for (const auto& iz : izones) {
            ibag.u16(genIdx);
            ibag.u16(0);

            // 43: keyRange
            igen.u16(43); igen.u8(iz.keyLow); igen.u8(iz.keyHigh);
            // 17: pan (-500..+500)
            igen.u16(17); igen.i16(iz.pan);
            // 38: releaseVolEnv = -281 timecents (~0.85s natural release)
            igen.u16(38); igen.i16(-281);
            // 54: sampleModes = 0 (no_loop)
            igen.u16(54); igen.u16(0);
            // 58: overridingRootKey
            igen.u16(58); igen.u16(iz.rootKey);
            // 53: sampleID (deve ser o ultimo generator da zona)
            igen.u16(53); igen.u16(iz.sampleIdx);

            genIdx += 6;
        }
        // Terminal ibag & igen
        ibag.u16(genIdx); ibag.u16(0);
        igen.u16(0); igen.u16(0);
        pdtaList.chunk("ibag", ibag.buf);

        ByteWriter imod;
        for (int i = 0; i < 10; ++i) imod.u8(0);
        pdtaList.chunk("imod", imod.buf);
        pdtaList.chunk("igen", igen.buf);

        // shdr (46 bytes * (N + 1))
        ByteWriter shdr;
        for (const auto& s : shdrs) {
            shdr.fixedStr20(s.name);
            shdr.u32(s.start);
            shdr.u32(s.end);
            shdr.u32(s.startLoop);
            shdr.u32(s.endLoop);
            shdr.u32(s.sampleRate);
            shdr.u8(s.origPitch);
            shdr.i8(s.pitchAdj);
            shdr.u16(s.sampleLink);
            shdr.u16(s.sampleType);
        }
        shdr.fixedStr20("EOS");
        shdr.u32(0); shdr.u32(0); shdr.u32(0); shdr.u32(0); shdr.u32(0);
        shdr.u8(0); shdr.i8(0); shdr.u16(0); shdr.u16(0);
        pdtaList.chunk("shdr", shdr.buf);
    }

    ByteWriter riff;
    riff.str4("RIFF");
    uint32_t totalRiffSize = uint32_t(4 + 8 + infoList.buf.size() + 8 + sdtaList.buf.size() + 8 + pdtaList.buf.size());
    riff.u32(totalRiffSize);
    riff.str4("sfbk");
    riff.chunk("LIST", infoList.buf);
    riff.chunk("LIST", sdtaList.buf);
    riff.chunk("LIST", pdtaList.buf);

    std::string sf2Path = outDir + "/" + baseName + ".sf2";
    std::ofstream sf2(sf2Path, std::ios::binary);
    sf2.write(reinterpret_cast<const char*>(riff.buf.data()), riff.buf.size());
    sf2.close();
    return true;
}

int main(int argc, char** argv) {
    if (argc < 2) return 1;
    std::ifstream listFile(argv[1]);
    std::string line;
    int total = 0, ok = 0;
    while (std::getline(listFile, line)) {
        if (line.empty()) continue;
        size_t t1 = line.find('\t');
        size_t t2 = line.find('\t', t1 + 1);
        if (t1 == std::string::npos || t2 == std::string::npos) continue;
        std::string nsmpPath = line.substr(0, t1);
        std::string outDir   = line.substr(t1 + 1, t2 - (t1 + 1));
        std::string baseName = line.substr(t2 + 1);
        total++;
        if (convertNsmp4ToSf2Sfz(nsmpPath, outDir, baseName)) {
            ok++;
            if (ok % 25 == 0 || ok <= 5) {
                printf("  [%3d/%3d] Convertido: %s.sf2 + .sfz\n", ok, total, baseName.c_str());
                fflush(stdout);
            }
        } else {
            printf("  [ERRO] Falha em: %s\n", nsmpPath.c_str());
        }
    }
    printf("=== CONVERSAO C++17 FINALIZADA: %d/%d novos .nsmp4 convertidos para .sf2 e .sfz! ===\n", ok, total);
    return 0;
}
