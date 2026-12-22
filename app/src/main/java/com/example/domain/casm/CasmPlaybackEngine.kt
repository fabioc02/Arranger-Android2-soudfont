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

    // Pre-indexed section lookup by normalized name
    @Volatile
    private var sectionLookupMap: Map<String, CasmSection> = emptyMap()

    // Pre-indexed O(1) cache for non-weighted rules:
    // sectionName -> Flat array [srcChannel (0..15) * 12 * 36 + (rootKey % 12) * 36 + (chordId and 35)]
    @Volatile
    private var staticRuleLookupCache: Map<String, Array<CasmChannel?>> = emptyMap()

    // Flag per section indicating whether any rule in that section uses randomWeight > 0
    @Volatile
    private var sectionHasRandomWeights: Map<String, Boolean> = emptyMap()

    // Pre-computed default rules [channel 0..15][0 = Main/Fill, 1 = Intro/Ending]
    private val defaultRuleCache: Array<Array<CasmChannel>> = Array(16) { ch ->
        arrayOf(
            createDefaultRuleInternal(ch, isIntroOrEnding = false),
            createDefaultRuleInternal(ch, isIntroOrEnding = true)
        )
    }

    fun updateStyle(sections: List<CasmSection>) {
        currentCasmSections = sections
        loopCycleSeed = 0
        rebuildLookupCaches(sections)
    }

    private fun rebuildLookupCaches(sections: List<CasmSection>) {
        if (sections.isEmpty()) {
            sectionLookupMap = emptyMap()
            staticRuleLookupCache = emptyMap()
            sectionHasRandomWeights = emptyMap()
            return
        }
        val secMap = HashMap<String, CasmSection>(sections.size * 3)
        val cacheMap = HashMap<String, Array<CasmChannel?>>(sections.size * 3)
        val weightMap = HashMap<String, Boolean>(sections.size * 3)

        for (sec in sections) {
            val clean = sec.name.trim()
            val lower = clean.lowercase()
            val compact = lower.replace(" ", "")
            val hasWeights = sec.channels.any { it.randomWeight > 0 }

            val table = arrayOfNulls<CasmChannel>(16 * 12 * 36)
            for (ch in 0..15) {
                for (root in 0..11) {
                    for (chordId in 0..35) {
                        table[(ch * 12 + root) * 36 + chordId] =
                            computeActiveRuleUncached(sec, ch, root, chordId)
                    }
                }
            }

            for (key in listOf(sec.name, clean, lower, compact)) {
                secMap[key] = sec
                cacheMap[key] = table
                weightMap[key] = hasWeights
            }
            if (clean.equals("Fill In BA", ignoreCase = true)) {
                for (alias in listOf("Break", "break")) {
                    secMap[alias] = sec
                    cacheMap[alias] = table
                    weightMap[alias] = hasWeights
                }
            } else if (clean.equals("Break", ignoreCase = true)) {
                for (alias in listOf("Fill In BA", "fill in ba", "fillinba")) {
                    secMap[alias] = sec
                    cacheMap[alias] = table
                    weightMap[alias] = hasWeights
                }
            }
        }
        sectionLookupMap = secMap
        staticRuleLookupCache = cacheMap
        sectionHasRandomWeights = weightMap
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
        val fast = sectionLookupMap[sectionName]
            ?: sectionLookupMap[sectionName.trim().lowercase()]
        if (fast != null) return fast
        val cleanSection = sectionName.trim()
        return currentCasmSections.find { it.name.trim().equals(cleanSection, ignoreCase = true) }
            ?: currentCasmSections.find { it.name.replace(" ", "").equals(cleanSection.replace(" ", ""), ignoreCase = true) }
            ?: if (cleanSection.equals("Break", ignoreCase = true)) currentCasmSections.find { it.name.trim().equals("Fill In BA", ignoreCase = true) } else null
            ?: if (cleanSection.equals("Fill In BA", ignoreCase = true)) currentCasmSections.find { it.name.trim().equals("Break", ignoreCase = true) } else null
            ?: currentCasmSections.firstOrNull()
    }

    private fun computeActiveRuleUncached(
        casmSection: CasmSection,
        srcChannel: Int,
        playedRoot: Int,
        playedChordId: Int
    ): CasmChannel? {
        val rulesForSrc = casmSection.findRulesForSourceChannel(srcChannel)
        if (rulesForSrc.isNotEmpty()) {
            val matched = rulesForSrc.firstOrNull { rule ->
                rule.isActiveForChord(playedRoot, playedChordId)
            } ?: return null
            return selectWinningRuleForDestChannel(
                section = casmSection,
                candidate = matched,
                playedRoot = playedRoot,
                playedChordId = playedChordId
            )
        }
        val rulesForDest = casmSection.channels.filter { it.destChannel == srcChannel && it.sourceChannel == srcChannel }
        if (rulesForDest.isNotEmpty()) {
            val matched = rulesForDest.firstOrNull { rule ->
                rule.isActiveForChord(playedRoot, playedChordId)
            } ?: return null
            return selectWinningRuleForDestChannel(
                section = casmSection,
                candidate = matched,
                playedRoot = playedRoot,
                playedChordId = playedChordId
            )
        }
        if (casmSection.channels.isNotEmpty()) {
            val anyRuleInOtherSection = currentCasmSections.flatMap { it.findRulesForSourceChannel(srcChannel) }
            if (anyRuleInOtherSection.isNotEmpty()) {
                return anyRuleInOtherSection.firstOrNull { rule ->
                    rule.isActiveForChord(playedRoot, playedChordId)
                }
            }
        }
        return createDefaultRule(srcChannel, casmSection.name)
    }

    /**
     * Resolve a regra Ctab/Ctb2 ativa para um canal de origem (0..15) na seção atual e para o acorde tocado.
     * Otimizado com tabela O(1) zero-allocation para que o thread de áudio/tick de 1920 PPQ
     * nunca aloque listas nem execute filtros por evento.
     */
    fun resolveActiveRule(
        srcChannel: Int,
        sectionName: String,
        currentChord: Chord
    ): CasmChannel? {
        val ch = srcChannel.coerceIn(0, 15)
        val root = ((currentChord.rootKey % 12) + 12) % 12
        val chordId = currentChord.type.yamahaId.coerceIn(0, 35)

        val hasWeights = sectionHasRandomWeights[sectionName]
            ?: sectionHasRandomWeights[sectionName.trim().lowercase()]
            ?: false
        if (!hasWeights) {
            val table = staticRuleLookupCache[sectionName]
                ?: staticRuleLookupCache[sectionName.trim().lowercase()]
                ?: staticRuleLookupCache[currentCasmSections.firstOrNull()?.name ?: ""]
            if (table != null) {
                return table[(ch * 12 + root) * 36 + chordId]
            }
            if (currentCasmSections.isEmpty()) {
                return createDefaultRule(ch, sectionName)
            }
        }

        val casmSection = findCasmSection(sectionName)
        if (casmSection != null) {
            return computeActiveRuleUncached(casmSection, ch, root, chordId)
        }
        return createDefaultRule(ch, sectionName)
    }

    fun createDefaultRule(channel: Int, sectionName: String = "Main A"): CasmChannel {
        val ch = channel.coerceIn(0, 15)
        val isIntroOrEnding = sectionName.startsWith("Intro", ignoreCase = true) ||
            sectionName.startsWith("Ending", ignoreCase = true)
        return defaultRuleCache[ch][if (isIntroOrEnding) 1 else 0]
    }

    /**
     * Templates Automáticos de CASM/Ctab por Canal (Padrão Yamaha SFF1 / One Man Band 10/11):
     * - Em estilos .sty carregados/importados, resolveActiveRule() usa 100% os valores originais
     *   de noteLowLimit, noteHighLimit e highKey lidos do bloco Ctab/Ctb2 do arquivo .sty.
     * - Como fallback quando um canal não possui bloco Ctab explícito, usa os limites padrão
     *   compatíveis com highKey = 7 (G) / 6 (F#) para evitar salto de oitava ao tocar G#, A, Bb e B.
     */
    private fun createDefaultRuleInternal(ch: Int, isIntroOrEnding: Boolean): CasmChannel {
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
                noteHighLimit = 76, // E5 (evita salto brusco de oitava em Dm/D quando G4->A4=69)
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
        // Usa a nota mais grave apenas quando Fingered On-Bass ou BassToLowest estiver explicitamente ativo;
        // caso contrário usa sempre currentChord.rootKey para que o contrabaixo mude de acorde mesmo em inversões na mesma região!
        val useSlashBass = com.example.MidiState.chordFingeringMode == com.example.domain.models.ChordFingeringMode.FINGERED_ON_BASS ||
            (com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.KORG_PA && com.example.MidiState.korgBassToLowest) ||
            (com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.KETRON_SD && com.example.MidiState.ketronBassToLowest) ||
            (com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.ROLAND_G8 && com.example.MidiState.rolandBassInversionEnabled)
        val slashBassKey = when {
            useSlashBass && currentBassNote in 0..127 -> (currentBassNote % 12 + 12) % 12
            else -> currentChord.bassKey
        }
        val effectiveDestChord = if (effectiveRule.isBassOn || effectiveRule.destChannel == 10) {
            currentChord.copy(bassKey = slashBassKey)
        } else {
            currentChord.copy(bassKey = currentChord.rootKey)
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
