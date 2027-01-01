#pragma once
// ============================================================================
// MultiArrangerEngines.h
// Motores de Arranjo em Paralelo (C++ / Oboe Real-Time Zero-Latency):
//   - Motor 2: KORG Pa-Series (.STI / .STY / CV1..CV6 / Parallel NTT / Wrap-Around / BassToLowest / Close Voicing / Guitar Mode)
//   - Motor 3: KETRON SD / Audya (.KPAT / NTT12 38-Chord / Riff & Groove / Live Guitar / BassToLowest)
//   - Motor 4: ROLAND G8 / EV / STL (MAJ/MIN/7TH / Roland Voice Leading & Bass Rules)
//
// NOTA CRÍTICA: O Motor 1 (YamahaArrangerEngine.h) permanece 100% intacto e separado.
// ============================================================================

#include <cstdint>
#include <algorithm>
#include <cmath>
#include "vArrangerUniversalEngine.hpp"

namespace MultiArranger {

enum class EngineType : int32_t {
    YAMAHA = 1,
    KORG_PA = 2,
    KETRON_SD = 3,
    ROLAND_G8 = 4
};

// Mapeia o ID de acorde do app (YamahaId 0..33) para o índice universal de 38 acordes (0..37)
// usado nas tabelas NTT12 de Korg, Ketron e Roland extraídas no vArrangerUniversalEngine.hpp:
//   0: Maj, 1: Maj6, 2: Maj7, 3: Maj7#11, 4: Maj(9)/add9, 5: Maj7(9), 6: Maj6(9), 7: aug,
//   8: min, 9: min6, 10: min7, 11: min7b5, 12: min(9), 13: min7(9), 14: min7(11), 15: minMaj7,
//   16: minMaj7(9), 17: dim, 18: dim7, 19: 7th, 20: 7sus4, 21: 7b5, 22: 7(9), 23: 7(#11),
//   24: 7(13), 25: 7(b9), 26: 7(b13), 27: 7(#9), 28: Maj7aug, 29: 7aug, 30: 1+8, 31: 1+5,
//   32: sus4, 33: 1+2+5 (sus2)
inline int32_t normalizeChordIndex38(int32_t yamahaChordId) {
    if (yamahaChordId < 0) return 0;
    if (yamahaChordId > 37) return 0;
    return yamahaChordId;
}

// ============================================================================
// Classificador Harmônico Oficial Korg Pa / Ketron / Roland (0x04000665):
//   Retorna a família harmônica:
//     0 = MAJ (Tríades Maiores, 6, Maj7, Maj9, add9, sus4, sus2, 1+5, 1+8, aug)
//     1 = MIN (Acordes Menores: m, m6, m7, m7b5, m(9), m7(9), m7(11), mMaj7, dim, dim7)
//     2 = 7TH (Dominantes com 7ª menor: 7, 7sus4, 7b5, 9, 7#11, 13, 7b9, 7b13, 7#9, 7aug)
// ============================================================================
inline int32_t classifyChordFamily(int32_t chordId) {
    switch (chordId) {
        // Família MIN (1)
        case 8:  // Minor (m)
        case 9:  // Minor6 (m6)
        case 10: // Minor7 (m7)
        case 11: // Minor7b5 (m7b5)
        case 12: // MinorAdd9 (m(9))
        case 13: // Minor7_9 (m7(9))
        case 14: // Minor7_11 (m7(11))
        case 15: // MinorMaj7 (mM7)
        case 16: // MinorMaj7_9 (mM7(9))
        case 17: // Diminished (dim)
        case 18: // Diminished7 (dim7)
            return 1; // MIN (CV2)

        // Família 7TH (2)
        case 19: // Dominant7 (7)
        case 20: // Dom7Sus4 (7sus4)
        case 21: // Dom7b5 (7b5)
        case 22: // Major9 / 7(9)
        case 23: // Dom7Sharp11 (7(#11))
        case 24: // Major13 / 7(13)
        case 25: // Dom7b9 (7(b9))
        case 26: // Dom7b13 (7(b13))
        case 27: // Dom7Sharp9 (7(#9))
        case 29: // Dom7Aug (7aug)
            return 2; // 7TH (CV3)

        // Família MAJ (0)
        default:
            return 0; // MAJ (CV1)
    }
}

// ============================================================================
// Seletor Korg CV1..CV6 (Chord Variations 1 a 6):
//   CV1 = Major (0)
//   CV2 = Minor (1)
//   CV3 = Dominant 7th (2)
//   CV4 = Diminished / Half-Dim (3)
//   CV5 = Maj7 / 6 (4)
//   CV6 = Sus4 / Sus2 / Aug (5)
// Quando o estilo possui 3 CVs (padrão), CV4->CV2(MIN), CV5->CV1(MAJ), CV6->CV1/CV3.
// ============================================================================
inline int32_t classifyKorgCv6(int32_t chordId, bool enableFullCv6) {
    if (!enableFullCv6) {
        return classifyChordFamily(chordId); // 0=CV1(MAJ), 1=CV2(MIN), 2=CV3(7TH)
    }
    switch (chordId) {
        case 11: // m7b5
        case 17: // dim
        case 18: // dim7
            return 3; // CV4 (Dim / m7b5)
        case 1:  // 6
        case 2:  // Maj7
        case 3:  // Maj7(#11)
        case 5:  // Maj7(9)
        case 6:  // 6(9)
        case 28: // Maj7aug
            return 4; // CV5 (Maj7 / 6th)
        case 7:  // aug
        case 20: // 7sus4
        case 32: // sus4
        case 33: // sus2
            return 5; // CV6 (Sus4 / Aug)
        default:
            return classifyChordFamily(chordId);
    }
}

// Intervalos estruturais do acorde tocado para adaptação harmônica cirúrgica
struct ChordToneProfile {
    int32_t thirdSemis;   // 3 (menor), 4 (maior), 5 (sus4), 2 (sus2), 0 (1+5/1+8)
    int32_t fifthSemis;   // 7 (justa), 6 (dim/b5), 8 (aug/#5)
    int32_t seventhSemis; // 11 (Maj7), 10 (m7/Dom7), 9 (6/dim7), 12 (tríade pura -> dobra tônica)
    bool isTriadOnly;
    bool isSus4;
    bool isSus2;
    bool isOnePlusFive;
    bool isOnePlusEight;
};

inline ChordToneProfile getChordToneProfile(int32_t chordId) {
    ChordToneProfile p{4, 7, 11, false, false, false, false, false};

    // 1. Terça
    switch (chordId) {
        case 8: case 9: case 10: case 11: case 12: case 13:
        case 14: case 15: case 16: case 17: case 18:
            p.thirdSemis = 3; // Terça menor (+3)
            break;
        case 20: case 32:
            p.thirdSemis = 5; // Quarta justa (+5 sus4)
            p.isSus4 = true;
            break;
        case 33:
            p.thirdSemis = 2; // Segunda maior (+2 sus2)
            p.isSus2 = true;
            break;
        case 30:
            p.thirdSemis = 0; // 1+8
            p.isOnePlusEight = true;
            break;
        case 31:
            p.thirdSemis = 7; // 1+5
            p.isOnePlusFive = true;
            break;
        default:
            p.thirdSemis = 4; // Terça maior (+4)
            break;
    }

    // 2. Quinta
    switch (chordId) {
        case 11: case 17: case 18: case 21:
            p.fifthSemis = 6; // Quinta diminuta (+6)
            break;
        case 7: case 28: case 29:
            p.fifthSemis = 8; // Quinta aumentada (+8)
            break;
        case 30:
            p.fifthSemis = 0; // 1+8
            break;
        default:
            p.fifthSemis = 7; // Quinta justa (+7)
            break;
    }

    // 3. Sétima / Sexta
    switch (chordId) {
        case 0: case 7: case 8: case 17: case 30: case 31: case 32: case 33:
            p.seventhSemis = 12; // Tríade pura (sem 7ª)
            p.isTriadOnly = true;
            break;
        case 1: case 6: case 9: case 18:
            p.seventhSemis = 9;  // 6ª Maior ou 7ª Diminuta (+9 = A)
            break;
        case 2: case 3: case 5: case 15: case 16: case 28:
            p.seventhSemis = 11; // 7ª Maior (+11 = B)
            break;
        case 4: case 12:
            p.seventhSemis = 2;  // add9 (+2 = D)
            break;
        default:
            p.seventhSemis = 10; // 7ª Menor / Dominante (+10 = Bb)
            break;
    }

    return p;
}

// Constrói a lista deduplicada de pitch classes (0..11) do acorde alvo
inline int32_t buildTargetChordPitchClasses(
    int32_t normPlayedRoot,
    int32_t chordIdx38,
    const ChordToneProfile& profile,
    bool includeColorTones,
    int32_t outPcs[6]
) {
    int32_t count = 0;
    auto pushUnique = [&](int32_t interval) {
        if (interval < 0 || count >= 6) return;
        const int32_t pc = ((normPlayedRoot + interval) % 12 + 12) % 12;
        for (int32_t i = 0; i < count; ++i) {
            if (outPcs[i] == pc) return;
        }
        outPcs[count++] = pc;
    };

    pushUnique(0);
    if (profile.isOnePlusEight) {
        return count;
    }
    if (profile.isOnePlusFive) {
        pushUnique(7);
        return count;
    }
    pushUnique(profile.thirdSemis);
    pushUnique(profile.fifthSemis);

    if (!profile.isTriadOnly && profile.seventhSemis <= 11) {
        const int32_t fam = classifyChordFamily(chordIdx38);
        // CV1..CV3 (includeColorTones == false): apenas 7ª dominante (fam == 2) e m7/dim7/m7b5 essenciais;
        // CV1..CV6 (includeColorTones == true): inclui também Maj7, 6, m6, m(Maj7), add9, 7b9, #11, 13!
        if (includeColorTones || fam == 2 ||
            chordIdx38 == 10 || chordIdx38 == 11 || chordIdx38 == 18) {
            pushUnique(profile.seventhSemis);
        }
    }

    if (includeColorTones) {
        // Tensões adicionais para CV4/CV5/CV6 (9ª, 11ª, 13ª)
        switch (chordIdx38) {
            case 4: case 5: case 6: case 12: case 13: case 16: case 22:
                pushUnique(2); // 9ª maior
                break;
            case 25:
                pushUnique(1); // b9
                break;
            case 27:
                pushUnique(3); // #9
                break;
            case 14:
                pushUnique(5); // 11ª
                break;
            case 3: case 23:
                pushUnique(6); // #11
                break;
            case 26:
                pushUnique(8); // b13
                break;
            case 24:
                pushUnique(9); // 13ª
                break;
            default:
                break;
        }
    }

    return count;
}

// Voice-leading bijetivo em janela de 12 semitons (zero notas duplicadas, mantém inversão suave na oitava)
inline int32_t applyWindowedBijectiveVoicing(
    int32_t windowBase,
    const int32_t targetPcs[6],
    int32_t pcCount,
    int32_t relPc,
    int32_t fallbackNote
) {
    if (pcCount <= 0) return fallbackNote;
    int32_t windowNotes[6];
    const int32_t basePc = ((windowBase % 12) + 12) % 12;
    for (int32_t i = 0; i < pcCount; ++i) {
        windowNotes[i] = windowBase + (((targetPcs[i] - basePc) + 12) % 12);
    }
    for (int32_t i = 0; i < pcCount; ++i) {
        for (int32_t j = i + 1; j < pcCount; ++j) {
            if (windowNotes[j] < windowNotes[i]) {
                std::swap(windowNotes[i], windowNotes[j]);
            }
        }
    }
    int32_t voiceSlot = 0;
    if (relPc <= 2) voiceSlot = 0;
    else if (relPc <= 5) voiceSlot = 1;
    else if (relPc <= 8) voiceSlot = 2;
    else voiceSlot = 3;

    return windowNotes[voiceSlot % pcCount] + 12 * (voiceSlot / pcCount);
}

// ============================================================================
// MOTOR 2: KORG PA-SERIES ARRANGER ENGINE (Pa4X / Pa5X / Pa1000 / Pa700 / i-Series)
// Regras Oficiais Implementadas (Doc MOTOR_2_KORG.md & vArranger2):
//   1. Korg Voice Leading / Close Voicing (0x06000cdd):
//      - Mantém notas comuns entre o acorde fonte e o acorde tocado na MESMA oitava (delta = 0!)
//      - Move as demais notas para o tom mais próximo do acorde alvo (<= 6 semitons) sem saltos de bloco!
//   2. Modos NTT Korg (`korgNttType`):
//      - 0 = Auto Parallel/Close (Close Voicing em Chord 1/2/Pad; Parallel Riff em Phrase 1/2)
//      - 1 = Parallel Riff Force (Transposição paralela com preservação de contorno melódico em todas as tracks)
//      - 2 = Fixed Close Voicing (Voice Leading fechado em TODAS as tracks harmônicas Acc 1..5)
//      - 3 = Root-5th Open Voicing (Vozes abertas Tônica + 5ª para violões/bases limpas Korg Pa)
//   3. Korg CV1..CV6 (`korgFullCv6Enabled`):
//      - Ativa coloração harmônica estendida para CV4 (Dim/m7b5), CV5 (Maj7/6/9) e CV6 (Sus4/Sus2/Aug).
//   4. Korg Parallel Bass + Wrap-Around Point + BassToLowest + Sub-Octave Bass (-12st).
// ============================================================================
class KorgArrangerEngine {
public:
    static int32_t transposeNote(
        int32_t srcMidiNote,
        int32_t srcChannel,
        int32_t dstChannel,
        int32_t srcRoot,
        int32_t srcChord,
        int32_t ntr,
        int32_t ntt,
        bool bassOn,
        int32_t highKey,
        int32_t noteLow,
        int32_t noteHigh,
        int32_t playedRoot,
        int32_t playedChord,
        int32_t bassPedalRoot,
        int32_t korgWrapAroundKey,     // 0..11 (ex: 4=E, 5=F, 7=G, 11=B) ou -1 para usar highKey
        bool korgBassToLowest,         // Inverted Bass (0x0400067f)
        int32_t korgNttType,           // 0 = Auto, 1 = Parallel Force, 2 = Fixed Close Voicing, 3 = Root-5th, -1 = Pure
        bool korgCloseVoicingEnabled,  // Voice leading fechado nas tracks Acc 1..5
        bool korgOctaveBass,           // Sub-Octave Bass reinforcement (-12st quando >= C2=36)
        bool korgFullCv6Enabled = true // CV1..CV6 harmonic color engine
    ) {
        if (srcMidiNote < 0 || srcMidiNote > 127) return -1;

        // Canais de Bateria / Percussão (Ch 9 e Ch 10 / 0-indexed 8 e 9) -> Bypass
        if (dstChannel == 8 || dstChannel == 9) {
            return srcMidiNote;
        }
        if (ntr == 1 && ntt == 0) {
            return srcMidiNote;
        }

        const int32_t normSrcRoot = ((srcRoot % 12) + 12) % 12;
        const int32_t normPlayedRoot = ((playedRoot % 12) + 12) % 12;
        const int32_t normBassPedal = (bassPedalRoot >= 0)
            ? (((bassPedalRoot % 12) + 12) % 12)
            : normPlayedRoot;

        const bool isBassTrack = (dstChannel == 10 || bassOn || ntt == 3);
        const int32_t chordIdx38 = normalizeChordIndex38(playedChord);
        const int32_t srcChordIdx38 = normalizeChordIndex38(srcChord);
        const ChordToneProfile targetProfile = getChordToneProfile(chordIdx38);

        const int32_t noteFromSrcRoot = srcMidiNote - normSrcRoot;
        const int32_t relPc = ((noteFromSrcRoot % 12) + 12) % 12;
        const int32_t relOctave = (noteFromSrcRoot >= 0)
            ? (noteFromSrcRoot / 12)
            : ((noteFromSrcRoot - 11) / 12);

        // ====================================================================
        // MODO GUITARRA KORG / vArranger2 6-STRING ENGINE (NTR == 2)
        // Usa os 456 shapes reais de 6 cordas (kAllGuitarShapes[456][14])
        // ====================================================================
        if (ntr == 2 && !isBassTrack) {
            const int32_t shapeIdx = (chordIdx38 * 12) + normPlayedRoot;
            if (shapeIdx >= 0 && shapeIdx < 456 && srcMidiNote >= 48 && srcMidiNote <= 71) {
                const int32_t guitarNote = vArrangerEngine::applyGuitarStrings14(
                    srcMidiNote,
                    vArrangerEngine::kAllGuitarShapes[shapeIdx]
                );
                if (guitarNote != 255 && guitarNote >= 24 && guitarNote <= 108) {
                    int32_t outGtr = guitarNote;
                    const int32_t lowLim = std::clamp(noteLow, 0, 127);
                    const int32_t highLim = std::clamp(std::max(noteLow, noteHigh), 0, 127);
                    while (outGtr < lowLim && outGtr + 12 <= 127) outGtr += 12;
                    while (outGtr > highLim && outGtr - 12 >= 0) outGtr -= 12;
                    return std::clamp(outGtr, 0, 127);
                }
            }
        }

        // ====================================================================
        // TRACK DE CONTRABAIXO KORG PA-SERIES (Parallel Bass NTT + BassToLowest + Wrap-Around + Sub-Octave)
        // ====================================================================
        if (isBassTrack) {
            const int32_t effectiveWrapKey = (korgWrapAroundKey >= 0 && korgWrapAroundKey <= 11)
                ? korgWrapAroundKey
                : std::clamp(highKey, 0, 11);

            const bool isSlashChord = korgBassToLowest && (normBassPedal != normPlayedRoot);
            if (isSlashChord && relPc == 0) {
                int32_t slashDelta = (normBassPedal - normSrcRoot + 12) % 12;
                if (normBassPedal > effectiveWrapKey) {
                    slashDelta -= 12;
                }
                const int32_t outBass = srcMidiNote + slashDelta;
                return foldKorgBassNote(outBass, outBass, noteLow, noteHigh, korgOctaveBass);
            }

            // Korg Parallel Bass NTT:
            // Diferente do NTT=3 da Yamaha (que empurra 7ª -> 5ª em tríades),
            // a Korg resolve 7ª maior (11) em tríades para a Oitava da Tônica (12),
            // mantém 7ª menor (10) de passagem e preserva notas de escala (2ª, 4ª, 6ª) do riff de baixo!
            int32_t adaptedPc = relPc;
            if (relPc == 0) {
                adaptedPc = 0;
            } else if (relPc == 3 || relPc == 4) {
                if (targetProfile.isOnePlusEight) {
                    adaptedPc = 0;
                } else if (targetProfile.isOnePlusFive) {
                    adaptedPc = 7;
                } else {
                    adaptedPc = targetProfile.thirdSemis;
                }
            } else if (relPc == 6 || relPc == 7 || relPc == 8) {
                if (relPc == 7 || targetProfile.fifthSemis != 7) {
                    adaptedPc = targetProfile.fifthSemis;
                }
            } else if (relPc == 10 || relPc == 11) {
                if (targetProfile.isTriadOnly) {
                    adaptedPc = (relPc == 11) ? 12 : 10; // Oitava acima (12) para Maj7 -> Tríade (não 5ª!)
                } else if (targetProfile.seventhSemis <= 11) {
                    adaptedPc = targetProfile.seventhSemis;
                }
            } else if (relPc == 9 && classifyChordFamily(chordIdx38) == 1 &&
                       chordIdx38 != 9 && chordIdx38 != 18) {
                // Em acordes menores (exceto m6/dim7), a 6ª de passagem desce para b6 (8) no baixo Korg
                adaptedPc = 8;
            }

            // Korg Wrap-Around Point: dobra -12 semitons quando a tônica tocada ultrapassa o WrapKey configurado
            int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
            if (normPlayedRoot > effectiveWrapKey) {
                rootDelta -= 12;
            }

            const int32_t anchorRoot = normSrcRoot + rootDelta + (relOctave * 12);
            const int32_t outBass = anchorRoot + adaptedPc;
            return foldKorgBassNote(outBass, anchorRoot, noteLow, noteHigh, korgOctaveBass);
        }

        // ====================================================================
        // TRACKS DE ACOMPANHAMENTO HARMÔNICO KORG (ACC 1..5 / CHORD 1..2 / PAD / PHRASE 1..2)
        // ====================================================================
        const int32_t effectiveNttType = (korgNttType >= 0) ? korgNttType : 0;

        // Modo 3: KORG ROOT-5TH OPEN VOICING (Acorde limpo Tônica + 5ª para bases acústicas/rock Korg Pa)
        if (effectiveNttType == 3) {
            int32_t openPc = 0;
            if (targetProfile.isOnePlusEight) {
                openPc = 0;
            } else if (relPc == 0 || relPc == 1 || relPc == 2) {
                openPc = 0;
            } else if (relPc >= 5 && relPc <= 9) {
                openPc = targetProfile.fifthSemis;
            } else if (relPc == 3 || relPc == 4) {
                // Dobra Tônica ou 5ª (ou preserva apenas sus/dim quando CV6 ativo)
                openPc = (korgFullCv6Enabled && (targetProfile.isSus4 || targetProfile.isSus2))
                    ? targetProfile.thirdSemis
                    : 0;
            } else {
                openPc = targetProfile.fifthSemis;
            }

            int32_t outNote = 0;
            if (korgCloseVoicingEnabled && (dstChannel >= 11 && dstChannel <= 13)) {
                // Close voicing aberto com 1ª e 5ª
                int32_t openPcs[2] = { normPlayedRoot, (normPlayedRoot + targetProfile.fifthSemis) % 12 };
                const int32_t srcPc = ((srcMidiNote % 12) + 12) % 12;
                int32_t bestDelta = 12;
                for (int32_t i = 0; i < 2; ++i) {
                    int32_t d = openPcs[i] - srcPc;
                    if (d > 6) d -= 12;
                    if (d < -6) d += 12;
                    if (std::abs(d) < std::abs(bestDelta)) bestDelta = d;
                }
                outNote = srcMidiNote + bestDelta;
            } else {
                const int32_t effectiveWrapKey = (korgWrapAroundKey >= 0 && korgWrapAroundKey <= 11)
                    ? korgWrapAroundKey
                    : std::clamp(highKey, 0, 11);
                int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
                if (normPlayedRoot > effectiveWrapKey) rootDelta -= 12;
                outNote = normSrcRoot + rootDelta + (relOctave * 12) + openPc;
            }

            const int32_t lowLim = std::clamp(noteLow, 0, 127);
            const int32_t highLim = std::clamp(std::max(noteLow, noteHigh), 0, 127);
            while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
            while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;
            return std::clamp(outNote, 0, 127);
        }

        // Decide se aplica o VERDADEIRO Korg Close Voicing (Condução de Vozes com Notas Comuns):
        // - effectiveNttType == 1 (RIFF_FORCE): SEMPRE DESLIGADO (transposição paralela pura de riff!)
        // - effectiveNttType == 2 (FIXED_CHORD): SEMPRE LIGADO em todas as tracks harmônicas Acc 1..5!
        // - effectiveNttType == 0 (AUTO_PARALLEL): LIGADO se korgCloseVoicingEnabled == true em Chord 1/2/Pad (11..13) ou NTR==1
        const bool useCloseVoicing =
            (effectiveNttType == 2) ||
            (effectiveNttType == 0 && korgCloseVoicingEnabled &&
             (ntr == 1 || dstChannel == 11 || dstChannel == 12 || dstChannel == 13));

        int32_t outNote = 0;
        if (useCloseVoicing) {
            // ====================================================================
            // VERDADEIRO KORG Pa CLOSE VOICING / VOICE LEADING BIJETIVO (Doc MOTOR_2_KORG §7)
            // Projeta as pitch classes do acorde alvo (com CV4/CV5/CV6 se korgFullCv6Enabled)
            // na MESMA janela de oitava gravada [srcOctaveBase .. srcOctaveBase + 11] e mapeia
            // cada grau sem nunca duplicar notas nem dar saltos bruscos de bloco:
            //   C (60-64-67) -> D  : 62-66-69 (D4-F#4-A4, 3 notas distintas!)
            //   C (60-64-67) -> F  : 60-65-69 (C4-F4-A4, mantém C4 comum!)
            //   C (60-64-67) -> G7 : 62-65-67 (D4-F4-G4, mantém G4 comum!)
            //   C (60-64-67) -> Am : 60-64-69 (C4-E4-A4, mantém C4 e E4 comuns!)
            // ====================================================================
            int32_t targetPcs[6];
            const int32_t pcCount = buildTargetChordPitchClasses(
                normPlayedRoot,
                chordIdx38,
                targetProfile,
                korgFullCv6Enabled,
                targetPcs
            );
            const int32_t windowBase = normSrcRoot + (relOctave * 12);
            outNote = applyWindowedBijectiveVoicing(windowBase, targetPcs, pcCount, relPc, srcMidiNote);
        } else {
            // ====================================================================
            // KORG PARALLEL RIFF TRANSPOSITION + WRAP-AROUND POINT
            // Preserva o contorno melódico da frase/riff (2ª, 4ª, 6ª intactas) com adaptação cirúrgica de 3ª, 5ª e 7ª
            // ====================================================================
            int32_t adaptedPc = relPc;
            if (targetProfile.isOnePlusEight) {
                adaptedPc = 0;
            } else if (targetProfile.isOnePlusFive) {
                adaptedPc = (relPc >= 5 && relPc <= 9) ? 7 : 0;
            } else {
                const int32_t family = classifyChordFamily(chordIdx38);
                if (relPc == 0) {
                    adaptedPc = 0;
                } else if (relPc == 3 || relPc == 4) {
                    adaptedPc = targetProfile.thirdSemis;
                } else if (relPc == 7) {
                    adaptedPc = targetProfile.fifthSemis;
                } else if (relPc == 6 && targetProfile.fifthSemis == 6) {
                    adaptedPc = 6;
                } else if (relPc == 8 && targetProfile.fifthSemis == 8) {
                    adaptedPc = 8;
                } else if (relPc == 10 || relPc == 11) {
                    if (targetProfile.isTriadOnly) {
                        // Na Korg Parallel Riff, 7ª maior (11) em tríade sobe para a Oitava (12) preservando linha ascendente!
                        adaptedPc = (relPc == 11) ? 12 : 10;
                    } else if (targetProfile.seventhSemis <= 11) {
                        adaptedPc = targetProfile.seventhSemis;
                    }
                } else if (relPc == 9 && family == 1 && chordIdx38 != 9 && chordIdx38 != 18) {
                    adaptedPc = 8; // 6ª menor (b6) natural em riffs menores Korg
                } else if (relPc == 2 && korgFullCv6Enabled) {
                    if (chordIdx38 == 25) adaptedPc = 1;      // 7(b9)
                    else if (chordIdx38 == 27) adaptedPc = 3; // 7(#9)
                }
            }

            const int32_t effectiveWrapKey = (korgWrapAroundKey >= 0 && korgWrapAroundKey <= 11)
                ? korgWrapAroundKey
                : std::clamp(highKey, 0, 11);
            int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
            if (normPlayedRoot > effectiveWrapKey) {
                rootDelta -= 12;
            }
            outNote = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;
        }

        // Limites de Tessitura (NoteLow .. NoteHigh)
        const int32_t lowLim = std::clamp(noteLow, 0, 127);
        const int32_t highLim = std::clamp(std::max(noteLow, noteHigh), 0, 127);
        while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
        while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;

        return std::clamp(outNote, 0, 127);
    }

private:
    static int32_t foldKorgBassNote(
        int32_t note,
        int32_t anchorRoot,
        int32_t noteLow,
        int32_t noteHigh,
        bool korgOctaveBass
    ) {
        const int32_t lowLim = korgOctaveBass
            ? 24
            : ((noteLow <= 28) ? 28 : std::clamp(noteLow, 24, 36));
        const int32_t highLim = std::clamp(noteHigh > 36 ? noteHigh : 55, 48, 72);
        const int32_t maxAnchorRoot = std::min(highLim - 12, 43);

        int32_t octaveShift = 0;
        while (anchorRoot + octaveShift < lowLim) {
            octaveShift += 12;
        }
        while (anchorRoot + octaveShift > maxAnchorRoot && (anchorRoot + octaveShift - 12) >= lowLim) {
            octaveShift -= 12;
        }

        int32_t foldedRoot = anchorRoot + octaveShift;
        if (korgOctaveBass && foldedRoot >= 36 && (foldedRoot - 12) >= 24) {
            octaveShift -= 12;
            foldedRoot -= 12;
        }

        int32_t out = note + octaveShift;
        while (out < 21 && (out + 12) <= 127) {
            out += 12;
        }
        while (out > highLim && (out - 12) >= foldedRoot) {
            out -= 12;
        }
        return std::clamp(out, 0, 127);
    }
};

// ============================================================================
// MOTOR 3: KETRON SD / AUDYA ARRANGER ENGINE (SD9 / SD7 / SD90 / Audya .KPAT)
// Regras Oficiais Implementadas (Doc DOCUMENTACAO_MOTOR_3_KETRON_SD_AUDYA_KPAT.md):
//   1. Modo RIFF / PARALLEL (`ketronRiffModeEnabled == true`, NTT 2):
//      - Transposição de Riffs ao vivo (guitarras, metais, sanfona, piano latino/europeu)
//        preservando 100% do contorno melódico e notas de passagem adaptadas à escala do acorde
//        (MAJ = Jônio, MIN = Eólio/Dórico com b6/b7 expressivas, 7TH = Mixolídio + tensões).
//      - Ponto de quebra médio-grave Ketron (F = 5) para timbre mais encorpado e quente.
//   2. Modo CHORD (`ketronRiffModeEnabled == false`, NTT 1):
//      - Voice Leading Ketron em todas as tracks Chord 1..5 (Ch 11..15), travando notas comuns
//        e preferindo condução descendente cálida típica dos órgãos/strings/acordeons Ketron SD9.
//   3. Ketron Live Guitar (NTR == 2): Shapes reais de 6 cordas (`kAllGuitarShapes`).
//   4. Ketron Deep-Pocket Bass (`E1=28..E3=52`, break-point `F=5`, walk-bass com b6/b7 + BassToLowest).
// ============================================================================
class KetronArrangerEngine {
public:
    static int32_t transposeNote(
        int32_t srcMidiNote,
        int32_t srcChannel,
        int32_t dstChannel,
        int32_t srcRoot,
        int32_t srcChord,
        int32_t ntr,
        int32_t ntt,
        bool bassOn,
        int32_t highKey,
        int32_t noteLow,
        int32_t noteHigh,
        int32_t playedRoot,
        int32_t playedChord,
        int32_t bassPedalRoot,
        bool ketronBassToLowest,
        bool ketronRiffModeEnabled
    ) {
        if (srcMidiNote < 0 || srcMidiNote > 127) return -1;
        if (dstChannel == 8 || dstChannel == 9) return srcMidiNote;
        if (ntr == 1 && ntt == 0) return srcMidiNote;

        const int32_t normSrcRoot = ((srcRoot % 12) + 12) % 12;
        const int32_t normPlayedRoot = ((playedRoot % 12) + 12) % 12;
        const int32_t normBassPedal = (bassPedalRoot >= 0)
            ? (((bassPedalRoot % 12) + 12) % 12)
            : normPlayedRoot;

        const bool isBassTrack = (dstChannel == 10 || bassOn || ntt == 3);
        const int32_t chordIdx38 = normalizeChordIndex38(playedChord);
        const int32_t family = classifyChordFamily(chordIdx38); // 0=MAJ, 1=MIN, 2=7TH
        const ChordToneProfile targetProfile = getChordToneProfile(chordIdx38);

        // Live Guitar Mode (NTR == 2)
        if (ntr == 2 && !isBassTrack && srcMidiNote >= 48 && srcMidiNote <= 71) {
            const int32_t shapeIdx = (chordIdx38 * 12) + normPlayedRoot;
            if (shapeIdx >= 0 && shapeIdx < 456) {
                const int32_t gtrNote = vArrangerEngine::applyGuitarStrings14(
                    srcMidiNote,
                    vArrangerEngine::kAllGuitarShapes[shapeIdx]
                );
                if (gtrNote != 255 && gtrNote >= 24 && gtrNote <= 108) {
                    int32_t outGtr = gtrNote;
                    const int32_t lowLim = std::clamp(noteLow, 0, 127);
                    const int32_t highLim = std::clamp(std::max(noteLow, noteHigh), 0, 127);
                    while (outGtr < lowLim && outGtr + 12 <= 127) outGtr += 12;
                    while (outGtr > highLim && outGtr - 12 >= 0) outGtr -= 12;
                    return std::clamp(outGtr, 0, 127);
                }
            }
        }

        const int32_t noteFromSrcRoot = srcMidiNote - normSrcRoot;
        const int32_t relPc = ((noteFromSrcRoot % 12) + 12) % 12;
        const int32_t relOctave = (noteFromSrcRoot >= 0)
            ? (noteFromSrcRoot / 12)
            : ((noteFromSrcRoot - 11) / 12);

        // Ketron Break-Point característico: F (5) para manter riffs e contrabaixo na região quente médio-grave
        const int32_t ketronBreakKey = std::min(std::clamp(highKey, 0, 11), 5);

        if (isBassTrack) {
            const int32_t effectiveTargetRoot = (ketronBassToLowest && relPc == 0)
                ? normBassPedal
                : normPlayedRoot;

            // Adaptação Ketron Walk-Bass (escala MAJ / MIN / 7TH preservando notas de passagem)
            int32_t adaptedPc = relPc;
            if (relPc == 0) {
                adaptedPc = 0;
            } else if (relPc == 3 || relPc == 4) {
                adaptedPc = targetProfile.isOnePlusEight ? 0
                    : (targetProfile.isOnePlusFive ? 7 : targetProfile.thirdSemis);
            } else if (relPc == 7) {
                adaptedPc = targetProfile.fifthSemis;
            } else if (relPc == 9) {
                // Em acordes menores (exceto m6/dim7), Ketron desce a 6ª para b6 (8) no walk-bass
                adaptedPc = (family == 1 && chordIdx38 != 9 && chordIdx38 != 18) ? 8 : 9;
            } else if (relPc == 10 || relPc == 11) {
                if (targetProfile.isTriadOnly) {
                    adaptedPc = (family == 1) ? 10 : 0; // Menor -> b7 walk; Maior -> fundamental limpa
                } else if (targetProfile.seventhSemis <= 11) {
                    adaptedPc = targetProfile.seventhSemis;
                }
            }

            int32_t rootDelta = (effectiveTargetRoot - normSrcRoot + 12) % 12;
            if (effectiveTargetRoot > ketronBreakKey) {
                rootDelta -= 12;
            }

            int32_t outBass = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;
            const int32_t lowLim = std::clamp(std::min(noteLow, 28), 24, 30);
            const int32_t highLim = std::clamp(std::min(noteHigh, 52), 45, 55);
            while (outBass < lowLim && outBass + 12 <= 127) outBass += 12;
            while (outBass > highLim && outBass - 12 >= lowLim) outBass -= 12;
            return std::clamp(outBass, 0, 127);
        }

        // ====================================================================
        // MODO CHORD KETRON (`ketronRiffModeEnabled == false`, NTT 1):
        // Voice Leading fechado Ketron em Chord 1..5 com preferência descendente cálida
        // ====================================================================
        if (!ketronRiffModeEnabled) {
            int32_t targetPcs[6];
            const int32_t pcCount = buildTargetChordPitchClasses(
                normPlayedRoot,
                chordIdx38,
                targetProfile,
                /*includeColorTones=*/false,
                targetPcs
            );
            // Janela médio-grave quente típica dos órgãos/acordeons Ketron SD9 (ancorada no break-point F: -7st)
            const int32_t windowBase = normSrcRoot + (relOctave * 12) - 7;
            int32_t outNote = applyWindowedBijectiveVoicing(windowBase, targetPcs, pcCount, relPc, srcMidiNote);
            const int32_t lowLim = std::clamp(noteLow, 0, 127);
            const int32_t highLim = std::clamp(std::max(lowLim, std::min(noteHigh, 74)), lowLim, 127);
            while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
            while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;
            return std::clamp(outNote, 0, 127);
        }

        // ====================================================================
        // MODO RIFF / PARALLEL KETRON (`ketronRiffModeEnabled == true`, NTT 2):
        // Preserva 100% do desenho melódico do riff com adaptação de escala MAJ / MIN / 7TH
        // (nunca achata 2ª, 4ª, 6ª em tríade como o NTT=2 da Yamaha!)
        // ====================================================================
        int32_t adaptedPc = relPc;
        if (targetProfile.isOnePlusEight) {
            adaptedPc = 0;
        } else if (targetProfile.isOnePlusFive) {
            adaptedPc = (relPc >= 5 && relPc <= 9) ? 7 : 0;
        } else {
            switch (relPc) {
                case 0: adaptedPc = 0; break;
                case 1: adaptedPc = (chordIdx38 == 25) ? 1 : 2; break;
                case 2: adaptedPc = (chordIdx38 == 25) ? 1 : ((chordIdx38 == 27) ? 3 : 2); break;
                case 3:
                case 4: adaptedPc = targetProfile.thirdSemis; break;
                case 5: adaptedPc = (chordIdx38 == 3 || chordIdx38 == 23) ? 6 : 5; break;
                case 6: adaptedPc = (targetProfile.fifthSemis == 6 || chordIdx38 == 3 || chordIdx38 == 23) ? 6 : 7; break;
                case 7: adaptedPc = targetProfile.fifthSemis; break;
                case 8: adaptedPc = (targetProfile.fifthSemis == 8 || chordIdx38 == 26 || family == 1) ? 8 : 7; break;
                case 9:
                    if (family == 1 && chordIdx38 != 9 && chordIdx38 != 18) {
                        adaptedPc = 8; // Eólio expressivo Ketron (b6 em acordes menores)
                    } else if (chordIdx38 == 26) {
                        adaptedPc = 8; // 7(b13)
                    } else {
                        adaptedPc = 9;
                    }
                    break;
                case 10:
                    adaptedPc = (!targetProfile.isTriadOnly && targetProfile.seventhSemis <= 11)
                        ? targetProfile.seventhSemis
                        : 10;
                    break;
                case 11:
                    if (!targetProfile.isTriadOnly && targetProfile.seventhSemis <= 11) {
                        adaptedPc = targetProfile.seventhSemis;
                    } else if (family == 1 || family == 2) {
                        adaptedPc = 10; // Menor/Dominante: b7 natural do riff Ketron
                    } else {
                        adaptedPc = 11; // Maior: preserva sensível melódica do riff
                    }
                    break;
            }
        }

        int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
        if (normPlayedRoot > ketronBreakKey) {
            rootDelta -= 12;
        }
        int32_t outNote = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;

        const int32_t lowLim = std::clamp(noteLow, 0, 127);
        const int32_t highLim = std::clamp(std::max(lowLim, noteHigh), 0, 127);
        while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
        while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;

        return std::clamp(outNote, 0, 127);
    }
};

// ============================================================================
// MOTOR 4: ROLAND G8 / EV / STL ARRANGER ENGINE (G-70 / E-80 / EA-7 / BK-9 / G-1000)
// Regras Oficiais Implementadas (Doc DOCUMENTACAO_MOTOR_4_ROLAND_G8_EV_STL.md):
//   1. Roland Adaptive Intelligent Voicing centrado em Dó Central (A3=57..Ab4=68):
//      - Diferente da Yamaha (salto paralelo de bloco) e da Korg (ancorado na nota original),
//        a Roland dobra e ordena as vozes harmônicas de Acc 1..3 / Pad na janela equilibrada
//        de piano/brass ao redor de C4 (`[57..68]`), garantindo comping centrado e coeso em qualquer tom!
//   2. Modo MAJ / MIN / 7TH Roland (com ênfase limpa em Guide Tones 3ª + b7ª em dominantes).
//   3. Roland Bass Inversion (Slash Bass) + Break-Point clássico em F# (6) na faixa `E1(28)..D3(50)`.
// ============================================================================
class RolandArrangerEngine {
public:
    static int32_t transposeNote(
        int32_t srcMidiNote,
        int32_t srcChannel,
        int32_t dstChannel,
        int32_t srcRoot,
        int32_t srcChord,
        int32_t ntr,
        int32_t ntt,
        bool bassOn,
        int32_t highKey,
        int32_t noteLow,
        int32_t noteHigh,
        int32_t playedRoot,
        int32_t playedChord,
        int32_t bassPedalRoot,
        bool rolandBassInversion,
        bool rolandIntelligentVoicing
    ) {
        if (srcMidiNote < 0 || srcMidiNote > 127) return -1;
        if (dstChannel == 8 || dstChannel == 9) return srcMidiNote;
        if (ntr == 1 && ntt == 0) return srcMidiNote;

        const int32_t normSrcRoot = ((srcRoot % 12) + 12) % 12;
        const int32_t normPlayedRoot = ((playedRoot % 12) + 12) % 12;
        const int32_t normBassPedal = (bassPedalRoot >= 0)
            ? (((bassPedalRoot % 12) + 12) % 12)
            : normPlayedRoot;

        const bool isBassTrack = (dstChannel == 10 || bassOn || ntt == 3);
        const int32_t chordIdx34 = std::clamp(playedChord, 0, 33);
        const int32_t family = classifyChordFamily(chordIdx34); // 0=MAJ, 1=MIN, 2=7TH
        const ChordToneProfile targetProfile = getChordToneProfile(chordIdx34);

        const int32_t noteFromSrcRoot = srcMidiNote - normSrcRoot;
        const int32_t relPc = ((noteFromSrcRoot % 12) + 12) % 12;
        const int32_t relOctave = (noteFromSrcRoot >= 0)
            ? (noteFromSrcRoot / 12)
            : ((noteFromSrcRoot - 11) / 12);

        // Break-point clássico Roland (G-70 / BK-9 / E-80): F# (6)
        const int32_t rolandBreakKey = 6;

        if (isBassTrack) {
            const int32_t effectiveRoot = (rolandBassInversion && relPc == 0)
                ? normBassPedal
                : normPlayedRoot;

            int32_t adaptedPc = relPc;
            if (relPc == 0) {
                adaptedPc = 0;
            } else if (relPc == 3 || relPc == 4) {
                adaptedPc = targetProfile.isOnePlusEight ? 0
                    : (targetProfile.isOnePlusFive ? 7 : targetProfile.thirdSemis);
            } else if (relPc == 7) {
                adaptedPc = targetProfile.fifthSemis;
            } else if (relPc == 10 || relPc == 11) {
                adaptedPc = targetProfile.isTriadOnly
                    ? 0 // Roland G-series: baixo limpo volta à fundamental em tríades puras
                    : ((targetProfile.seventhSemis <= 11) ? targetProfile.seventhSemis : 0);
            }

            int32_t rootDelta = (effectiveRoot - normSrcRoot + 12) % 12;
            if (effectiveRoot > rolandBreakKey) {
                rootDelta -= 12;
            }

            int32_t outBass = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;
            const int32_t lowLim = std::clamp(std::min(noteLow, 28), 24, 30);
            const int32_t highLim = std::clamp(std::min(noteHigh, 50), 44, 52);
            while (outBass < lowLim && outBass + 12 <= 127) outBass += 12;
            while (outBass > highLim && outBass - 12 >= lowLim) outBass -= 12;
            return std::clamp(outBass, 0, 127);
        }

        // ====================================================================
        // ROLAND ADAPTIVE INTELLIGENT VOICING (Centrado em C4: janela A3=57 .. Ab4=68)
        // Ordena as notas do acorde alvo na janela fixa [57..68] e distribui cada voz
        // (0=1ª, 1=3ª, 2=5ª, 3=7ª) sem colisão e sem salto de registro!
        // ====================================================================
        if (rolandIntelligentVoicing && (ntr == 1 || dstChannel == 11 || dstChannel == 12 || dstChannel == 13)) {
            int32_t targetPcs[6];
            const int32_t pcCount = buildTargetChordPitchClasses(
                normPlayedRoot,
                chordIdx34,
                targetProfile,
                /*includeColorTones=*/false,
                targetPcs
            );

            // Projeta cada pitch class na janela central Roland [57 (A3) .. 68 (Ab4)] e ordena do grave ao agudo
            int32_t windowNotes[6];
            const int32_t windowBase = 57; // A3 (centrado ao redor de C4=60..E4=64)
            for (int32_t i = 0; i < pcCount; ++i) {
                const int32_t offset = ((targetPcs[i] - (windowBase % 12)) + 12) % 12;
                windowNotes[i] = windowBase + offset;
            }
            for (int32_t i = 0; i < pcCount - 1; ++i) {
                for (int32_t j = i + 1; j < pcCount; ++j) {
                    if (windowNotes[j] < windowNotes[i]) {
                        std::swap(windowNotes[i], windowNotes[j]);
                    }
                }
            }

            // Mapeia o grau da voz gravada (0..3) para o slot correspondente da janela Roland
            int32_t voiceSlot = 0;
            if (relPc <= 2) voiceSlot = 0;
            else if (relPc <= 5) voiceSlot = 1;
            else if (relPc <= 8) voiceSlot = 2;
            else voiceSlot = 3;

            int32_t outNote = (pcCount > 0)
                ? (windowNotes[voiceSlot % pcCount] + 12 * (voiceSlot / pcCount))
                : srcMidiNote;

            // Preserva deslocamento intencional de oitava se a trilha original foi gravada bem acima/abaixo de C4
            if (srcMidiNote >= 72) {
                outNote += 12;
            } else if (srcMidiNote < 48) {
                outNote -= 12;
            }

            const int32_t lowLim = std::clamp(noteLow, 0, 127);
            const int32_t highLim = std::clamp(std::max(lowLim, noteHigh), 0, 127);
            while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
            while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;
            return std::clamp(outNote, 0, 127);
        }

        // ====================================================================
        // ROLAND PARALLEL STL MODE (Phrase 1/2 ou quando Adaptive Voicing está OFF)
        // ====================================================================
        int32_t adaptedPc = relPc;
        if (targetProfile.isOnePlusEight) {
            adaptedPc = 0;
        } else if (targetProfile.isOnePlusFive) {
            adaptedPc = (relPc >= 5 && relPc <= 9) ? 7 : 0;
        } else if (relPc == 0) {
            adaptedPc = 0;
        } else if (relPc == 3 || relPc == 4) {
            adaptedPc = targetProfile.thirdSemis;
        } else if (relPc == 7) {
            adaptedPc = targetProfile.fifthSemis;
        } else if (relPc == 10 || relPc == 11) {
            if (targetProfile.isTriadOnly) {
                adaptedPc = (family == 1) ? 10 : 7;
            } else if (targetProfile.seventhSemis <= 11) {
                adaptedPc = targetProfile.seventhSemis;
            }
        } else if (relPc == 9 && family == 1 && chordIdx34 != 9 && chordIdx34 != 18) {
            adaptedPc = 8;
        }

        int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
        if (normPlayedRoot > rolandBreakKey) {
            rootDelta -= 12;
        }
        int32_t outNote = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;

        const int32_t lowLim = std::clamp(noteLow, 0, 127);
        const int32_t highLim = std::clamp(std::max(lowLim, noteHigh), 0, 127);
        while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
        while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;

        return std::clamp(outNote, 0, 127);
    }
};

// =========================================================================================
// RTOS SEQUENCER & QUANTIZER MATH (1920 PPQN DETERMINISTIC C++ ENGINE)
// =========================================================================================
class RtosSequencerMath {
public:
    static inline int32_t quantizeTick1920(
        int32_t rawTick,
        int32_t gridTicks,
        int32_t totalTicks
    ) {
        if (totalTicks <= 0) return 0;
        const int32_t safeRaw = ((rawTick % totalTicks) + totalTicks) % totalTicks;
        if (gridTicks <= 1) return safeRaw;

        int32_t quantized = ((safeRaw + (gridTicks / 2)) / gridTicks) * gridTicks;
        if (quantized >= totalTicks) {
            quantized = 0;
        }
        return std::clamp(quantized, 0, totalTicks - 1);
    }

    static inline int32_t computeRecordedDurationTicks(
        int32_t rawOnTick,
        int32_t rawOffTick,
        int32_t originalLoopTick,
        int32_t currentLoopTick,
        int32_t totalTicks,
        int64_t timestampOnNs,
        int64_t timestampOffNs,
        float bpm,
        bool isDrumTrack
    ) {
        const int32_t safeTotal = std::max(1, totalTicks);
        const int32_t minGateTicks = isDrumTrack ? 120 : 45;

        // 1. Monotonic 1920 PPQN clock delta (immune to loop wrap-around)
        const int32_t clockDelta = (rawOffTick >= rawOnTick && rawOnTick >= 0)
            ? (rawOffTick - rawOnTick)
            : 0;

        // 2. High-precision nanosecond physical hold time -> 1920 PPQN ticks
        const float safeBpm = std::clamp(bpm, 20.0f, 300.0f);
        const double nanosPerTick = (60000000000.0 / static_cast<double>(safeBpm)) / 1920.0;
        const int64_t elapsedNs = std::max<int64_t>(0, timestampOffNs - timestampOnNs);
        const int32_t timeDelta = (nanosPerTick > 1.0)
            ? static_cast<int32_t>(std::llround(static_cast<double>(elapsedNs) / nanosPerTick))
            : 0;

        // 3. Loop-relative tick delta fallback
        const int32_t loopDelta = (currentLoopTick >= originalLoopTick)
            ? (currentLoopTick - originalLoopTick)
            : std::max(0, safeTotal - originalLoopTick + currentLoopTick);

        int32_t bestMeasured = 0;
        if (clockDelta > 0) {
            bestMeasured = (timeDelta > 0) ? std::min(clockDelta, timeDelta) : clockDelta;
        } else if (timeDelta > 0) {
            bestMeasured = timeDelta;
        } else {
            bestMeasured = loopDelta;
        }

        return std::clamp(std::max(bestMeasured, minGateTicks), minGateTicks, safeTotal);
    }
};

} // namespace MultiArranger

