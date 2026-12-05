// ============================================================================
// nord2sf2.cpp — Conversor Universal Clavia Nord (.npno, .nsmp, .nsmp3, .nsmp4)
//                para SoundFont 2 (.sf2), SFZ (.sfz), WAVs (48000 Hz) e JSON (.json)
//                COM INTERFACE GRAFICA NATIVA LINUX (Zenity / Kdialog / YAD) E CLI
//
// Compilacao no Linux (zero dependencias externas alem do g++ padrao):
//   g++ -O3 -std=c++17 nord2sf2.cpp -o nord2sf2
//
// Como usar:
//   1. Interface Grafica (duplo clique no arquivo 'nord2sf2' ou rodar ./nord2sf2 sem argumentos):
//      Abre janelas graficas nativas do Linux para:
//      - Selecionar 1 ou varios arquivos da Nord (.nsmp4, .nsmp3, .nsmp, .npno)
//      - Escolher a pasta de destino onde salvar .sf2, .sfz, .json e <Nome>_samples/*.wav
//      - Escolher o modo de zonas (Zonas Originais da Nord ou 38 zonas por canal / 76 em estereo)
//      - Mostra barra de progresso grafica e resumo final!
//   2. Linha de comando (Terminal):
//      ./nord2sf2 -o ./convertidos arquivo1.nsmp4 arquivo2.nsmp3
// ============================================================================

#include "ClaviaUniversalDecoder.hpp"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cmath>
#include <vector>
#include <string>
#include <fstream>
#include <sstream>
#include <algorithm>
#include <map>
#include <filesystem>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

namespace fs = std::filesystem;

namespace {

static const char* kNoteNames[12] = {
    "C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"
};

std::string midiNoteToName(int note) {
    note = std::clamp(note, 0, 127);
    int octave = (note / 12) - 1;
    int semi = note % 12;
    char buf[16];
    std::snprintf(buf, sizeof(buf), "%s%d", kNoteNames[semi], octave);
    return std::string(buf);
}

std::string toLowerAscii(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return s;
}

std::string trimString(const std::string& s) {
    size_t b = 0;
    while (b < s.size() && (s[b] == ' ' || s[b] == '\t' || s[b] == '\r' || s[b] == '\n')) b++;
    size_t e = s.size();
    while (e > b && (s[e - 1] == ' ' || s[e - 1] == '\t' || s[e - 1] == '\r' || s[e - 1] == '\n')) e--;
    return s.substr(b, e - b);
}

std::string jsonEscape(const std::string& s) {
    std::ostringstream o;
    for (unsigned char c : s) {
        switch (c) {
            case '"':  o << "\\\""; break;
            case '\\': o << "\\\\"; break;
            case '\b': o << "\\b";  break;
            case '\f': o << "\\f";  break;
            case '\n': o << "\\n";  break;
            case '\r': o << "\\r";  break;
            case '\t': o << "\\t";  break;
            default:
                if (c < 0x20) {
                    char hex[8];
                    std::snprintf(hex, sizeof(hex), "\\u%04x", unsigned(c));
                    o << hex;
                } else {
                    o << char(c);
                }
                break;
        }
    }
    return o.str();
}

std::string shellEscapeSingleQuotes(const std::string& s) {
    std::string out = "'";
    for (char c : s) {
        if (c == '\'') out += "'\\''";
        else out.push_back(c);
    }
    out.push_back('\'');
    return out;
}

void makeDirectoriesRecursive(const std::string& dirPath) {
    if (dirPath.empty()) return;
    std::error_code ec;
    fs::create_directories(dirPath, ec);
}

std::string getFileBaseNameNoExt(const std::string& path) {
    size_t slash = path.find_last_of("/\\");
    std::string fname = (slash == std::string::npos) ? path : path.substr(slash + 1);
    size_t dot = fname.find_last_of('.');
    if (dot != std::string::npos && dot > 0) {
        return fname.substr(0, dot);
    }
    return fname;
}

std::string getFileExtensionLower(const std::string& path) {
    size_t dot = path.find_last_of('.');
    if (dot == std::string::npos) return "";
    return toLowerAscii(path.substr(dot));
}

std::string getParentDir(const std::string& path) {
    size_t slash = path.find_last_of("/\\");
    if (slash == std::string::npos) return ".";
    if (slash == 0) return "/";
    return path.substr(0, slash);
}

bool isNordSampleExtension(const std::string& extLower) {
    return extLower == ".nsmp4" || extLower == ".nsmp3" ||
           extLower == ".nsmp"  || extLower == ".npno"  ||
           extLower == ".ns4p";
}

// Procura recursivamente ou na pasta atual todos os arquivos Nord (.nsmp4, .nsmp3, .nsmp, .npno)
std::vector<std::string> scanDirectoryForNordFiles(const std::string& dirPath) {
    std::vector<std::string> found;
    std::error_code ec;
    if (!fs::exists(dirPath, ec) || !fs::is_directory(dirPath, ec)) return found;
    for (const auto& entry : fs::directory_iterator(dirPath, ec)) {
        if (entry.is_regular_file(ec)) {
            std::string p = entry.path().string();
            if (isNordSampleExtension(getFileExtensionLower(p))) {
                found.push_back(p);
            }
        }
    }
    std::sort(found.begin(), found.end());
    return found;
}

// Detecta se o arquivo Nord e de natureza Percussiva / Decaimento Natural (Piano, EP, Clav, Guitar, Bell, Pluck)
// ou Sustentada (Pad, Strings, Organ, Choir, Brass, Synth)
bool isNaturalDecayPianoLike(const std::string& baseName,
                             const std::string& extLower,
                             const std::vector<clavia::DecodedZone>& zones) {
    if (extLower == ".npno") return true;

    std::string low = toLowerAscii(baseName);
    const char* pianoKeywords[] = {
        "piano", "pno", "grand", "upright", "honk", "epiano", "rhodes",
        "wurli", "clav", "harpsi", "cp80", "m1_korg", "bell", "marimba",
        "vibe", "xylophone", "kalimba", "guitar", "harp", "pluck"
    };
    const char* sustainKeywords[] = {
        "pad", "string", "str ", "orchstr", "swingstr", "choir", "organ",
        "brass", "flute", "horn", "lead", "synth", "ambient", "ensemble"
    };

    for (const char* kw : sustainKeywords) {
        if (low.find(kw) != std::string::npos) return false;
    }
    for (const char* kw : pianoKeywords) {
        if (low.find(kw) != std::string::npos) return true;
    }

    int loopedWithoutDecay = 0;
    for (const auto& z : zones) {
        if (z.hasLoop && z.loopDecayPerSample <= 0.0f) {
            loopedWithoutDecay++;
        }
    }
    return loopedWithoutDecay == 0;
}

// Interpolacao Hermite Cubica de 4 pontos para reamostragem 44100 Hz -> 48000 Hz de alta fidelidade
inline float cubicHermite(float y0, float y1, float y2, float y3, float t) {
    float c0 = y1;
    float c1 = 0.5f * (y2 - y0);
    float c2 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
    float c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2);
    return ((c3 * t + c2) * t + c1) * t + c0;
}

std::vector<int16_t> resampleChannelHermite(const std::vector<int16_t>& src,
                                            uint32_t srcRate,
                                            uint32_t dstRate) {
    if (src.empty() || srcRate == 0 || dstRate == 0 || srcRate == dstRate) {
        return src;
    }
    double ratio = static_cast<double>(dstRate) / static_cast<double>(srcRate);
    size_t dstFrames = std::max<size_t>(1, static_cast<size_t>(std::llround(src.size() * ratio)));
    std::vector<int16_t> dst(dstFrames);
    int n = static_cast<int>(src.size());

    for (size_t i = 0; i < dstFrames; ++i) {
        double srcPos = static_cast<double>(i) / ratio;
        int idx1 = static_cast<int>(std::floor(srcPos));
        float frac = static_cast<float>(srcPos - idx1);

        int idx0  = std::clamp(idx1 - 1, 0, n - 1);
        int idx1c = std::clamp(idx1,     0, n - 1);
        int idx2  = std::clamp(idx1 + 1, 0, n - 1);
        int idx3  = std::clamp(idx1 + 2, 0, n - 1);

        float val = cubicHermite(
            static_cast<float>(src[idx0]),
            static_cast<float>(src[idx1c]),
            static_cast<float>(src[idx2]),
            static_cast<float>(src[idx3]),
            frac);
        int32_t iv = static_cast<int32_t>(std::lround(val));
        dst[i] = static_cast<int16_t>(std::clamp(iv, -32768, 32767));
    }
    return dst;
}

void resampleZoneToTargetRate(clavia::DecodedZone& z, uint32_t targetRate) {
    if (targetRate == 0 || static_cast<uint32_t>(z.sampleRate) == targetRate || z.pcmLeft.empty()) {
        return;
    }
    uint32_t oldRate = static_cast<uint32_t>(z.sampleRate);
    double ratio = static_cast<double>(targetRate) / static_cast<double>(oldRate);

    z.pcmLeft = resampleChannelHermite(z.pcmLeft, oldRate, targetRate);
    if (z.numChannels == 2 && !z.pcmRight.empty()) {
        z.pcmRight = resampleChannelHermite(z.pcmRight, oldRate, targetRate);
    } else {
        z.pcmRight = z.pcmLeft;
    }

    size_t nFrames = z.pcmLeft.size();
    if (z.hasLoop && nFrames > 16) {
        uint32_t newStart = static_cast<uint32_t>(std::llround(z.loopStartFrame * ratio));
        uint32_t newEnd   = static_cast<uint32_t>(std::llround(z.loopEndFrame   * ratio));
        newStart = std::min<uint32_t>(newStart, static_cast<uint32_t>(nFrames - 2));
        newEnd   = std::clamp<uint32_t>(newEnd, newStart + 1, static_cast<uint32_t>(nFrames - 1));
        z.loopStartFrame = newStart;
        z.loopEndFrame   = newEnd;
        if (z.loopDecayPerSample > 0.0f) {
            z.loopDecayPerSample = static_cast<float>(z.loopDecayPerSample / ratio);
        }
    } else {
        z.loopStartFrame = 0;
        z.loopEndFrame   = (nFrames > 0) ? static_cast<uint32_t>(nFrames - 1) : 0;
    }
    z.sampleRate = static_cast<int>(targetRate);
}

std::vector<clavia::DecodedZone> normalizeAndLimitZones(std::vector<clavia::DecodedZone> zones,
                                                        int maxZones) {
    if (zones.empty()) return zones;

    std::sort(zones.begin(), zones.end(), [](const clavia::DecodedZone& a, const clavia::DecodedZone& b) {
        if (a.rootKey != b.rootKey) return a.rootKey < b.rootKey;
        return a.keyLow < b.keyLow;
    });

    if (maxZones > 0 && static_cast<int>(zones.size()) > maxZones) {
        std::vector<clavia::DecodedZone> reduced;
        reduced.reserve(maxZones);
        size_t total = zones.size();
        for (int i = 0; i < maxZones; ++i) {
            size_t idx = (static_cast<size_t>(i) * (total - 1)) / std::max(1, maxZones - 1);
            reduced.push_back(std::move(zones[idx]));
        }
        zones = std::move(reduced);
    }

    if (zones.size() == 1) {
        zones[0].keyLow = 0;
        zones[0].keyHigh = 127;
    } else {
        zones.front().keyLow = 0;
        for (size_t i = 0; i + 1 < zones.size(); ++i) {
            if (zones[i].keyHigh + 1 != zones[i + 1].keyLow ||
                zones[i].keyHigh < zones[i].keyLow) {
                int mid = (zones[i].rootKey + zones[i + 1].rootKey) / 2;
                mid = std::clamp(mid, zones[i].keyLow, 126);
                zones[i].keyHigh = mid;
                zones[i + 1].keyLow = mid + 1;
            }
        }
        zones.back().keyHigh = 127;
    }

    return zones;
}

struct ByteWriter {
    std::vector<uint8_t> buf;
    void u8(uint8_t v) { buf.push_back(v); }
    void i8(int8_t v)  { buf.push_back(static_cast<uint8_t>(v)); }
    void u16(uint16_t v) {
        buf.push_back(static_cast<uint8_t>(v & 0xFF));
        buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
    }
    void i16(int16_t v) { u16(static_cast<uint16_t>(v)); }
    void u32(uint32_t v) {
        buf.push_back(static_cast<uint8_t>(v & 0xFF));
        buf.push_back(static_cast<uint8_t>((v >> 8) & 0xFF));
        buf.push_back(static_cast<uint8_t>((v >> 16) & 0xFF));
        buf.push_back(static_cast<uint8_t>((v >> 24) & 0xFF));
    }
    void str4(const char* s) {
        buf.insert(buf.end(), s, s + 4);
    }
    void fixedStr20(const std::string& s) {
        for (size_t i = 0; i < 20; ++i) {
            buf.push_back(i < s.size() ? static_cast<uint8_t>(s[i]) : 0);
        }
    }
    void bytes(const void* p, size_t n) {
        const uint8_t* b = reinterpret_cast<const uint8_t*>(p);
        buf.insert(buf.end(), b, b + n);
    }
    void chunk(const char* id, const std::vector<uint8_t>& payload) {
        str4(id);
        uint32_t sz = static_cast<uint32_t>(payload.size());
        u32(sz);
        buf.insert(buf.end(), payload.begin(), payload.end());
        if (sz & 1) u8(0);
    }
};

void writeWavFileWithSmplChunk(const std::string& path,
                               const clavia::DecodedZone& z) {
    size_t nframes = z.pcmLeft.size();
    uint32_t nch = (z.numChannels == 2) ? 2u : 1u;
    uint32_t sr = static_cast<uint32_t>(z.sampleRate);
    uint32_t dataBytes = static_cast<uint32_t>(nframes * nch * 2);

    ByteWriter smplChunk;
    smplChunk.u32(0);
    smplChunk.u32(0);
    smplChunk.u32(static_cast<uint32_t>(1000000000ULL / std::max(1u, sr)));
    smplChunk.u32(static_cast<uint32_t>(std::clamp(z.rootKey, 0, 127)));
    smplChunk.u32(0);
    smplChunk.u32(0);
    smplChunk.u32(0);
    smplChunk.u32(z.hasLoop ? 1u : 0u);
    smplChunk.u32(0);
    if (z.hasLoop) {
        smplChunk.u32(0);
        smplChunk.u32(0);
        smplChunk.u32(z.loopStartFrame);
        smplChunk.u32(z.loopEndFrame);
        smplChunk.u32(0);
        smplChunk.u32(0);
    }

    uint32_t totalRiffPayload = 4 + (8 + 16) + (8 + dataBytes) + (8 + static_cast<uint32_t>(smplChunk.buf.size()));

    ByteWriter w;
    w.str4("RIFF");
    w.u32(totalRiffPayload);
    w.str4("WAVE");

    w.str4("fmt ");
    w.u32(16);
    w.u16(1);
    w.u16(static_cast<uint16_t>(nch));
    w.u32(sr);
    w.u32(sr * nch * 2);
    w.u16(static_cast<uint16_t>(nch * 2));
    w.u16(16);

    w.str4("data");
    w.u32(dataBytes);
    if (nch == 1) {
        w.bytes(z.pcmLeft.data(), nframes * 2);
    } else {
        std::vector<int16_t> inter(nframes * 2);
        for (size_t i = 0; i < nframes; ++i) {
            inter[i * 2]     = z.pcmLeft[i];
            inter[i * 2 + 1] = (i < z.pcmRight.size()) ? z.pcmRight[i] : z.pcmLeft[i];
        }
        w.bytes(inter.data(), inter.size() * 2);
    }

    w.chunk("smpl", smplChunk.buf);

    std::ofstream f(path, std::ios::binary);
    f.write(reinterpret_cast<const char*>(w.buf.data()), static_cast<std::streamsize>(w.buf.size()));
}

int16_t secondsToSf2Timecents(double seconds) {
    if (seconds <= 0.001) return -12000;
    double tc = 1200.0 * std::log2(seconds);
    return static_cast<int16_t>(std::clamp(std::lround(tc), -12000L, 8000L));
}

struct ConversionConfig {
    uint32_t targetSampleRate = 48000;
    int maxZonesPerChannel = 0;
};

bool convertNordFileToSf2SfzJson(const std::string& nordPath,
                                 const std::string& outDir,
                                 const std::string& baseName,
                                 const ConversionConfig& cfg) {
    std::ifstream f(nordPath, std::ios::binary | std::ios::ate);
    if (!f) {
        std::fprintf(stderr, "[ERRO] Nao foi possivel abrir arquivo: %s\n", nordPath.c_str());
        return false;
    }
    size_t fileSize = static_cast<size_t>(f.tellg());
    if (fileSize < 64) return false;

    std::vector<uint8_t> rawBytes(fileSize);
    f.seekg(0);
    f.read(reinterpret_cast<char*>(rawBytes.data()), static_cast<std::streamsize>(fileSize));
    f.close();

    std::vector<clavia::DecodedZone> decodedZones;
    if (!clavia::ClaviaUniversalDecoder::decodeFile(rawBytes.data(), rawBytes.size(), decodedZones) ||
        decodedZones.empty()) {
        std::fprintf(stderr, "[ERRO] Falha ao decodificar bitstream Clavia Nord: %s\n", nordPath.c_str());
        return false;
    }

    std::string extLower = getFileExtensionLower(nordPath);
    int sourceSampleRate = decodedZones.front().sampleRate;
    int originalZoneCount = static_cast<int>(decodedZones.size());
    bool isStereoInstrument = false;
    for (const auto& z : decodedZones) {
        if (z.numChannels == 2) {
            isStereoInstrument = true;
            break;
        }
    }

    std::vector<clavia::DecodedZone> zones = normalizeAndLimitZones(std::move(decodedZones), cfg.maxZonesPerChannel);

    for (auto& z : zones) {
        resampleZoneToTargetRate(z, cfg.targetSampleRate);
    }

    bool naturalPianoDecay = isNaturalDecayPianoLike(baseName, extLower, zones);

    double ampegHoldSec    = naturalPianoDecay ? 0.35  : 0.001;
    double ampegDecaySec   = naturalPianoDecay ? 14.00 : 0.50;
    double ampegSustainPct = naturalPianoDecay ? 0.0   : 100.0;
    double ampegReleaseSec = naturalPianoDecay ? 1.15  : 0.85;

    int16_t sf2HoldTc    = secondsToSf2Timecents(ampegHoldSec);
    int16_t sf2DecayTc   = secondsToSf2Timecents(ampegDecaySec);
    int16_t sf2SustainCb = naturalPianoDecay ? 1000 : 0;
    int16_t sf2ReleaseTc = secondsToSf2Timecents(ampegReleaseSec);

    makeDirectoriesRecursive(outDir);
    std::string smpDirName = baseName + "_samples";
    std::string smpDirPath = outDir + "/" + smpDirName;
    makeDirectoriesRecursive(smpDirPath);

    std::string sfzPath = outDir + "/" + baseName + ".sfz";
    std::ofstream sfz(sfzPath);
    sfz << "// ============================================================================\n"
        << "// Clavia Nord Universal Decoded Instrument: " << baseName << "\n"
        << "// Source Format: " << extLower << " | Channels: " << (isStereoInstrument ? "Stereo (2ch)" : "Mono (1ch)") << "\n"
        << "// Sample Rate: " << cfg.targetSampleRate << " Hz | Profile: "
        << (naturalPianoDecay ? "Natural Piano Decay" : "Sustained / Looped") << "\n"
        << "// ============================================================================\n\n"
        << "<global>\n"
        << "ampeg_attack=0.001\n"
        << "ampeg_hold=" << ampegHoldSec << "\n"
        << "ampeg_decay=" << ampegDecaySec << "\n"
        << "ampeg_sustain=" << ampegSustainPct << "\n"
        << "ampeg_release=" << ampegReleaseSec << "\n\n";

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
        uint16_t sampleType;
    };

    struct Sf2InstZone {
        uint8_t  keyLow;
        uint8_t  keyHigh;
        uint8_t  rootKey;
        int16_t  pan;
        uint16_t sampleModes;
        int16_t  holdTc;
        int16_t  decayTc;
        int16_t  sustainCb;
        int16_t  releaseTc;
        uint16_t sampleIdx;
    };

    std::vector<int16_t> smplPool;
    std::vector<Sf2SampleHdr> shdrs;
    std::vector<Sf2InstZone> izones;

    struct ZoneJsonRecord {
        int index;
        int strokeId;
        int rootKey;
        std::string rootNoteName;
        int keyLow;
        std::string keyLowName;
        int keyHigh;
        std::string keyHighName;
        int numChannels;
        int sampleRate;
        size_t numFrames;
        double durationSec;
        bool hasLoop;
        uint32_t loopStartFrame;
        uint32_t loopEndFrame;
        float loopDecayPerSample;
        std::string wavRelativePath;
    };
    std::vector<ZoneJsonRecord> jsonZones;

    for (size_t zi = 0; zi < zones.size(); ++zi) {
        const auto& z = zones[zi];
        size_t nFrames = z.pcmLeft.size();

        char wavName[96];
        std::snprintf(wavName, sizeof(wavName), "zone_%03zu_k%03d_%03d_r%03d_%s.wav",
                      zi + 1, z.keyLow, z.keyHigh, z.rootKey,
                      midiNoteToName(z.rootKey).c_str());

        std::string wavFullPath = smpDirPath + "/" + wavName;
        std::string wavRelPath  = smpDirName + "/" + wavName;
        writeWavFileWithSmplChunk(wavFullPath, z);

        sfz << "<region>\n"
            << "sample=" << wavRelPath << "\n"
            << "lokey=" << z.keyLow << " hikey=" << z.keyHigh
            << " pitch_keycenter=" << z.rootKey << "\n";
        if (z.hasLoop && z.loopStartFrame < z.loopEndFrame && z.loopEndFrame < nFrames) {
            sfz << "loop_mode=loop_continuous\n"
                << "loop_start=" << z.loopStartFrame << "\n"
                << "loop_end=" << z.loopEndFrame << "\n";
        } else {
            sfz << "loop_mode=no_loop\n";
        }
        sfz << "\n";

        int16_t zoneDecayTc   = sf2DecayTc;
        int16_t zoneSustainCb = sf2SustainCb;
        if (z.hasLoop && !naturalPianoDecay) {
            // Timbres sustentados (Pads, Strings, Sanfonas, Orgãos): sustain de 100% (0 cB)
            zoneSustainCb = 0;
        } else if (z.hasLoop && naturalPianoDecay && z.loopDecayPerSample > 0.0f && z.loopDecayPerSample < 0.999999f) {
            double lossPerSample = 1.0 - static_cast<double>(z.loopDecayPerSample);
            double decaySamples60dB = 6.907755 / std::max(1e-7, lossPerSample);
            double decaySeconds = std::clamp(decaySamples60dB / static_cast<double>(z.sampleRate), 3.5, 25.0);
            zoneDecayTc = secondsToSf2Timecents(decaySeconds);
            zoneSustainCb = 1000;
        }

        uint16_t sampleMode = (z.hasLoop && z.loopStartFrame < z.loopEndFrame && z.loopEndFrame < nFrames) ? 1u : 0u;
        uint32_t relLoopStart = (sampleMode == 1u) ? z.loopStartFrame : 8u;
        uint32_t relLoopEnd   = (sampleMode == 1u) ? z.loopEndFrame   : static_cast<uint32_t>(std::max<size_t>(16, nFrames - 8));

        if (z.numChannels == 1) {
            uint32_t sStart = static_cast<uint32_t>(smplPool.size());
            smplPool.insert(smplPool.end(), z.pcmLeft.begin(), z.pcmLeft.end());
            uint32_t sEnd = static_cast<uint32_t>(smplPool.size());
            for (int p = 0; p < 46; ++p) smplPool.push_back(0);

            uint16_t sIdx = static_cast<uint16_t>(shdrs.size());
            char sName[24];
            std::snprintf(sName, sizeof(sName), "Z%03zu_M_%s", zi + 1, midiNoteToName(z.rootKey).c_str());

            shdrs.push_back({
                sName, sStart, sEnd, sStart + relLoopStart, sStart + relLoopEnd,
                static_cast<uint32_t>(z.sampleRate), static_cast<uint8_t>(z.rootKey), 0, 0, 1
            });

            izones.push_back({
                static_cast<uint8_t>(z.keyLow), static_cast<uint8_t>(z.keyHigh),
                static_cast<uint8_t>(z.rootKey), 0, sampleMode,
                sf2HoldTc, zoneDecayTc, zoneSustainCb, sf2ReleaseTc, sIdx
            });
        } else {
            uint32_t sStartL = static_cast<uint32_t>(smplPool.size());
            smplPool.insert(smplPool.end(), z.pcmLeft.begin(), z.pcmLeft.end());
            uint32_t sEndL = static_cast<uint32_t>(smplPool.size());
            for (int p = 0; p < 46; ++p) smplPool.push_back(0);

            uint32_t sStartR = static_cast<uint32_t>(smplPool.size());
            smplPool.insert(smplPool.end(), z.pcmRight.begin(), z.pcmRight.end());
            uint32_t sEndR = static_cast<uint32_t>(smplPool.size());
            for (int p = 0; p < 46; ++p) smplPool.push_back(0);

            uint16_t idxL = static_cast<uint16_t>(shdrs.size());
            uint16_t idxR = static_cast<uint16_t>(shdrs.size() + 1);
            char sNameL[24], sNameR[24];
            std::snprintf(sNameL, sizeof(sNameL), "Z%03zu_L_%s", zi + 1, midiNoteToName(z.rootKey).c_str());
            std::snprintf(sNameR, sizeof(sNameR), "Z%03zu_R_%s", zi + 1, midiNoteToName(z.rootKey).c_str());

            shdrs.push_back({
                sNameL, sStartL, sEndL, sStartL + relLoopStart, sStartL + relLoopEnd,
                static_cast<uint32_t>(z.sampleRate), static_cast<uint8_t>(z.rootKey), 0, idxR, 4
            });
            shdrs.push_back({
                sNameR, sStartR, sEndR, sStartR + relLoopStart, sStartR + relLoopEnd,
                static_cast<uint32_t>(z.sampleRate), static_cast<uint8_t>(z.rootKey), 0, idxL, 2
            });

            izones.push_back({
                static_cast<uint8_t>(z.keyLow), static_cast<uint8_t>(z.keyHigh),
                static_cast<uint8_t>(z.rootKey), -500, sampleMode,
                sf2HoldTc, zoneDecayTc, zoneSustainCb, sf2ReleaseTc, idxL
            });
            izones.push_back({
                static_cast<uint8_t>(z.keyLow), static_cast<uint8_t>(z.keyHigh),
                static_cast<uint8_t>(z.rootKey), +500, sampleMode,
                sf2HoldTc, zoneDecayTc, zoneSustainCb, sf2ReleaseTc, idxR
            });
        }

        jsonZones.push_back({
            static_cast<int>(zi + 1), z.strokeId, z.rootKey, midiNoteToName(z.rootKey),
            z.keyLow, midiNoteToName(z.keyLow), z.keyHigh, midiNoteToName(z.keyHigh),
            z.numChannels, z.sampleRate, nFrames,
            static_cast<double>(nFrames) / static_cast<double>(std::max(1, z.sampleRate)),
            sampleMode == 1u, z.loopStartFrame, z.loopEndFrame, z.loopDecayPerSample, wavRelPath
        });
    }
    sfz.close();

    // 2. Construir arquivo .sf2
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
        std::string isftStr = std::string("ClaviaNord2SF2 Universal Converter 48kHz\0", 41);
        if (isftStr.size() & 1) isftStr.push_back('\0');
        ByteWriter isft; isft.bytes(isftStr.data(), isftStr.size());
        infoList.chunk("ISFT", isft.buf);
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
        ByteWriter phdr;
        phdr.fixedStr20(baseName.substr(0, 20));
        phdr.u16(0); phdr.u16(0); phdr.u16(0);
        phdr.u32(0); phdr.u32(0); phdr.u32(0);
        phdr.fixedStr20("EOP");
        phdr.u16(0); phdr.u16(0); phdr.u16(1);
        phdr.u32(0); phdr.u32(0); phdr.u32(0);
        pdtaList.chunk("phdr", phdr.buf);

        ByteWriter pbag;
        pbag.u16(0); pbag.u16(0);
        pbag.u16(1); pbag.u16(0);
        pdtaList.chunk("pbag", pbag.buf);

        ByteWriter pmod;
        for (int i = 0; i < 10; ++i) pmod.u8(0);
        pdtaList.chunk("pmod", pmod.buf);

        ByteWriter pgen;
        pgen.u16(41); pgen.u16(0);
        pgen.u16(0);  pgen.u16(0);
        pdtaList.chunk("pgen", pgen.buf);

        ByteWriter inst;
        inst.fixedStr20(baseName.substr(0, 20));
        inst.u16(0);
        inst.fixedStr20("EOI");
        inst.u16(static_cast<uint16_t>(izones.size()));
        pdtaList.chunk("inst", inst.buf);

        ByteWriter ibag, igen;
        uint16_t genIdx = 0;
        for (const auto& iz : izones) {
            ibag.u16(genIdx);
            ibag.u16(0);

            igen.u16(43); igen.u8(iz.keyLow); igen.u8(iz.keyHigh);
            igen.u16(17); igen.i16(iz.pan);
            igen.u16(35); igen.i16(iz.holdTc);
            igen.u16(36); igen.i16(iz.decayTc);
            igen.u16(37); igen.i16(iz.sustainCb);
            igen.u16(38); igen.i16(iz.releaseTc);
            igen.u16(54); igen.u16(iz.sampleModes);
            igen.u16(58); igen.u16(iz.rootKey);
            igen.u16(53); igen.u16(iz.sampleIdx);

            genIdx += 9;
        }
        ibag.u16(genIdx); ibag.u16(0);
        igen.u16(0); igen.u16(0);
        pdtaList.chunk("ibag", ibag.buf);

        ByteWriter imod;
        for (int i = 0; i < 10; ++i) imod.u8(0);
        pdtaList.chunk("imod", imod.buf);
        pdtaList.chunk("igen", igen.buf);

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
    uint32_t totalRiffSize = static_cast<uint32_t>(
        4 + 8 + infoList.buf.size() + 8 + sdtaList.buf.size() + 8 + pdtaList.buf.size());
    riff.u32(totalRiffSize);
    riff.str4("sfbk");
    riff.chunk("LIST", infoList.buf);
    riff.chunk("LIST", sdtaList.buf);
    riff.chunk("LIST", pdtaList.buf);

    std::string sf2Path = outDir + "/" + baseName + ".sf2";
    std::ofstream sf2(sf2Path, std::ios::binary);
    sf2.write(reinterpret_cast<const char*>(riff.buf.data()), static_cast<std::streamsize>(riff.buf.size()));
    sf2.close();

    // 3. Gravar arquivo .json
    std::string jsonPath = outDir + "/" + baseName + ".json";
    std::ofstream jf(jsonPath);
    jf << "{\n"
       << "  \"instrument_name\": \"" << jsonEscape(baseName) << "\",\n"
       << "  \"source_file\": \"" << jsonEscape(nordPath) << "\",\n"
       << "  \"source_format\": \"" << jsonEscape(extLower) << "\",\n"
       << "  \"channel_mode\": \"" << (isStereoInstrument ? "stereo" : "mono") << "\",\n"
       << "  \"num_channels\": " << (isStereoInstrument ? 2 : 1) << ",\n"
       << "  \"source_sample_rate_hz\": " << sourceSampleRate << ",\n"
       << "  \"output_sample_rate_hz\": " << cfg.targetSampleRate << ",\n"
       << "  \"envelope_profile\": \"" << (naturalPianoDecay ? "natural_piano_decay" : "sustained_loop") << "\",\n"
       << "  \"envelope_params\": {\n"
       << "    \"attack_sec\": 0.001,\n"
       << "    \"hold_sec\": " << ampegHoldSec << ",\n"
       << "    \"decay_sec\": " << ampegDecaySec << ",\n"
       << "    \"sustain_percent\": " << ampegSustainPct << ",\n"
       << "    \"release_sec\": " << ampegReleaseSec << "\n"
       << "  },\n"
       << "  \"original_zone_count\": " << originalZoneCount << ",\n"
       << "  \"exported_zone_count\": " << zones.size() << ",\n"
       << "  \"sf2_total_sample_headers\": " << shdrs.size() << ",\n"
       << "  \"sf2_total_instrument_zones\": " << izones.size() << ",\n"
       << "  \"outputs\": {\n"
       << "    \"sf2_file\": \"" << jsonEscape(baseName + ".sf2") << "\",\n"
       << "    \"sfz_file\": \"" << jsonEscape(baseName + ".sfz") << "\",\n"
       << "    \"json_file\": \"" << jsonEscape(baseName + ".json") << "\",\n"
       << "    \"wav_folder\": \"" << jsonEscape(smpDirName) << "\"\n"
       << "  },\n"
       << "  \"zones\": [\n";

    for (size_t i = 0; i < jsonZones.size(); ++i) {
        const auto& jz = jsonZones[i];
        jf << "    {\n"
           << "      \"zone_index\": " << jz.index << ",\n"
           << "      \"stroke_id\": " << jz.strokeId << ",\n"
           << "      \"root_key\": " << jz.rootKey << ",\n"
           << "      \"root_note\": \"" << jz.rootNoteName << "\",\n"
           << "      \"key_low\": " << jz.keyLow << ",\n"
           << "      \"key_low_note\": \"" << jz.keyLowName << "\",\n"
           << "      \"key_high\": " << jz.keyHigh << ",\n"
           << "      \"key_high_note\": \"" << jz.keyHighName << "\",\n"
           << "      \"channels\": " << jz.numChannels << ",\n"
           << "      \"sample_rate_hz\": " << jz.sampleRate << ",\n"
           << "      \"num_frames\": " << jz.numFrames << ",\n"
           << "      \"duration_sec\": " << jz.durationSec << ",\n"
           << "      \"has_loop\": " << (jz.hasLoop ? "true" : "false") << ",\n"
           << "      \"loop_start_frame\": " << jz.loopStartFrame << ",\n"
           << "      \"loop_end_frame\": " << jz.loopEndFrame << ",\n"
           << "      \"loop_decay_per_sample\": " << jz.loopDecayPerSample << ",\n"
           << "      \"wav_file\": \"" << jsonEscape(jz.wavRelativePath) << "\"\n"
           << "    }" << (i + 1 < jsonZones.size() ? "," : "") << "\n";
    }
    jf << "  ]\n}\n";
    jf.close();

    std::printf("  [OK] %s (%s, %zu zonas -> %zu headers SF2 @ %u Hz, perfil: %s)\n"
                "       -> %s\n"
                "       -> %s\n"
                "       -> %s\n"
                "       -> %s/ (%zu WAVs)\n",
                baseName.c_str(),
                isStereoInstrument ? "STEREO" : "MONO",
                zones.size(),
                shdrs.size(),
                cfg.targetSampleRate,
                naturalPianoDecay ? "Piano/Decaimento Natural" : "Sustain/Loop",
                sf2Path.c_str(),
                sfzPath.c_str(),
                jsonPath.c_str(),
                smpDirPath.c_str(),
                zones.size());
    std::fflush(stdout);
    return true;
}

// ============================================================================
// INTERFACE GRAFICA NATIVA LINUX (Zenity / YAD / Kdialog / Python3-Tkinter)
// ============================================================================

bool commandExists(const char* cmd) {
    std::string check = std::string("command -v ") + cmd + " >/dev/null 2>&1";
    return std::system(check.c_str()) == 0;
}

std::string runCommandCaptureStdout(const std::string& cmd, int& exitCode) {
    std::string result;
    FILE* pipe = popen(cmd.c_str(), "r");
    if (!pipe) {
        exitCode = -1;
        return "";
    }
    char buffer[1024];
    while (std::fgets(buffer, sizeof(buffer), pipe) != nullptr) {
        result += buffer;
    }
    int status = pclose(pipe);
    exitCode = WIFEXITED(status) ? WEXITSTATUS(status) : -1;
    return trimString(result);
}

std::vector<std::string> splitStringByChar(const std::string& s, char delim) {
    std::vector<std::string> elems;
    std::stringstream ss(s);
    std::string item;
    while (std::getline(ss, item, delim)) {
        std::string t = trimString(item);
        if (!t.empty()) elems.push_back(t);
    }
    return elems;
}

int runLinuxGuiInteractive() {
    bool hasDisplay = (std::getenv("DISPLAY") != nullptr || std::getenv("WAYLAND_DISPLAY") != nullptr);
    bool hasZenity  = hasDisplay && commandExists("zenity");
    bool hasYad     = hasDisplay && !hasZenity && commandExists("yad");
    bool hasKdialog = hasDisplay && !hasZenity && !hasYad && commandExists("kdialog");

    if (hasZenity || hasYad) {
        std::string tool = hasZenity ? "zenity" : "yad";

        // 1. Selecionar arquivos Nord (.nsmp4, .nsmp3, .nsmp, .npno)
        int code = 0;
        std::string fileCmd = tool +
            " --file-selection --multiple --separator='|'"
            " --title='Conversor Clavia Nord -> SF2 / SFZ / WAV (48kHz) / JSON'"
            " --file-filter='Arquivos Clavia Nord (*.nsmp4 *.nsmp3 *.nsmp *.npno *.ns4p) | *.nsmp4 *.nsmp3 *.nsmp *.npno *.ns4p *.NSMP4 *.NSMP3 *.NSMP *.NPNO'"
            " --file-filter='Todos os arquivos | *' 2>/dev/null";
        std::string filesOut = runCommandCaptureStdout(fileCmd, code);
        if (code != 0 || filesOut.empty()) {
            return 0; // Usuario cancelou
        }
        std::vector<std::string> selectedFiles = splitStringByChar(filesOut, '|');
        if (selectedFiles.empty()) return 0;

        // 2. Selecionar pasta de saida
        std::string defaultOutDir = getParentDir(selectedFiles[0]) + "/convertidos";
        makeDirectoriesRecursive(defaultOutDir);
        std::string dirCmd = tool +
            " --file-selection --directory"
            " --title='Escolha a pasta onde salvar os SoundFonts (.sf2, .sfz, .json e WAVs)'"
            " --filename=" + shellEscapeSingleQuotes(defaultOutDir + "/") + " 2>/dev/null";
        std::string outDir = runCommandCaptureStdout(dirCmd, code);
        if (code != 0 || outDir.empty()) {
            outDir = defaultOutDir;
        }

        // 3. Escolher modo de zonas (Original da Nord vs 38 zonas por canal / 76 estereo)
        std::string modeCmd = tool +
            " --list --radiolist --width=680 --height=280"
            " --title='Configuracao de Zonas e Taxa de Amostragem (48000 Hz)'"
            " --text='Como deseja mapear as amostras no SoundFont (.sf2 e .sfz)?'"
            " --column='' --column='Modo' --column='Descricao'"
            " TRUE 'ORIGINAL' '100% Original da Nord (Usa todas as zonas gravadas no arquivo @ 48000 Hz)'"
            " FALSE 'MAX38' 'Limitar a 38 amostras por canal (76 em estereo) cobrindo todo o teclado @ 48000 Hz' 2>/dev/null";
        std::string modeOut = runCommandCaptureStdout(modeCmd, code);

        ConversionConfig cfg;
        cfg.targetSampleRate = 48000;
        cfg.maxZonesPerChannel = (modeOut.find("MAX38") != std::string::npos) ? 38 : 0;

        // 4. Converter com barra de progresso grafica
        std::string progressCmd = tool +
            " --progress --title='Convertendo Samples Clavia Nord para 48000 Hz...'"
            " --text='Iniciando conversao...' --percentage=0 --auto-close --width=520 2>/dev/null";
        FILE* progPipe = popen(progressCmd.c_str(), "w");

        int total = static_cast<int>(selectedFiles.size());
        int ok = 0;
        for (int i = 0; i < total; ++i) {
            std::string baseName = getFileBaseNameNoExt(selectedFiles[i]);
            if (progPipe) {
                int pct = (i * 100) / std::max(1, total);
                std::fprintf(progPipe, "%d\n# Convertendo (%d/%d): %s...\n", pct, i + 1, total, baseName.c_str());
                std::fflush(progPipe);
            }
            if (convertNordFileToSf2SfzJson(selectedFiles[i], outDir, baseName, cfg)) {
                ok++;
            }
        }
        if (progPipe) {
            std::fprintf(progPipe, "100\n# Finalizado!\n");
            std::fflush(progPipe);
            pclose(progPipe);
        }

        // 5. Mensagem final de sucesso
        std::ostringstream msg;
        msg << "Conversao concluida com sucesso!\n\n"
            << "Arquivos convertidos: " << ok << " de " << total << "\n"
            << "Taxa de amostragem: 48000 Hz\n"
            << "Pasta de saida:\n" << outDir << "\n\n"
            << "Foram gerados para cada instrumento:\n"
            << " • <Nome>.sf2 (SoundFont 2.01 Mono/Estereo)\n"
            << " • <Nome>.sfz (Mapeamento SFZ)\n"
            << " • <Nome>.json (Relatorio completo das zonas e loops)\n"
            << " • <Nome>_samples/*.wav (Todas as WAVs extraidas em 48kHz)";
        std::string infoCmd = tool + " --info --width=520 --title='Conversao Concluida' --text=" +
                              shellEscapeSingleQuotes(msg.str()) + " 2>/dev/null";
        std::system(infoCmd.c_str());
        return (ok > 0) ? 0 : 1;
    }

    if (hasKdialog) {
        int code = 0;
        std::string fileCmd = "kdialog --multiple --separate-output --getopenfilename . "
                              "'*.nsmp4 *.nsmp3 *.nsmp *.npno *.ns4p|Arquivos Clavia Nord' 2>/dev/null";
        std::string filesOut = runCommandCaptureStdout(fileCmd, code);
        if (code != 0 || filesOut.empty()) return 0;
        std::vector<std::string> selectedFiles = splitStringByChar(filesOut, '\n');
        if (selectedFiles.empty()) return 0;

        std::string defaultOutDir = getParentDir(selectedFiles[0]) + "/convertidos";
        makeDirectoriesRecursive(defaultOutDir);
        std::string dirCmd = "kdialog --getexistingdirectory " + shellEscapeSingleQuotes(defaultOutDir) + " 2>/dev/null";
        std::string outDir = runCommandCaptureStdout(dirCmd, code);
        if (code != 0 || outDir.empty()) outDir = defaultOutDir;

        ConversionConfig cfg;
        int ok = 0;
        for (const auto& fpath : selectedFiles) {
            if (convertNordFileToSf2SfzJson(fpath, outDir, getFileBaseNameNoExt(fpath), cfg)) ok++;
        }
        std::ostringstream msg;
        msg << "Conversao concluida: " << ok << "/" << selectedFiles.size() << " arquivos salvos em:\n" << outDir;
        std::string infoCmd = "kdialog --msgbox " + shellEscapeSingleQuotes(msg.str()) + " 2>/dev/null";
        std::system(infoCmd.c_str());
        return (ok > 0) ? 0 : 1;
    }

    // Fallback Automatico: Se rodou sem argumentos no terminal (ou sem Zenity instalado),
    // procura automaticamente todos os arquivos .nsmp4, .nsmp3, .nsmp, .npno na pasta atual!
    std::vector<std::string> localNordFiles = scanDirectoryForNordFiles(".");
    if (!localNordFiles.empty()) {
        std::string outDir = "./convertidos";
        std::printf("=== %zu arquivo(s) Clavia Nord encontrado(s) na pasta atual! Convertendo para %s ===\n",
                    localNordFiles.size(), outDir.c_str());
        ConversionConfig cfg;
        int ok = 0;
        for (const auto& fpath : localNordFiles) {
            if (convertNordFileToSf2SfzJson(fpath, outDir, getFileBaseNameNoExt(fpath), cfg)) {
                ok++;
            }
        }
        std::printf("=== CONVERSAO FINALIZADA: %d/%zu arquivos salvos em ./convertidos ===\n",
                    ok, localNordFiles.size());
        return (ok > 0) ? 0 : 1;
    }

    std::printf(
        "=====================================================================\n"
        " Conversor Universal Clavia Nord -> SF2 / SFZ / WAV (48kHz) / JSON\n"
        "=====================================================================\n"
        "Nenhum arquivo .nsmp3 / .nsmp4 / .nsmp / .npno foi encontrado na pasta atual.\n\n"
        "Dica: Para abrir a interface grafica de selecao de arquivos com duplo-clique,\n"
        "certifique-se de ter o 'zenity' instalado (no Kali/Ubuntu/Debian: sudo apt install zenity)\n"
        "ou coloque seus arquivos .nsmp3 / .nsmp4 na mesma pasta do 'nord2sf2' e execute:\n"
        "  ./nord2sf2\n\n"
        "Ou passe o caminho dos arquivos ou da pasta onde eles estao:\n"
        "  ./nord2sf2 -o ./convertidos /caminho/para/pasta_com_samples\n"
        "  ./nord2sf2 -o ./convertidos \"Aha Pad_NW2 RW 4.01.nsmp4\"\n");
    return 1;
}

} // namespace

int main(int argc, char** argv) {
    // Se executado sem argumentos (ex: duplo clique no Thunar ou './nord2sf2' puro),
    // abre a Interface Grafica Nativa do Linux (Zenity / YAD / Kdialog) ou converte os arquivos da pasta atual!
    if (argc < 2) {
        return runLinuxGuiInteractive();
    }

    ConversionConfig cfg;
    std::string customOutDir;
    std::string batchTsvPath;
    std::vector<std::string> inputFiles;
    bool forceGui = false;

    for (int i = 1; i < argc; ++i) {
        std::string arg = argv[i];
        if (arg == "-h" || arg == "--help") {
            std::printf(
                "Uso:\n"
                "  %s                   (Abre Interface Grafica no Linux para escolher arquivos e pasta)\n"
                "  %s --gui             (Forca abertura da Interface Grafica)\n"
                "  %s [opcoes] <arquivos_ou_pastas...>\n\n"
                "Opcoes:\n"
                "  -o <pasta_saida>     Pasta onde salvar .sf2, .sfz, .json e <Nome>_samples/*.wav\n"
                "  --rate <Hz>          Taxa de amostragem (Padrao: 48000)\n"
                "  --max-zones <N>      Limite de zonas por canal (ex: 38 -> 76 em estereo; 0 = original da Nord)\n",
                argv[0], argv[0], argv[0]);
            return 0;
        } else if (arg == "--gui" || arg == "-g") {
            forceGui = true;
        } else if (arg == "-o" && i + 1 < argc) {
            customOutDir = argv[++i];
        } else if (arg == "--rate" && i + 1 < argc) {
            cfg.targetSampleRate = static_cast<uint32_t>(std::max(8000, std::atoi(argv[++i])));
        } else if (arg == "--max-zones" && i + 1 < argc) {
            cfg.maxZonesPerChannel = std::max(0, std::atoi(argv[++i]));
        } else if (arg == "--batch" && i + 1 < argc) {
            batchTsvPath = argv[++i];
        } else {
            // Ignora curingas literais nao expandidos pelo shell (ex: "*.nsmp3" quando nao ha arquivos na pasta)
            if (arg.find('*') != std::string::npos) {
                continue;
            }
            std::error_code ec;
            if (fs::is_directory(arg, ec)) {
                auto dirFiles = scanDirectoryForNordFiles(arg);
                inputFiles.insert(inputFiles.end(), dirFiles.begin(), dirFiles.end());
            } else {
                inputFiles.push_back(arg);
            }
        }
    }

    if (forceGui || (batchTsvPath.empty() && inputFiles.empty())) {
        return runLinuxGuiInteractive();
    }

    if (batchTsvPath.empty() && inputFiles.size() == 1) {
        std::string ext = getFileExtensionLower(inputFiles[0]);
        if (ext == ".tsv" || ext == ".txt" || ext == ".list") {
            batchTsvPath = inputFiles[0];
            inputFiles.clear();
        }
    }

    int total = 0;
    int ok = 0;

    if (!batchTsvPath.empty()) {
        std::ifstream listFile(batchTsvPath);
        std::string line;
        while (std::getline(listFile, line)) {
            if (line.empty()) continue;
            size_t t1 = line.find('\t');
            size_t t2 = (t1 != std::string::npos) ? line.find('\t', t1 + 1) : std::string::npos;
            if (t1 == std::string::npos || t2 == std::string::npos) continue;
            std::string nsmpPath = line.substr(0, t1);
            std::string outDir   = line.substr(t1 + 1, t2 - (t1 + 1));
            std::string baseName = line.substr(t2 + 1);
            total++;
            if (convertNordFileToSf2SfzJson(nsmpPath, outDir, baseName, cfg)) {
                ok++;
            }
        }
    } else {
        for (const auto& inPath : inputFiles) {
            std::string baseName = getFileBaseNameNoExt(inPath);
            std::string outDir = customOutDir.empty() ? (getParentDir(inPath) + "/convertidos") : customOutDir;
            total++;
            if (convertNordFileToSf2SfzJson(inPath, outDir, baseName, cfg)) {
                ok++;
            }
        }
    }

    std::printf("=== CONVERSAO NORD -> SF2/SFZ/WAV/JSON FINALIZADA: %d/%d arquivos convertidos com sucesso ===\n",
                ok, total);
    return (ok == total && total > 0) ? 0 : 1;
}
