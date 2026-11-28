package com.example

import com.example.domain.chord.ChordAnalyzer
import com.example.domain.chord.YamahaRuleFactory
import com.example.domain.models.CasmChannel
import com.example.domain.models.Chord
import com.example.domain.models.ChordFingeringMode
import com.example.domain.models.ChordType
import com.example.domain.models.NTR
import com.example.domain.models.NTT
import com.example.domain.models.StyleCasm

object ArrangerEngine {

    private val analyzer = ChordAnalyzer()

    fun detectChord(
        activeNotes: List<Int>,
        mode: ChordFingeringMode = MidiState.chordFingeringMode
    ): Chord? {
        if (activeNotes.isEmpty()) return null
        return analyzer.detectChord(activeNotes, mode)
    }

    // Transpose a note from CMaj7 (default style key) to the target chord using the SFF1 / OMB10 engine
    fun transposeNote(
        originalNote: Int,
        targetChord: Chord,
        isBass: Boolean = false,
        sectionName: String = "Main A",
        styleCasm: StyleCasm? = null,
        trackChannel: Int = 10,
        sourceChord: Chord = Chord(0, ChordType.Major7)
    ): Int {
        val casmSection = styleCasm?.findSection(sectionName)
        val actualCasm = casmSection?.findRulesForSourceChannel(trackChannel)
            ?.firstOrNull { it.isActiveForChord(targetChord.rootKey, targetChord.type.yamahaId) }
            ?: casmSection?.findChannel(trackChannel)

        val isDrum = trackChannel == 8 || trackChannel == 9 ||
            (actualCasm != null && (actualCasm.destChannel == 8 || actualCasm.destChannel == 9))
        if (isDrum) {
            return originalNote.coerceIn(0, 127)
        }

        val fallbackCasm = CasmChannel(
            sourceChannel = trackChannel,
            destChannel = trackChannel,
            ntr = if (isBass) NTR.ROOT_TRANS else NTR.ROOT_FIXED,
            ntt = if (isBass) NTT.BASS else NTT.CHORD,
            highKey = if (isBass) 3 else 11,
            noteLowLimit = if (isBass) 28 else 0,
            noteHighLimit = 127,
            isBassOn = isBass
        )

        val casmToUse = actualCasm ?: fallbackCasm
        val rule = YamahaRuleFactory.getRule(casmToUse.ntr, casmToUse.ntt, casmToUse.isBassOn, casmToUse.destChannel)
        return rule.transpose(originalNote, sourceChord, targetChord, casmToUse)
    }
}
