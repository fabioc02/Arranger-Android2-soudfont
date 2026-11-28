#pragma once
#include <cstdint>
#include <vector>
#include <cmath>
#include <algorithm>

namespace arranger {

// Ordem oficial dos 34 tipos de acordes do One Man Band 10 / Yamaha SFF1 (extraidos de omb.exe 0xD4900..0xD5D00)
enum ChordType : uint8_t {
    CHORD_MAJ = 0,       // C E G
    CHORD_6 = 1,         // C E G A
    CHORD_MAJ7 = 2,      // C E G B (Padrao de gravacao CASM)
    CHORD_MAJ7_SHARP11 = 3,
    CHORD_ADD9 = 4,      // C D E G
    CHORD_MAJ7_9 = 5,
    CHORD_6_9 = 6,
    CHORD_AUG = 7,       // C E G#
    CHORD_MIN = 8,       // C Eb G
    CHORD_MIN6 = 9,      // C Eb G A
    CHORD_MIN7 = 10,     // C Eb G Bb
    CHORD_MIN7B5 = 11,   // C Eb Gb Bb
    CHORD_MADD9 = 12,
    CHORD_MIN7_9 = 13,
    CHORD_MIN7_11 = 14,
    CHORD_MMAJ7 = 15,    // C Eb G B
    CHORD_MMAJ7_9 = 16,
    CHORD_DIM = 17,      // C Eb Gb
    CHORD_DIM7 = 18,     // C Eb Gb A
    CHORD_7 = 19,        // C E G Bb
    CHORD_7SUS4 = 20,    // C F G Bb
    CHORD_7B5 = 21,
    CHORD_7_9 = 22,
    CHORD_7_SHARP11 = 23,
    CHORD_7_13 = 24,
    CHORD_7_B9 = 25,
    CHORD_7_B13 = 26,
    CHORD_7_SHARP9 = 27,
    CHORD_MAJ7AUG = 28,
    CHORD_7AUG = 29,
    CHORD_1_8 = 30,      // C (Unissono/Oitava)
    CHORD_1_5 = 31,      // C G (Power Chord)
    CHORD_SUS4 = 32,     // C F G
    CHORD_SUS2 = 33      // C D G (1+2+5)
};

struct OMB11ChordDef {
    int id;
    const char* name;
    int intervals[5]; // Semitons acima da fundamental (-1 = inativo)
};

// Tabela Oficial dos 34 Tipos de Acordes e seus 5 Intervalos (jmseq.dll 0x10007720..0x100080E5)
static constexpr OMB11ChordDef OMB11_CHORD_TABLE[34] = {
    {  0, "",          { 0,  4,  7, -1, -1 } }, // 0x00: Major
    {  1, "6",         { 0,  4,  7,  9, -1 } }, // 0x01: Major 6th
    {  2, "Maj7",      { 0,  4,  7, 11, -1 } }, // 0x02: Major 7th
    {  3, "Maj7(#11)", { 0,  4,  6, 11, -1 } }, // 0x03: Major 7th(#11)
    {  4, "add(9)",    { 0,  4,  7,  2, -1 } }, // 0x04: Major add9
    {  5, "Maj7(9)",   { 0,  4,  7, 11,  2 } }, // 0x05: Major 7th(9)
    {  6, "6(9)",      { 0,  4,  7,  9,  2 } }, // 0x06: Major 6(9)
    {  7, "aug",       { 0,  4,  8, -1, -1 } }, // 0x07: Augmented
    {  8, "m",         { 0,  3,  7, -1, -1 } }, // 0x08: Minor
    {  9, "m6",        { 0,  3,  7,  9, -1 } }, // 0x09: Minor 6th
    { 10, "m7",        { 0,  3,  7, 10, -1 } }, // 0x0A: Minor 7th
    { 11, "m7b5",      { 0,  3,  6, 10, -1 } }, // 0x0B: Minor 7b5 (Half-diminished)
    { 12, "madd(9)",   { 0,  3,  7,  2, -1 } }, // 0x0C: Minor add9
    { 13, "m7(9)",     { 0,  3,  7, 10,  2 } }, // 0x0D: Minor 7(9)
    { 14, "m7(11)",    { 0,  3,  7, 10,  5 } }, // 0x0E: Minor 7(11)
    { 15, "mMaj7",     { 0,  3,  7, 11, -1 } }, // 0x0F: Minor Major 7th
    { 16, "mMaj7(9)",  { 0,  3,  7, 11,  2 } }, // 0x10: Minor Major 7(9)
    { 17, "dim",       { 0,  3,  6, -1, -1 } }, // 0x11: Diminished
    { 18, "dim7",      { 0,  3,  6,  9, -1 } }, // 0x12: Diminished 7th
    { 19, "7",         { 0,  4,  7, 10, -1 } }, // 0x13: Dominant 7th
    { 20, "7sus4",     { 0,  5,  7, 10, -1 } }, // 0x14: Dominant 7sus4
    { 21, "7b5",       { 0,  4,  6, 10, -1 } }, // 0x15: Dominant 7b5
    { 22, "7(9)",      { 0,  4,  7, 10,  2 } }, // 0x16: Dominant 7(9)
    { 23, "7(#11)",    { 0,  4,  6, 10, -1 } }, // 0x17: Dominant 7(#11)
    { 24, "7(13)",     { 0,  4,  7, 10,  9 } }, // 0x18: Dominant 7(13)
    { 25, "7(b9)",     { 0,  4,  7, 10,  1 } }, // 0x19: Dominant 7(b9)
    { 26, "7(b13)",    { 0,  4,  7, 10,  8 } }, // 0x1A: Dominant 7(b13)
    { 27, "7(#9)",     { 0,  4,  7, 10,  3 } }, // 0x1B: Dominant 7(#9)
    { 28, "Maj7aug",   { 0,  4,  7, 11,  8 } }, // 0x1C: Major 7th Augmented
    { 29, "7aug",      { 0,  4,  8, 10, -1 } }, // 0x1D: Dominant 7th Augmented
    { 30, "1+8",       { 0,  0,  0, -1, -1 } }, // 0x1E: Octave (1+8)
    { 31, "1+5",       { 0,  7,  7, -1, -1 } }, // 0x1F: Power Chord (1+5)
    { 32, "sus4",      { 0,  5,  7, -1, -1 } }, // 0x20: Suspended 4th
    { 33, "1+2+5",     { 0,  2,  7, -1, -1 } }  // 0x21: Suspended 2nd (sus2)
};

struct CtabRule {
    uint8_t srcChannel = 0;
    uint8_t dstChannel = 0;
    uint16_t noteMuteMask = 0x0FFF;
    uint64_t chordMuteMask = 0x3FFFFFFFFULL;
    uint8_t srcRoot = 0;      // Padrao 0 = C
    uint8_t srcChord = 2;     // Padrao 2 = CMaj7
    uint8_t ntr = 0;          // 0=RootTrans, 1=RootFixed, 2=Guitar
    uint8_t ntt = 2;          // 0=Bypass, 1=Melody, 2=Chord, 3=Bass
    bool bassOn = false;
    uint8_t highKey = 6;      // Padrao 6 = F#
    uint8_t noteLow = 0;
    uint8_t noteHigh = 127;
    uint8_t rtr = 3;          // 0=Stop, 1=PitchShift, 2=PitchShiftRoot, 3=Retrigger, 4=RetriggerRoot
    uint8_t outOfRangeMode = 0; // [rule + 0x30] em jmseq.dll: 0 = Octave Fold, 1 = Delete / Filter Note (MegaVoice/S.Articulation)
};

class YamahaArrangerEngine {
public:
    // 1. Conversao Oficial de Bateria Yamaha XG -> GM (extraida de XgDrumSetToGm.sty do OMB10)
    static uint8_t remapXgDrumToGm(uint8_t note) {
        switch (note) {
            case 13: return 64; // Surdo Mute -> Low Conga
            case 14: return 48; // Surdo Open -> Hi Mid Tom
            case 15: return 62;
            case 16: return 39; // Whip Slap -> Hand Clap
            case 17:
            case 18: return 69; // Scratch -> Cabasa
            case 19:
            case 20: return 62; // Finger Snap -> Mute Hi Conga
            case 21: return 37; // Metronome Click -> Side Stick
            case 22:
            case 23:
            case 24: return 75; // Claves
            case 25: return 69; // Brush Tap -> Cabasa
            case 26: return 46; // Brush Swirl -> Open Hi-Hat
            case 27: return 42; // Brush Slap -> Closed Hi-Hat
            case 28:
            case 29: return 46; // Snare Roll -> Open Hi-Hat
            case 30: return 37; // Castanet -> Side Stick
            case 31: return 38; // Snare Soft -> Acoustic Snare
            case 32: return 37; // Sticks -> Side Stick
            case 33: return 35; // Bass Drum Soft -> Acoustic Bass Drum
            case 34: return 40; // Open Rim Shot -> Electric Snare
            case 82: return 70; // Shaker -> Maracas
            case 83: return 54; // Jingle Bell -> Tambourine
            case 84: return 58; // Bell Tree -> Vibraslap
            default: return note;
        }
    }

    // 2. Retorna os 5 intervalos oficiais da jmseq.dll (0x10007720..0x100080E5) + Regra da 4a Nota (AddFourthNote.sty)
    static void getChord5Intervals(uint8_t chordType, bool chordMode, int outDeg[5]) {
        uint8_t safeId = (chordType < 34) ? chordType : CHORD_MAJ7;
        const OMB11ChordDef& def = OMB11_CHORD_TABLE[safeId];
        outDeg[0] = def.intervals[0];
        outDeg[1] = def.intervals[1];
        outDeg[2] = def.intervals[2];
        // Se o 4o intervalo for -1 (triade de 3 notas: Maj, m, dim, aug, sus4, sus2, 1+8, 1+5),
        // aplica a Regra da 4a Nota (AddFourthNote.sty): 7 (Quinta) em Chord mode paraMaj/m, ou 0 (Tonica)
        if (def.intervals[3] == -1) {
            if (chordMode && (safeId == CHORD_MAJ || safeId == CHORD_MIN)) {
                outDeg[3] = 7;
            } else {
                outDeg[3] = 0;
            }
        } else {
            outDeg[3] = def.intervals[3];
        }
        outDeg[4] = def.intervals[4];
    }

    static void getChordIntervals(uint8_t chordType, bool chordMode, int outDeg[4]) {
        int deg5[5];
        getChord5Intervals(chordType, chordMode, deg5);
        outDeg[0] = deg5[0];
        outDeg[1] = deg5[1];
        outDeg[2] = deg5[2];
        outDeg[3] = deg5[3];
    }

    // 2b. Escalas Menores de Intro e Ending (NTT = 4..9: Melodic, Harmonic, Natural Minor)
    // Quando a Intro/Ending foi gravada em Do Maior mas o musico toca um acorde Menor (8..18),
    // abaixa automaticamente a 3a (E->Eb), 6a (A->Ab) e 7a (B->Bb)
    static int applyMinorIntroScale(int relPitch, uint8_t nttType, uint8_t playedChord) {
        bool isMinorTarget = (playedChord >= CHORD_MIN && playedChord <= CHORD_DIM7);
        if (!isMinorTarget) return relPitch;
        if (relPitch == 4) return 3; // E -> Eb
        if (nttType == 6 || nttType == 7) { // Harmonic Minor
            if (relPitch == 9) return 8;    // A -> Ab
        } else if (nttType == 8 || nttType == 9) { // Natural Minor
            if (relPitch == 9) return 8;    // A -> Ab
            if (relPitch == 11) return 10;  // B -> Bb
        }
        return relPitch;
    }

    // 3. Transposicao Completa de uma Nota da Track (CASM + NTR + NTT 0..5 Nota-a-Nota + HighKey + NoteLimit)
    static int transposeStyleNote(
        int srcMidiNote,
        const CtabRule& rule,
        int playedRoot,        // 0=C .. 11=B
        uint8_t playedChord,   // 0..33 (ChordType)
        int bassPedalRoot = -1 // Para Slash Chords (ex: C/E -> bassPedalRoot = 4)
    ) {
        // Canal de bateria ou Bypass (NTT == 0) nao transpoe
        if (rule.dstChannel == 9 || rule.dstChannel == 8 || rule.ntt == 0) {
            return (rule.dstChannel == 9 || rule.dstChannel == 8)
                   ? remapXgDrumToGm((uint8_t)srcMidiNote)
                   : srcMidiNote;
        }

        // Regra SFF2 Ctb2 (jmseq.dll 0x1005921E): se NTR == 2 (Guitar Mode), opera como NTR = 0 com NTT = 2 (Chord)
        uint8_t effectiveNtr = (rule.ntr == 2) ? 0 : rule.ntr;
        uint8_t effectiveNtt = (rule.ntr == 2) ? 2 : rule.ntt;

        uint8_t safeChordId = (playedChord < 34) ? playedChord : CHORD_MAJ7;

        // Curto-circuito obrigatorio OMB 10/11 (Stylemaker Recording & SourceChord Match):
        // Quando playedRoot == sourceRoot e playedType == sourceType (e sem baixo invertido diferente da tonica),
        // retorna srcMidiNote EXATAMENTE como foi gravada (apenas aplicando o clamp [noteLow, noteHigh]),
        // sem deslocar nenhum semitom e sem alterar notas de passagem!
        bool sameRootAndType = (playedRoot == rule.srcRoot) && (safeChordId == rule.srcChord);
        bool noSlashBassShift = (!rule.bassOn || bassPedalRoot < 0 || bassPedalRoot == playedRoot);
        if (effectiveNtr == 0 && sameRootAndType && noSlashBassShift) {
            int low = std::min(rule.noteLow, rule.noteHigh);
            int high = std::max(rule.noteLow, rule.noteHigh);
            if (rule.outOfRangeMode == 1) {
                if (srcMidiNote < low || srcMidiNote > high) return -1;
                return std::clamp(srcMidiNote, 0, 127);
            }
            return std::clamp(srcMidiNote, low, high);
        }

        const OMB11ChordDef& dst = OMB11_CHORD_TABLE[safeChordId];
        int s0 = dst.intervals[0];                           // 1a (0)
        int s1 = (dst.intervals[1] >= 0) ? dst.intervals[1] : 4; // 3a
        int s2 = (dst.intervals[2] >= 0) ? dst.intervals[2] : 7; // 5a
        int s3 = dst.intervals[3];                           // 7a ou 6a (-1 se triade)
        int s4 = dst.intervals[4];                           // 9a/11a/13a (-1 se inativo)

        // Semitom da nota fonte relativo a tonica-fonte (0..11)
        int diffFromSrcRoot = srcMidiNote - rule.srcRoot;
        int rawDeg = ((diffFromSrcRoot % 12) + 12) % 12;
        int octaveBase = srcMidiNote - rawDeg;

        // Normaliza o grau da matriz caso a trilha nao tenha sido gravada em CMaj7 (ex: gravada em C Major=0, Cadd9=4, Cm7=10)
        int deg = rawDeg;
        uint8_t safeSrcChord = (rule.srcChord < 34) ? rule.srcChord : CHORD_MAJ7;
        if (safeSrcChord != CHORD_MAJ7) {
            const OMB11ChordDef& srcDef = OMB11_CHORD_TABLE[safeSrcChord];
            if (rawDeg == 0) {
                deg = 0;
            } else if (srcDef.intervals[1] >= 0 && rawDeg == srcDef.intervals[1]) {
                deg = 4; // 3a da matriz
            } else if (srcDef.intervals[2] >= 0 && rawDeg == srcDef.intervals[2]) {
                deg = 7; // 5a da matriz
            } else if (srcDef.intervals[3] >= 0 && rawDeg == srcDef.intervals[3]) {
                deg = 11; // 7a/6a da matriz
            } else if (srcDef.intervals[4] >= 0 && rawDeg == srcDef.intervals[4]) {
                deg = 2; // 9a/tensao da matriz
            }
        }

        int mappedDeg = deg;
        if (effectiveNtt == 2) {
            // NTT = 2 (CHORD): Fecha todas as 12 notas nos graus do acorde (evita dissonancia em Pads/Guitars)
            // + Regra da 4a Nota (AddFourthNote.sty) para triades maiores/menores
            int triadFourth = (safeChordId == CHORD_MAJ || safeChordId == CHORD_MIN) ? s2 : s0;
            switch (deg) {
                case 0:  mappedDeg = s0; break;
                case 1:
                case 2:  mappedDeg = (s4 >= 0) ? s4 : s0; break;
                case 3:
                case 4:  mappedDeg = s1; break;
                case 5:  mappedDeg = (s1 == 5 || s4 == 5) ? 5 : s1; break;
                case 6:
                case 7:
                case 8:  mappedDeg = (s4 == 8) ? 8 : s2; break;
                case 9:
                case 10:
                case 11: mappedDeg = (s3 >= 0) ? s3 : triadFourth; break;
            }
        } else if (effectiveNtt == 1 || effectiveNtt >= 4) {
            // NTT = 1 (MELODY), 4 (MELODIC MINOR), 5/6/7 (HARMONIC MINOR), 8/9 (NATURAL MINOR):
            // Preserva 100% das notas da escala (2a, 4a, 6a e 7a de passagem intactas mesmo em triades!),
            // ajustando apenas 3a (s1), 5a (s2) e 7a (s3 quando presente, ou 10 em acorde menor / 11 em maior).
            bool isMinor = (s1 == 3) || (safeChordId >= CHORD_MIN && safeChordId <= CHORD_DIM7);
            bool isHarmonicMinor = (effectiveNtt == 5 || effectiveNtt == 6 || effectiveNtt == 7);
            bool isMelodicOrNaturalMinor = (effectiveNtt == 4 || effectiveNtt == 8 || effectiveNtt == 9);
            switch (deg) {
                case 0:  mappedDeg = 0; break;
                case 1:  mappedDeg = (s4 == 1) ? 1 : 1; break;
                case 2:  mappedDeg = (s4 >= 0) ? s4 : 2; break; // Mantem 2a/9a de passagem intacta!
                case 3:  mappedDeg = (s1 == 3) ? 3 : 3; break;
                case 4:  mappedDeg = s1; break; // 3a do acorde (4 se maior, 3 se menor, 5 se sus4, 2 se sus2)
                case 5:  mappedDeg = 5; break;  // Mantem 4a justa de passagem intacta!
                case 6:  mappedDeg = (s2 == 6) ? 6 : 6; break;
                case 7:  mappedDeg = s2; break; // 5a do acorde (7 justa, 6 se dim/b5, 8 se aug)
                case 8:  mappedDeg = (s2 == 8) ? 8 : 8; break;
                case 9:
                    if ((isHarmonicMinor || effectiveNtt == 8 || effectiveNtt == 9) && isMinor) {
                        mappedDeg = 8;
                    } else {
                        mappedDeg = (s3 == 9) ? 9 : ((s2 == 6 && s3 == 9) ? 9 : 9); // Mantem 6a de passagem intacta!
                    }
                    break;
                case 10:
                    mappedDeg = (s3 >= 0) ? s3 : 10; // Mantem 7a menor de passagem intacta em triades!
                    break;
                case 11:
                    if (s3 >= 0) mappedDeg = s3;
                    else if (isMelodicOrNaturalMinor && isMinor) mappedDeg = 10;
                    else mappedDeg = (isMinor ? 10 : 11); // Em triade maior mantem 11; em triade menor usa 10!
                    break;
            }
        } else if (effectiveNtt == 3) {
            // NTT = 3 (BASS): Baixo Fundamental, Inversoes Slash Chord e 5a/7a (jmseq.dll 0x1005921E)
            switch (deg) {
                case 0:  mappedDeg = 0; break;
                case 1:  mappedDeg = (s4 == 1) ? 1 : 1; break;
                case 2:  mappedDeg = (s4 >= 0) ? s4 : 2; break;
                case 3:
                case 4:  mappedDeg = s1; break; // 3a do acorde (4 se maior, 3 se menor, 5 se sus4, 2 se sus2)
                case 5:  mappedDeg = 5; break;
                case 6:  mappedDeg = (s2 == 6) ? 6 : 6; break;
                case 7:  mappedDeg = s2; break; // 5a do acorde (7 justa, 6 se dim/b5, 8 se aug)
                case 8:  mappedDeg = (s2 == 8) ? 8 : 8; break;
                case 9:  mappedDeg = (s3 == 9) ? 9 : ((s1 == 3) ? 8 : 9); break;
                case 10:
                case 11: mappedDeg = (s3 >= 0) ? s3 : s2; break; // Setima na matriz -> 7a do acorde ou 5a (s2) se triade!
                default: mappedDeg = deg; break;
            }
        }

        int outNote = octaveBase + mappedDeg;

        if (effectiveNtr == 1) {
            // NTR = 1 (ROOT FIXED - Strings, Pads e Violao Base):
            // Voice-leading Close Voicing na regiao de sourceRoot: ordena as classes de altura do acorde
            // tocado relativas a srcRoot e distribui as 4 vozes (0=1a, 1=3a, 2=5a, 3=7a/8a) sem colisao!
            if (effectiveNtt == 2) {
                int relPcs[5];
                int count = 0;
                auto addRelPc = [&](int interval) {
                    if (interval < 0) return;
                    int pc = (playedRoot + interval) % 12;
                    int rel = ((pc - rule.srcRoot) % 12 + 12) % 12;
                    for (int i = 0; i < count; ++i) {
                        if (relPcs[i] == rel) return;
                    }
                    relPcs[count++] = rel;
                };
                addRelPc(s0);
                addRelPc(s1);
                addRelPc(s2);
                addRelPc(s3);
                addRelPc(s4);
                if (count > 0) {
                    for (int i = 0; i < count - 1; ++i) {
                        for (int j = i + 1; j < count; ++j) {
                            if (relPcs[j] < relPcs[i]) {
                                std::swap(relPcs[i], relPcs[j]);
                            }
                        }
                    }
                    int vIdx = 0;
                    if (deg <= 2) vIdx = 0;
                    else if (deg <= 5) vIdx = 1;
                    else if (deg <= 8) vIdx = 2;
                    else vIdx = 3;
                    int targetRel = relPcs[vIdx % count] + 12 * (vIdx / count);
                    outNote = octaveBase + targetRel;
                }
            } else {
                int absPitchClass = (playedRoot + mappedDeg) % 12;
                int currentPitchClass = ((outNote % 12) + 12) % 12;
                int diff = absPitchClass - currentPitchClass;
                if (diff > 6)  diff -= 12;
                if (diff < -6) diff += 12;
                outNote += diff;
            }
        } else {
            // NTR = 0 (ROOT TRANSPOSITION - Bass, Piano, Frases, Guitar Mode)
            int effectiveRoot = playedRoot;
            if (rule.bassOn && bassPedalRoot >= 0 && bassPedalRoot != playedRoot) {
                // Em Slash Chords (ex: C/E), a fundamental (deg == 0) assume o baixo invertido (E),
                // enquanto notas de passagem do baixo continuam harmonizadas com o acorde superior!
                if (deg == 0 || effectiveNtt != 3) {
                    effectiveRoot = bassPedalRoot;
                }
            }
            int deltaRoot = (effectiveRoot - rule.srcRoot + 12) % 12;
            if (effectiveRoot > rule.highKey) {
                deltaRoot -= 12;
            }
            outNote += deltaRoot;
        }

        // Aplica rigorosamente os limites NoteLow e NoteHigh do Ctab / TweakerConvert (jmseq.dll 0x1005CAA0):
        // - Modo 1 (Delete / Filter Note - MegaVoice / S.Articulation): retorna -1 se fora do limite (deleta NoteOn/NoteOff!)
        // - Modo 0 (Octave Fold - padrao para vozes normais): dobra oitava (+/-12) ate entrar na faixa NoteLow..NoteHigh
        int low = std::min(rule.noteLow, rule.noteHigh);
        int high = std::max(rule.noteLow, rule.noteHigh);
        if (rule.outOfRangeMode == 1) {
            if (outNote < low || outNote > high) {
                return -1; // TweakerConvert Mode 1: Delete / Filter Note
            }
        } else if (high - low >= 11) {
            while (outNote > high && outNote >= 12) outNote -= 12;
            while (outNote < low && outNote <= 115) outNote += 12;
        } else {
            outNote = std::clamp(outNote, low, high);
        }

        return std::clamp(outNote, 0, 127);
    }

    // 3b. Regra de Fallback para NTT > 5 em Estilos SFF2 (jmseq.dll 0x100592E9..0x10059323)
    static uint8_t resolveSff2NttFallback(uint8_t rawNttByte, uint8_t destChannel, bool& outBassOn) {
        outBassOn = (rawNttByte & 0x80) != 0;
        uint8_t ntt = rawNttByte & 0x7F;
        if (ntt > 5) {
            if (destChannel == 8 || destChannel == 9) {
                ntt = 0; // Bypass (Canais 9 e 10 - Bateria/Percussao)
            } else if (destChannel == 10) {
                ntt = 3; // Bass (Canal 11 - Baixo)
            } else {
                ntt = 2; // Chord (Canais 12 a 16 - Acordes/Pad/Phrase)
            }
        }
        return ntt;
    }

    // 3c. Formula Exata de Escala de Velocity Sem Clipping (jmseq.dll TweakerConvert 0x1005CF45..0x1005CF81)
    static int scaleVelocityOMB11(int vel, int velAdjust) {
        int factor = std::clamp(velAdjust + 100, 0, 200); // 100 = neutro (0%)
        int newVel;
        if (factor < 100) {
            newVel = (vel * factor) / 100;
        } else {
            // Compressao suave em direcao a 127 (nunca estoura nem achata a dinamica!)
            newVel = vel + ((127 - vel) * (factor - 100)) / 100;
        }
        return std::clamp(newVel, 1, 127);
    }

    // 4. HARMONIZADOR AUTOMATICO DA MAO DIREITA (MultiVoice Close & Wide Harmony do OMB10)
    // Dada a nota tocada na mao direita (melodyNote) e o acorde atual da mao esquerda,
    // retorna ate 3 notas de harmonia abaixo da melodia presas exatamente ao acorde atual!
    static std::vector<int> generateRightHandHarmony(
        int melodyNote,
        int playedRoot,
        uint8_t playedChord,
        bool enableCloseHarmony, // Harmony 1 do OMB10
        bool enableWideHarmony,  // Harmony 2 do OMB10
        bool enableThirdHarmony = false // Harmony 3 (Vocal Harmonizer 3 vozes)
    ) {
        std::vector<int> harmonies;
        if (!enableCloseHarmony && !enableWideHarmony && !enableThirdHarmony) return harmonies;

        int deg[4];
        getChordIntervals(playedChord, true, deg);

        // Coleta todas as notas pertencentes ao acorde atual abaixo de melodyNote
        std::vector<int> candidateNotes;
        for (int n = melodyNote - 1; n >= std::max(0, melodyNote - 24); --n) {
            int rel = (n - playedRoot) % 12;
            if (rel < 0) rel += 12;
            if (rel == deg[0] || rel == deg[1] || rel == deg[2] || rel == deg[3]) {
                // Evita intervalo de 2a menor (1 semitom) direto com a melodia
                if (melodyNote - n >= 2) {
                    candidateNotes.push_back(n);
                }
            }
        }

        if (enableCloseHarmony && candidateNotes.size() >= 1) {
            harmonies.push_back(candidateNotes[0]); // 1a voz do acorde logo abaixo (Dueto)
        }
        if (enableWideHarmony && candidateNotes.size() >= 2) {
            harmonies.push_back(candidateNotes[1]); // 2a voz do acorde abaixo (Trio fechado)
        }
        if (enableThirdHarmony && candidateNotes.size() >= 3) {
            harmonies.push_back(candidateNotes[2]); // 3a voz de harmonia vocal
        }
        return harmonies;
    }
};

// =============================================================================
// 5. ARRANGER REALTIME CONTROLLER (5 MODULOS DE TEMPO REAL DO ONE MAN BAND 10)
// =============================================================================
struct RecognizedChord {
    int root = 0;          // 0=C .. 11=B
    int bass = 0;          // Nota mais grave (para Fingered On Bass)
    uint8_t chordType = 0; // 0..33 (Ordem oficial SFF1)
    bool valid = false;
};

class ArrangerRealtimeController {
private:
    std::vector<int> heldLeftHandNotes;
    uint64_t lastKeyChangeTimeMs = 0;
    bool pendingChordEvaluation = false;
    RecognizedChord currentChord = {0, 0, 0, false};

public:
    static constexpr uint64_t CHORD_DEBOUNCE_MS = 25;

    void onLeftHandNoteEvent(int midiNote, bool isNoteOn, uint64_t currentTimeMs) {
        if (isNoteOn) {
            if (std::find(heldLeftHandNotes.begin(), heldLeftHandNotes.end(), midiNote) == heldLeftHandNotes.end()) {
                heldLeftHandNotes.push_back(midiNote);
                std::sort(heldLeftHandNotes.begin(), heldLeftHandNotes.end());
            }
            lastKeyChangeTimeMs = currentTimeMs;
            pendingChordEvaluation = true;
        } else {
            heldLeftHandNotes.erase(
                std::remove(heldLeftHandNotes.begin(), heldLeftHandNotes.end(), midiNote),
                heldLeftHandNotes.end()
            );
            if (heldLeftHandNotes.size() >= 3) {
                lastKeyChangeTimeMs = currentTimeMs;
                pendingChordEvaluation = true;
            }
        }
    }

    bool updateChordDetection(uint64_t currentTimeMs, bool singleFingerYamahaMode, RecognizedChord& outChord) {
        if (!pendingChordEvaluation || heldLeftHandNotes.empty()) return false;
        if (currentTimeMs - lastKeyChangeTimeMs < CHORD_DEBOUNCE_MS) return false;

        pendingChordEvaluation = false;
        RecognizedChord detected = detectYamahaChord(heldLeftHandNotes, singleFingerYamahaMode);
        if (detected.valid &&
            (detected.root != currentChord.root ||
             detected.chordType != currentChord.chordType ||
             detected.bass != currentChord.bass)) {
            currentChord = detected;
            outChord = currentChord;
            return true;
        }
        return false;
    }

    static RecognizedChord detectYamahaChord(const std::vector<int>& sortedNotes, bool singleFingerMode) {
        RecognizedChord res;
        if (sortedNotes.empty()) return res;
        res.bass = sortedNotes.front() % 12;
        res.valid = true;

        if (singleFingerMode && sortedNotes.size() <= 3) {
            int highest = sortedNotes.back();
            res.root = highest % 12;
            res.bass = res.root;
            if (sortedNotes.size() == 1) {
                res.chordType = 0; // Maj
                return res;
            }
            bool hasBlackBelow = false;
            bool hasWhiteBelow = false;
            for (size_t i = 0; i + 1 < sortedNotes.size(); ++i) {
                int pc = sortedNotes[i] % 12;
                bool isBlack = (pc == 1 || pc == 3 || pc == 6 || pc == 8 || pc == 10);
                if (isBlack) hasBlackBelow = true; else hasWhiteBelow = true;
            }
            if (hasBlackBelow && hasWhiteBelow) res.chordType = 10; // m7
            else if (hasBlackBelow)             res.chordType = 8;  // m
            else if (hasWhiteBelow)             res.chordType = 19; // 7
            else                                res.chordType = 0;  // Maj
            return res;
        }

        uint16_t pitchMask = 0;
        for (int n : sortedNotes) pitchMask |= (1 << (n % 12));

        if (sortedNotes.size() == 1) {
            res.root = res.bass;
            res.chordType = 30; // 1+8
            return res;
        }

        struct Template { uint16_t mask; uint8_t type; };
        static const Template templates[] = {
            {0x0091, 0},  // Maj (0,4,7)
            {0x0291, 1},  // 6 (0,4,7,9)
            {0x0891, 2},  // Maj7 (0,4,7,11)
            {0x08D1, 3},  // Maj7(#11) (0,4,6,7,11)
            {0x0095, 4},  // add9 (0,2,4,7)
            {0x0895, 5},  // Maj7(9) (0,2,4,7,11)
            {0x0295, 6},  // 6(9) (0,2,4,7,9)
            {0x0111, 7},  // aug (0,4,8)
            {0x0089, 8},  // m (0,3,7)
            {0x0289, 9},  // m6 (0,3,7,9)
            {0x0489, 10}, // m7 (0,3,7,10)
            {0x0449, 11}, // m7b5 (0,3,6,10)
            {0x008D, 12}, // madd9 (0,2,3,7)
            {0x048D, 13}, // m7(9) (0,2,3,7,10)
            {0x04A9, 14}, // m7(11) (0,3,5,7,10)
            {0x0889, 15}, // mMaj7 (0,3,7,11)
            {0x088D, 16}, // mMaj7(9) (0,2,3,7,11)
            {0x0049, 17}, // dim (0,3,6)
            {0x0249, 18}, // dim7 (0,3,6,9)
            {0x0491, 19}, // 7 (0,4,7,10)
            {0x04A1, 20}, // 7sus4 (0,5,7,10)
            {0x0451, 21}, // 7b5 (0,4,6,10)
            {0x0495, 22}, // 7(9) (0,2,4,7,10)
            {0x04D1, 23}, // 7(#11) (0,4,6,7,10)
            {0x0691, 24}, // 7(13) (0,4,7,9,10)
            {0x0493, 25}, // 7(b9) (0,1,4,7,10)
            {0x0591, 26}, // 7(b13) (0,4,7,8,10)
            {0x0499, 27}, // 7(#9) (0,3,4,7,10)
            {0x0911, 28}, // Maj7aug (0,4,8,11)
            {0x0511, 29}, // 7aug (0,4,8,10)
            {0x0081, 31}, // 1+5 (0,7)
            {0x00A1, 32}, // sus4 (0,5,7)
            {0x0085, 33}  // 1+2+5 / sus2 (0,2,7)
        };

        for (int pass = 0; pass < 12; ++pass) {
            int candidateRoot = (res.bass + pass) % 12;
            uint16_t normMask = ((pitchMask >> candidateRoot) | (pitchMask << (12 - candidateRoot))) & 0x0FFF;
            for (const auto& t : templates) {
                if (normMask == t.mask) {
                    res.root = candidateRoot;
                    res.chordType = t.type;
                    return res;
                }
            }
        }

        for (int pass = 0; pass < 12; ++pass) {
            int candidateRoot = (res.bass + pass) % 12;
            uint16_t normMask = ((pitchMask >> candidateRoot) | (pitchMask << (12 - candidateRoot))) & 0x0FFF;
            for (const auto& t : templates) {
                uint16_t essentialNoFifth = t.mask & ~0x0080;
                if ((normMask & essentialNoFifth) == essentialNoFifth && (normMask & ~t.mask) == 0) {
                    res.root = candidateRoot;
                    res.chordType = t.type;
                    return res;
                }
            }
        }

        res.root = res.bass;
        res.chordType = 0;
        return res;
    }

    static int computeFillInJumpTick(int currentSectionTick, int ticksPerMeasure, int fillInTotalTicks) {
        if (ticksPerMeasure <= 0 || fillInTotalTicks <= 0) return 0;
        int offsetInsideCurrentBar = currentSectionTick % ticksPerMeasure;
        int lastBarStart = std::max(0, fillInTotalTicks - ticksPerMeasure);
        // Regra OMB 10/11 (Secao 2.2.1): se o Fill for acionado nos ultimos 1/8 do compasso (depois de 87.5%),
        // inicia o Fill inteiro a partir do inicio do compasso de virada (lastBarStart).
        if (offsetInsideCurrentBar >= (ticksPerMeasure * 7) / 8) {
            return lastBarStart;
        }
        return std::min(fillInTotalTicks - 1, lastBarStart + offsetInsideCurrentBar);
    }

    static uint8_t scaleVariationVelocity(uint8_t rawVel, int variationIndex0to3, uint32_t& rngState) {
        static const int varOffset[4] = {-5, 0, +5, +10}; // Main A, B, C, D
        int idx = std::clamp(variationIndex0to3, 0, 3);
        rngState = rngState * 1664525u + 1013904223u;
        int humanize = static_cast<int>((rngState >> 24) % 7) - 3; // -3 .. +3
        int v = static_cast<int>(rawVel) + varOffset[idx] + humanize;
        return static_cast<uint8_t>(std::clamp(v, 1, 127));
    }
};

} // namespace arranger

