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

// ============================================================================
// MOTOR 2: KORG PA-SERIES ARRANGER ENGINE (Pa4X / Pa5X / Pa1000 / Pa700 / i-Series)
// Regras Oficiais Implementadas:
//   1. Korg Parallel Bass & Accompaniment NTT (`0x06000cdd` / `0x06000cf5`):
//      - `korgNttMode`:
//        * 0 = Parallel (Korg Default: preserva a melodia do riff alterando cirurgicamente 3ª, 5ª e 7ª + tabela NTT12)
//        * 1 = Fixed / Chord (Close Voicing inteligente com Voice Leading mínimo em torno do centro harmônico)
//        * 2 = Fifth / Root-5th (prioriza Tônica e 5ª nos tempos fortes)
//        * 3 = No Transpose / Bypass (percussão / efeitos)
//   2. Korg Bass Wrap-Around Point (Ponto de Quebra configurável: padrão E1=28..C3=60, ou relativo ao WrapKey 0..11):
//      - Quando a transposição empurra a nota do baixo além do Wrap-Around Point, dobra exatamente -12 semitons
//        mantendo o contrabaixo na região grave de peso sem embolar e sem pular para região de guitarra.
//   3. Korg BassToLowest / Inverted Bass (`0x0400067f`):
//      - Quando o músico toca um acorde invertido (ex: C/E, D/F#, G/B), a tônica fundamental (C) do padrão
//        de baixo é redirecionada para a nota mais grave da mão esquerda (E, F#, B), enquanto as notas de
//        passagem do riff (3ª, 5ª, 7ª) continuam seguindo a harmonia do acorde principal!
//   4. Korg Close Voicing (Acc 1..5):
//      - Mantém as vozes de acompanhamento (Cordas, Pads, Brass, Piano, Guitar) dentro da janela de
//        condução de vozes sem saltos bruscos de oitava.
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
        int32_t korgWrapAroundKey,     // 0..11 (ex: 4=E, 5=F, 7=G, 11=B)
        bool korgBassToLowest,         // Inverted Bass (0x0400067f)
        int32_t korgNttType,           // 0 = Auto (Parallel/Fixed), 1 = Parallel Force, 2 = Fixed Close Voicing, 3 = Chord Root-5th
        bool korgCloseVoicingEnabled,  // Voice leading fechado nas tracks Acc 1..5
        bool korgOctaveBass            // Sub-Octave Bass reinforcement (-12st quando acima de C2=36)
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
        const ChordToneProfile srcProfile = getChordToneProfile(srcChordIdx38);

        // 1+8 (Uníssono/Oitava) e 1+5 (Power Chord): silencia ou redireciona terças/sétimas nas tracks harmônicas
        const int32_t noteFromSrcRoot = srcMidiNote - normSrcRoot;
        const int32_t relPc = ((noteFromSrcRoot % 12) + 12) % 12;
        const int32_t relOctave = (noteFromSrcRoot >= 0)
            ? (noteFromSrcRoot / 12)
            : ((noteFromSrcRoot - 11) / 12);

        // Short-circuit apenas quando o acorde tocado é estritamente idêntico ao acorde fonte (mesma tônica e mesmo tipo)
        const bool isSameRootAndChord = (normPlayedRoot == normSrcRoot) && (chordIdx38 == srcChordIdx38);
        if (isSameRootAndChord && (!isBassTrack || !korgBassToLowest || normBassPedal == normPlayedRoot) && (!korgCloseVoicingEnabled || isBassTrack)) {
            if (isBassTrack) {
                const int32_t anchorRoot = normSrcRoot + (relOctave * 12);
                return foldKorgBassNote(srcMidiNote, anchorRoot, noteLow, noteHigh, korgOctaveBass);
            }
            return std::clamp(srcMidiNote, 0, 127);
        }

        // ====================================================================
        // MODO GUITARRA KORG / vArranger2 6-STRING ENGINE (NTR == 2)
        // Usa os 456 shapes reais de 6 cordas (kAllGuitarShapes[456][14])
        // ====================================================================
        if (ntr == 2 && !isBassTrack) {
            // Mapeia (chordIdx38, normPlayedRoot) na tabela de shapes de guitarra (38 acordes * 12 tons = 456 shapes!)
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
        // TRACK DE CONTRABAIXO KORG PA-SERIES (Parallel Bass NTT + BassToLowest + Wrap-Around)
        // Baseado em 0x06000cdd (arg2 = 0,1,4,2,9,12) e 0x0400067f (_BassToLowest)
        // ====================================================================
        if (isBassTrack) {
            // Na Korg, quando BassToLowest está ativo e há um acorde invertido (ex: C/E),
            // a Tônica do riff (relPc == 0) vai para o Baixo Invertido (E = normBassPedal),
            // enquanto as notas de passagem (3ª, 5ª, 7ª) seguem a escala do acorde principal (normPlayedRoot)
            const bool isSlashChord = korgBassToLowest && (normBassPedal != normPlayedRoot);

            int32_t adaptedPc = relPc;
            if (isSlashChord && relPc == 0) {
                // Nota fundamental do baixo no tempo forte -> Toca a nota mais grave da mão esquerda (Slash Bass)
                int32_t slashDelta = (normBassPedal - normSrcRoot + 12) % 12;
                const int32_t wrapKey = (korgWrapAroundKey >= 0 && korgWrapAroundKey <= 11)
                    ? korgWrapAroundKey
                    : std::clamp(highKey, 0, 11);
                if ((normSrcRoot + slashDelta) > wrapKey) {
                    slashDelta -= 12;
                }
                int32_t outBass = srcMidiNote + slashDelta;
                return foldKorgBassNote(outBass, outBass, noteLow, noteHigh, korgOctaveBass);
            }

            // Adaptação Paralela Cirúrgica da Korg (0x06000cdd):
            // Trava a Tônica (relPc == 0) sempre em 0 para impedir que a coluna 0 da tabela 138..175 desloque a fundamental!
            if (relPc == 0) {
                adaptedPc = 0;
            } else if (relPc == 3 || relPc == 4) {
                // Se o estilo original tinha 3ª menor (3) ou 3ª maior (4), adapta para a 3ª do acorde atual
                if (targetProfile.isOnePlusEight) {
                    adaptedPc = 0;
                } else if (targetProfile.isOnePlusFive) {
                    adaptedPc = 7;
                } else {
                    adaptedPc = targetProfile.thirdSemis;
                }
            } else if (relPc == 6 || relPc == 7 || relPc == 8) {
                // Se o estilo tinha 5ª, adapta para 5ª justa (7), diminuta (6) ou aumentada (8)
                if (relPc == 7 || targetProfile.fifthSemis != 7) {
                    adaptedPc = targetProfile.fifthSemis;
                }
            } else if (relPc == 10 || relPc == 11) {
                // Sétima no baixo (walking bass / slap octave-7th)
                if (targetProfile.isTriadOnly) {
                    adaptedPc = (relPc == 11) ? 0 : 10;
                } else if (targetProfile.seventhSemis <= 11) {
                    adaptedPc = targetProfile.seventhSemis;
                }
            } else if (korgNttType >= 0) {
                // Consulta a tabela cromática Korg Chord/Bass (índice 0-based 214..251 em kAllNttAndKorgTables) para notas de passagem (2ª, 4ª, 6ª)
                const int32_t korgBassTableIdx = 214 + chordIdx38;
                if (korgBassTableIdx >= 214 && korgBassTableIdx < 252) {
                    const int8_t delta = vArrangerEngine::kAllNttAndKorgTables[korgBassTableIdx][relPc];
                    adaptedPc = relPc + delta;
                }
            }

            // Transposição da Tônica com Korg Wrap-Around Point
            const int32_t effectiveWrapKey = (korgWrapAroundKey >= 0 && korgWrapAroundKey <= 11)
                ? korgWrapAroundKey
                : std::clamp(highKey, 0, 11);

            int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
            if ((normSrcRoot + rootDelta) > effectiveWrapKey) {
                rootDelta -= 12;
            }

            const int32_t anchorRoot = normSrcRoot + rootDelta + (relOctave * 12);
            const int32_t outBass = anchorRoot + adaptedPc;
            return foldKorgBassNote(outBass, anchorRoot, noteLow, noteHigh, korgOctaveBass);
        }

        // ====================================================================
        // TRACKS DE ACOMPANHAMENTO HARMÔNICO KORG (ACC 1..5 / CHORD 1..2 / PAD / PHRASE 1..2)
        // ====================================================================
        int32_t adaptedPc = relPc;
        const int32_t effectiveNttType = (korgNttType >= 0) ? korgNttType : 0;

        // 1. Verifica modos especiais 1+8 e 1+5
        if (targetProfile.isOnePlusEight) {
            adaptedPc = 0;
        } else if (targetProfile.isOnePlusFive) {
            adaptedPc = (relPc >= 5 && relPc <= 9) ? 7 : 0;
        } else {
            // Seleciona a tabela Korg NTT correspondente ao tipo de trilha (índices 0-based reais em kAllNttAndKorgTables):
            //   - Bloco 5 (idx 138..175, linha 177): Korg Parallel Melody/Phrase (0x081d7b)
            //   - Bloco 6 (idx 176..213, linha 215): Korg Minor-Source Parallel (0x082149)
            //   - Bloco 7 (idx 214..251, linha 253): Korg Chord / Close Voicing (0x0824fd)
            //   - Bloco 8 (idx 252..289, linha 291): Korg 7th-Source Adaptation (0x0828b2)
            const int32_t srcFamily = classifyChordFamily(srcChord);
            if (korgNttType >= 0) {
                int32_t baseTableOffset = 138; // Default Maj Source Parallel (0x081d7b)
                if (ntt == 2 || effectiveNttType == 2) {
                    baseTableOffset = 214; // Chord / Fixed Voicing (0x0824fd)
                } else if (srcFamily == 1) {
                    baseTableOffset = 176; // Minor Source (0x082149)
                } else if (srcFamily == 2) {
                    baseTableOffset = 252; // 7th Source (0x0828b2)
                }

                const int32_t tableIdx = baseTableOffset + chordIdx38;
                if (tableIdx >= 0 && tableIdx < 439) {
                    const int8_t tableDelta = vArrangerEngine::kAllNttAndKorgTables[tableIdx][relPc];
                    adaptedPc = relPc + tableDelta;
                }
            }

            // Garantia cirúrgica Korg para Tônica (0), 3ª (3/4), 5ª (7) e 7ª (10/11) em todas as famílias (MAJ/MIN/7TH)
            // para que Parallel, Parallel Riff e Fixed / Close Voicing transponham todos os acordes sem erro:
            if (relPc == 0) {
                adaptedPc = 0;
            } else if (relPc == 3 || relPc == 4) {
                adaptedPc = targetProfile.thirdSemis;
            } else if (relPc == 7) {
                adaptedPc = targetProfile.fifthSemis;
            } else if (relPc == 10 || relPc == 11) {
                if (targetProfile.isTriadOnly) {
                    adaptedPc = (ntt == 2 || effectiveNttType == 2 || effectiveNttType == 3)
                        ? targetProfile.fifthSemis
                        : 12;
                } else {
                    adaptedPc = targetProfile.seventhSemis;
                }
            }
        }

        // 2. Cálculo da Oitava e Condução de Vozes (Korg Close Voicing vs Parallel Root Trans)
        const bool useCloseVoicing = (korgCloseVoicingEnabled || effectiveNttType == 2) &&
            (ntr == 1 || effectiveNttType == 2 || dstChannel == 11 || dstChannel == 12 || dstChannel == 13);

        int32_t outNote = 0;
        if (useCloseVoicing) {
            // Korg Close Voicing (Condução de Vozes Mínima):
            // Calcula a nota alvo na mesma região de altura da nota original (srcMidiNote),
            // escolhendo a oitava que minimiza a distância em semitons (máximo +-6 semitons da nota original)!
            const int32_t targetPitchClass = ((normPlayedRoot + adaptedPc) % 12 + 12) % 12;
            const int32_t srcPitchClass = ((srcMidiNote % 12) + 12) % 12;
            int32_t shortestDelta = targetPitchClass - srcPitchClass;
            if (shortestDelta > 6) shortestDelta -= 12;
            if (shortestDelta < -6) shortestDelta += 12;
            outNote = srcMidiNote + shortestDelta;
        } else {
            // Korg Parallel Transposition com Wrap-Around Point
            const int32_t effectiveWrapKey = (korgWrapAroundKey >= 0 && korgWrapAroundKey <= 11)
                ? korgWrapAroundKey
                : std::clamp(highKey, 0, 11);
            int32_t rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12;
            if ((normSrcRoot + rootDelta) > effectiveWrapKey) {
                rootDelta -= 12;
            }
            outNote = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;
        }

        // 3. Limites de Tessitura (NoteLow .. NoteHigh)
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
        // Piso grave em C1 (24) para evitar salto brusco de -10 semitons entre Dm (26->38) e E (28).
        const int32_t lowLim = (noteLow <= 28) ? 24 : std::clamp(noteLow, 24, 36);
        const int32_t highLim = std::clamp(noteHigh > 36 ? noteHigh : 60, 48, 76);
        const int32_t maxAnchorRoot = std::min(highLim - 12, 47);

        // Dobra o padrão inteiro de baixo pela mesma quantidade de oitavas ancorada na tônica do acorde
        // para que a 3ª e a 5ª nunca sejam invertidas para baixo da tônica!
        int32_t octaveShift = 0;
        while (anchorRoot + octaveShift < lowLim) {
            octaveShift += 12;
        }
        while (anchorRoot + octaveShift > maxAnchorRoot && (anchorRoot + octaveShift - 12) >= lowLim) {
            octaveShift -= 12;
        }

        int32_t foldedRoot = anchorRoot + octaveShift;
        // Korg Sub-Octave Bass: desloca o padrão inteiro -12 quando a tônica dobrada >= C2 (36),
        // produzindo uma escala grave contínua C1(24)..B1(35) sem saltos e sem 5ª abaixo da tônica!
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
// Regras Oficiais Implementadas (Doc 4):
//   1. Ketron NTT12 Chromatic Tables (Blocos 9, 10, 11 e 12 de kAllNttAndKorgTables:
//      índices 0-based 290..327, 328..365, 366..403 -> 0x082c75, 0x08302b, 0x0833e6):
//      - Adapta riffs complexos de guitarra, metais e baixos latinos/europeus da Ketron
//        preservando tensões cromáticas de aproximação.
//   2. Ketron Live Guitar & Riff Mode:
//      - Usa os shapes de 6 cordas (kAllGuitarShapes) quando em modo Guitar/Live Guitar,
//        e Voice Leading inteligente para Chord 1..5.
//   3. Ketron BassToLowest (Inversão direta do contrabaixo + Walk Bass Adaptation).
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

        // Tabelas Oficiais Ketron NTT12 (índices 0-based reais em kAllNttAndKorgTables):
        //   - Bloco 290..327 (linha 329, 0x082c75): Ketron Chord / Pad Table
        //   - Bloco 328..365 (linha 367, 0x08302b): Ketron Riff / Phrase Table
        //   - Bloco 366..403 (linha 405, 0x0833e6): Ketron Bass / Groove Table
        int32_t tableBase = 290;
        if (isBassTrack) {
            tableBase = 366;
        } else if (ketronRiffModeEnabled || dstChannel == 14 || dstChannel == 15) {
            tableBase = 328;
        }

        int32_t adaptedPc = relPc;
        const int32_t tableIdx = tableBase + chordIdx38;
        if (tableIdx >= 0 && tableIdx < 439) {
            adaptedPc = relPc + vArrangerEngine::kAllNttAndKorgTables[tableIdx][relPc];
        }

        // Ajuste cirúrgico Ketron para Tônica (0), 3ª (3/4), 5ª (7) e 7ª (10/11)
        if (relPc == 0) {
            adaptedPc = 0;
        } else if (relPc == 3 || relPc == 4) {
            adaptedPc = targetProfile.thirdSemis;
        } else if (relPc == 7) {
            adaptedPc = targetProfile.fifthSemis;
        } else if ((relPc == 10 || relPc == 11) && targetProfile.isTriadOnly) {
            adaptedPc = isBassTrack ? 0 : targetProfile.fifthSemis;
        } else if ((relPc == 10 || relPc == 11) && !targetProfile.isTriadOnly) {
            adaptedPc = targetProfile.seventhSemis;
        }

        // Ketron BassToLowest
        const int32_t effectiveTargetRoot = (isBassTrack && ketronBassToLowest && relPc == 0)
            ? normBassPedal
            : normPlayedRoot;

        int32_t rootDelta = (effectiveTargetRoot - normSrcRoot + 12) % 12;
        const int32_t effHighKey = std::clamp(highKey, 0, 11);
        if ((normSrcRoot + rootDelta) > effHighKey) {
            rootDelta -= 12;
        }

        int32_t outNote = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;

        // Voice Leading Ketron para Chord 1 & 2 e Pad (quando NTR == ROOT_FIXED)
        if (!isBassTrack && !ketronRiffModeEnabled && (ntr == 1)) {
            const int32_t targetPc = ((effectiveTargetRoot + adaptedPc) % 12 + 12) % 12;
            const int32_t srcPc = ((srcMidiNote % 12) + 12) % 12;
            int32_t delta = targetPc - srcPc;
            if (delta > 6) delta -= 12;
            if (delta < -6) delta += 12;
            outNote = srcMidiNote + delta;
        }

        const int32_t lowLim = isBassTrack
            ? std::clamp(std::min(noteLow, 28), 24, 32)
            : std::clamp(noteLow, 0, 127);
        const int32_t highLim = std::clamp(std::max(lowLim, noteHigh), 0, 127);
        while (outNote < lowLim && outNote + 12 <= 127) outNote += 12;
        while (outNote > highLim && outNote - 12 >= 0) outNote -= 12;

        return std::clamp(outNote, 0, 127);
    }
};

// ============================================================================
// MOTOR 4: ROLAND G8 / EV / STL ARRANGER ENGINE (G-70 / E-80 / EA-7 / BK-9 / G-1000)
// Regras Oficiais Implementadas (Doc 3):
//   1. Roland MAJ / MIN / 7TH Harmonic Adaptation & NTT12 Chromatic Tables
//      (Blocos 1, 2, 3 e 4 de kAllNttAndKorgTables: offsets 0..33, 34..67, 68..106, 107..141):
//   2. Roland Adaptive Chord Voicing (Root-Fixed Intelligent Inversion around C4)
//   3. Roland Slash Bass / Inverted Bass & Break-Point Wrapping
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
        const ChordToneProfile targetProfile = getChordToneProfile(chordIdx34);

        const int32_t noteFromSrcRoot = srcMidiNote - normSrcRoot;
        const int32_t relPc = ((noteFromSrcRoot % 12) + 12) % 12;
        const int32_t relOctave = (noteFromSrcRoot >= 0)
            ? (noteFromSrcRoot / 12)
            : ((noteFromSrcRoot - 11) / 12);

        // Tabelas Roland / NTT12 (Bloco 34..67 possui coluna 0 = 0 para manter a Tônica intacta)
        const int32_t tableBase = 34;
        int32_t adaptedPc = relPc;
        const int32_t tableIdx = tableBase + chordIdx34;
        if (tableIdx >= 0 && tableIdx < 68) {
            adaptedPc = relPc + vArrangerEngine::kAllNttAndKorgTables[tableIdx][relPc];
        }

        // Adaptação Harmônica Roland MAJ/MIN/7TH (Tônica, 3ª, 5ª e 7ª sempre exatas)
        if (relPc == 0) {
            adaptedPc = 0;
        } else if (relPc == 3 || relPc == 4) {
            adaptedPc = targetProfile.thirdSemis;
        } else if (relPc == 7) {
            adaptedPc = targetProfile.fifthSemis;
        } else if (relPc == 10 || relPc == 11) {
            if (targetProfile.isTriadOnly) {
                adaptedPc = isBassTrack ? 0 : 7;
            } else {
                adaptedPc = targetProfile.seventhSemis;
            }
        }

        const int32_t effectiveRoot = (isBassTrack && rolandBassInversion && relPc == 0)
            ? normBassPedal
            : normPlayedRoot;

        int32_t outNote = 0;
        if (!isBassTrack && rolandIntelligentVoicing && (ntr == 1 || dstChannel == 11 || dstChannel == 12 || dstChannel == 13)) {
            const int32_t targetPc = ((effectiveRoot + adaptedPc) % 12 + 12) % 12;
            const int32_t srcPc = ((srcMidiNote % 12) + 12) % 12;
            int32_t delta = targetPc - srcPc;
            if (delta > 6) delta -= 12;
            if (delta < -6) delta += 12;
            outNote = srcMidiNote + delta;
        } else {
            int32_t rootDelta = (effectiveRoot - normSrcRoot + 12) % 12;
            const int32_t effHighKey = std::clamp(highKey, 0, 11);
            if ((normSrcRoot + rootDelta) > effHighKey) {
                rootDelta -= 12;
            }
            outNote = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc;
        }

        const int32_t lowLim = isBassTrack
            ? std::clamp(std::min(noteLow, 28), 24, 32)
            : std::clamp(noteLow, 0, 127);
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

