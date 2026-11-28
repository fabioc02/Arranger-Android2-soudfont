package com.example.domain.casm

import com.example.domain.arranger.ArrangerCoreState
import com.example.domain.chord.YamahaRuleFactory
import com.example.domain.models.CasmChannel
import com.example.domain.models.CasmSection
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.domain.models.NTR
import com.example.domain.models.NTT

/**
 * CASM PLAYBACK ENGINE (Yamaha SFF1 / One Man Band 10)
 * Acopla as regras Ctab/Ctb2 (NoteMute, ChordMute, SourceRoot, SourceChord, NTR, NTT, BassOn, HighKey, Limites, RTR)
 * ao motor de tempo real.
 */
class CasmPlaybackEngine(
    private val state: ArrangerCoreState
) {
    private var currentCasmSections = emptyList<CasmSection>()

    @Volatile
    private var loopCycleSeed: Int = 0

    fun updateStyle(sections: List<CasmSection>) {
        currentCasmSections = sections
        loopCycleSeed = 0
    }

    fun onNewVariationLoopCycle() {
        loopCycleSeed = (loopCycleSeed + 1) and 0x7FFFFFFF
    }

    private fun selectWinningRuleForDestChannel(
        section: CasmSection,
        candidate: CasmChannel,
        playedRoot: Int,
        playedChordId: Int
    ): CasmChannel? {
        val activeForDest = section.channels.filter {
            it.destChannel == candidate.destChannel && it.isActiveForChord(playedRoot, playedChordId)
        }
        if (activeForDest.size <= 1) return candidate

        val anyWeighted = activeForDest.any { it.randomWeight > 0 }
        val pool = if (!anyWeighted) {
            val minSpecificity = activeForDest.minOf {
                val cMask = if (it.chordMuteMask == 0L) 0x3FFFFFFFFL else (it.chordMuteMask and 0x3FFFFFFFFL)
                val nMask = if (it.noteMuteMask == 0) 0x0FFF else (it.noteMuteMask and 0x0FFF)
                java.lang.Long.bitCount(cMask) * 16 + Integer.bitCount(nMask)
            }
            activeForDest.filter {
                val cMask = if (it.chordMuteMask == 0L) 0x3FFFFFFFFL else (it.chordMuteMask and 0x3FFFFFFFFL)
                val nMask = if (it.noteMuteMask == 0) 0x0FFF else (it.noteMuteMask and 0x0FFF)
                (java.lang.Long.bitCount(cMask) * 16 + Integer.bitCount(nMask)) == minSpecificity
            }
        } else {
            activeForDest
        }

        if (pool.size == 1) {
            return if (pool[0].sourceChannel == candidate.sourceChannel) candidate else null
        }

        val totalWeight = pool.sumOf { if (it.randomWeight > 0) it.randomWeight else 10 }.coerceAtLeast(1)
        val hash = ((loopCycleSeed * 1103515245 + candidate.destChannel * 12345) ushr 1) % totalWeight
        var acc = 0
        var winner = pool[0]
        for (rule in pool) {
            acc += if (rule.randomWeight > 0) rule.randomWeight else 10
            if (hash < acc) {
                winner = rule
                break
            }
        }
        return if (winner.sourceChannel == candidate.sourceChannel) candidate else null
    }

    fun findCasmSection(sectionName: String): CasmSection? {
        val cleanSection = sectionName.trim()
        return currentCasmSections.find { it.name.trim().equals(cleanSection, ignoreCase = true) }
            ?: currentCasmSections.find { it.name.replace(" ", "").equals(cleanSection.replace(" ", ""), ignoreCase = true) }
            ?: if (cleanSection.equals("Break", ignoreCase = true)) currentCasmSections.find { it.name.trim().equals("Fill In BA", ignoreCase = true) } else null
            ?: if (cleanSection.equals("Fill In BA", ignoreCase = true)) currentCasmSections.find { it.name.trim().equals("Break", ignoreCase = true) } else null
            ?: currentCasmSections.firstOrNull()
    }

    /**
     * Resolve a regra Ctab/Ctb2 ativa para um canal de origem (0..15) na seção atual e para o acorde tocado.
     * - Suporte a Trilhas Alternativas (Alternative Tracks): Um mesmo estilo pode ter 2 ou mais trilhas de
     *   origem (`srcTrack`) apontando para o mesmo `destChannel` (ex: duas trilhas enviando para o Canal 13),
     *   mas com máscaras `noteMuteMask` (12 bits C..B) e `chordMuteMask` (34 bits 0..33) complementares
     *   ou pesos de sorteio (`randomWeight` 0x1002EB10).
     * - Garante que apenas uma trilha alternativa vença por `destChannel` em cada ciclo de loop!
     */
    fun resolveActiveRule(
        srcChannel: Int,
        sectionName: String,
        currentChord: Chord
    ): CasmChannel? {
        val casmSection = findCasmSection(sectionName)
        if (casmSection != null) {
            val rulesForSrc = casmSection.findRulesForSourceChannel(srcChannel)
            if (rulesForSrc.isNotEmpty()) {
                val matched = rulesForSrc.firstOrNull { rule ->
                    rule.isActiveForChord(currentChord.rootKey, currentChord.type.yamahaId)
                } ?: return null
                return selectWinningRuleForDestChannel(
                    section = casmSection,
                    candidate = matched,
                    playedRoot = currentChord.rootKey,
                    playedChordId = currentChord.type.yamahaId
                )
            }
            // Se nenhuma outra trilha usa srcChannel, verifica se há uma regra direta sem colisão de Alternative Track
            val rulesForDest = casmSection.channels.filter { it.destChannel == srcChannel && it.sourceChannel == srcChannel }
            if (rulesForDest.isNotEmpty()) {
                val matched = rulesForDest.firstOrNull { rule ->
                    rule.isActiveForChord(currentChord.rootKey, currentChord.type.yamahaId)
                } ?: return null
                return selectWinningRuleForDestChannel(
                    section = casmSection,
                    candidate = matched,
                    playedRoot = currentChord.rootKey,
                    playedChordId = currentChord.type.yamahaId
                )
            }
            // Se já existem outras trilhas no CASM apontando para srcChannel como destChannel (Alternative Tracks),
            // e este srcChannel não possui entrada no CSEG, ele não pertence a esta seção!
            if (casmSection.channels.isNotEmpty()) {
                val anyRuleInOtherSection = currentCasmSections.flatMap { it.findRulesForSourceChannel(srcChannel) }
                if (anyRuleInOtherSection.isNotEmpty()) {
                    return anyRuleInOtherSection.firstOrNull { rule ->
                        rule.isActiveForChord(currentChord.rootKey, currentChord.type.yamahaId)
                    }
                }
            }
        }

        return createDefaultRule(srcChannel, sectionName)
    }

    /**
     * Templates Automáticos de CASM/Ctab por Canal (Padrão Yamaha SFF1 / One Man Band 10/11):
     * - Em estilos .sty carregados/importados, resolveActiveRule() usa 100% os valores originais
     *   de noteLowLimit, noteHighLimit e highKey lidos do bloco Ctab/Ctb2 do arquivo .sty.
     * - Como fallback quando um canal não possui bloco Ctab explícito, usa os limites padrão
     *   compatíveis com highKey = 7 (G) / 6 (F#) para evitar salto de oitava ao tocar G#, A, Bb e B.
     */
    fun createDefaultRule(channel: Int, sectionName: String = "Main A"): CasmChannel {
        val ch = channel.coerceIn(0, 15)
        val isIntroOrEnding = sectionName.startsWith("Intro", ignoreCase = true) ||
            sectionName.startsWith("Ending", ignoreCase = true)
        return when (ch) {
            8, 9 -> CasmChannel(
                sourceChannel = ch,
                destChannel = ch,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                ntr = NTR.ROOT_FIXED,
                ntt = NTT.BYPASS,
                highKey = 0,
                noteLowLimit = 0,
                noteHighLimit = 127,
                retriggerRule = com.example.domain.models.RTR.STOP,
                partName = if (ch == 8) "SubRhythm" else "Rhythm",
                isBassOn = false
            )
            10 -> CasmChannel(
                sourceChannel = ch,
                destChannel = ch,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                ntr = NTR.ROOT_TRANS,
                ntt = NTT.BASS,
                highKey = 7, // G
                noteLowLimit = 28, // E1
                noteHighLimit = 55, // G3
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT_TO_ROOT,
                partName = "Bass",
                isBassOn = true
            )
            11 -> CasmChannel(
                sourceChannel = ch,
                destChannel = ch,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                ntr = NTR.ROOT_TRANS,
                ntt = NTT.CHORD,
                highKey = 6, // F#
                noteLowLimit = 40, // E2
                noteHighLimit = 68, // G#4
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT,
                partName = "Chord1",
                isBassOn = false
            )
            12 -> CasmChannel(
                sourceChannel = ch,
                destChannel = ch,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                ntr = NTR.ROOT_TRANS,
                ntt = NTT.MELODY,
                highKey = 6, // F#
                noteLowLimit = 40, // E2
                noteHighLimit = 72, // C5
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT,
                partName = "Chord2",
                isBassOn = false
            )
            13 -> CasmChannel(
                sourceChannel = ch,
                destChannel = ch,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                ntr = NTR.ROOT_TRANS,
                ntt = NTT.CHORD,
                highKey = 7, // G
                noteLowLimit = 45, // A2
                noteHighLimit = 76, // E5
                retriggerRule = com.example.domain.models.RTR.PITCH_SHIFT,
                partName = "Pad",
                isBassOn = false
            )
            else -> CasmChannel(
                sourceChannel = ch,
                destChannel = ch,
                sourceChordRoot = "C",
                sourceChordType = "Maj7",
                ntr = NTR.ROOT_TRANS,
                ntt = if (isIntroOrEnding) NTT.MELODIC_MINOR else NTT.MELODY,
                highKey = 7, // G
                noteLowLimit = 48, // C3
                noteHighLimit = 84, // C6
                retriggerRule = com.example.domain.models.RTR.RETRIGGER,
                partName = if (ch == 14) "Phrase1" else "Phrase2",
                isBassOn = false
            )
        }
    }

    fun processNoteWithRule(
        originalNote: Int,
        rule: CasmChannel,
        currentChord: Chord,
        currentBassNote: Int,
        overrideSourceRootKey: Int? = null,
        overrideSourceChordType: ChordType? = null
    ): Int {
        // Resolve sub-faixa Low / Mid / High se o canal veio de um bloco SFF2 (Ctab2 / Ctb2)
        val effectiveRule = rule.resolveForNote(originalNote)

        val isDrumTrack = effectiveRule.sourceChannel == 8 || effectiveRule.sourceChannel == 9 ||
            effectiveRule.destChannel == 8 || effectiveRule.destChannel == 9 ||
            effectiveRule.partName.contains("drum", ignoreCase = true) ||
            effectiveRule.partName.contains("rhythm", ignoreCase = true)

        if (isDrumTrack || effectiveRule.ntr == NTR.BYPASS || effectiveRule.ntt == NTT.BYPASS) {
            return originalNote.coerceIn(0, 127)
        }

        val rootNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        val sourceRootKey = overrideSourceRootKey
            ?: rootNames.indexOf(effectiveRule.sourceChordRoot).takeIf { it >= 0 }
            ?: 0
        val sourceChordType = overrideSourceChordType
            ?: ChordType.fromCasmName(effectiveRule.sourceChordType)
        val sourceChord = Chord(rootKey = sourceRootKey, type = sourceChordType, bassKey = sourceRootKey)

        // Slash Chords / Fingered On-Bass (ex: C/E, G/B, Am/G, D/F#):
        // Quando BassOn == true (ou canal 11 Bass), usa currentChord.bassKey ou currentBassNote como fundamental do contrabaixo!
        val slashBassKey = when {
            currentBassNote in 0..127 -> (currentBassNote % 12 + 12) % 12
            else -> currentChord.bassKey
        }
        val effectiveDestChord = if (effectiveRule.isBassOn || effectiveRule.destChannel == 10) {
            currentChord.copy(bassKey = slashBassKey)
        } else {
            currentChord
        }

        val yamahaRule = YamahaRuleFactory.getRule(effectiveRule.ntr, effectiveRule.ntt, effectiveRule.isBassOn, effectiveRule.destChannel)
        return yamahaRule.transpose(originalNote, sourceChord, effectiveDestChord, effectiveRule)
    }

    fun processNote(
        originalNote: Int,
        channel: Int,
        sectionName: String,
        currentChord: Chord,
        currentBassNote: Int,
        overrideSourceRootKey: Int? = null,
        overrideSourceChordType: ChordType? = null
    ): Int {
        val rule = resolveActiveRule(channel, sectionName, currentChord)
            ?: createDefaultRule(channel, sectionName)
        return processNoteWithRule(
            originalNote = originalNote,
            rule = rule,
            currentChord = currentChord,
            currentBassNote = currentBassNote,
            overrideSourceRootKey = overrideSourceRootKey,
            overrideSourceChordType = overrideSourceChordType
        )
    }
}
