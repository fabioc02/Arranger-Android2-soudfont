package com.example.domain.chord

import com.example.domain.audio.NativeAudioBridge
import com.example.domain.models.CasmChannel
import com.example.domain.models.Chord
import com.example.domain.models.NTR
import com.example.domain.models.NTT

interface YamahaRule {
    fun transpose(
        note: Int,
        sourceChord: Chord,
        destinationChord: Chord,
        casm: CasmChannel
    ): Int
}

/**
 * Regra unificada Yamaha SFF1 / One Man Band 10 (via C++ YamahaArrangerEngine + fallback idêntico):
 * Aplica:
 * - Regra da 4ª Nota (AddFourthNote.sty): B (semitom 11) vira 0 (Tônica) em Melody/Bass ou 7 (Quinta)
 *   em Chord quando o acorde tocado é uma tríade de 3 notas (Maj, m, dim, aug, sus4).
 * - NTR: 0 = RootTrans, 1 = RootFixed, 2 = Guitar
 * - NTT: 0 = Bypass, 1 = Melody, 2 = Chord, 3 = Bass, 4 = Melodic Minor, 6 = Harmonic Minor, etc.
 * - BassOn (Slash Chords C/E, D/F#, G/B)
 * - HighKey (oitava abaixo quando effectiveRoot > highKey) e limites NoteLow..NoteHigh.
 */
class NativeSff1Rule(
    private val forceNtr: Int? = null,
    private val forceNtt: Int? = null,
    private val forceBassOn: Boolean? = null
) : YamahaRule {
    override fun transpose(
        note: Int,
        sourceChord: Chord,
        destinationChord: Chord,
        casm: CasmChannel
    ): Int {
        val ntrCode = forceNtr ?: when (casm.ntr) {
            NTR.ROOT_TRANS -> 0
            NTR.ROOT_FIXED -> 1
            NTR.GUITAR -> 2
            NTR.BASS -> 0
            NTR.BYPASS -> 1
            NTR.UNKNOWN -> 1
        }
        val isBassTrack = casm.isBassOn || casm.destChannel == 10
        val nttCode = forceNtt ?: when (casm.ntt) {
            NTT.BYPASS -> 0
            NTT.MELODY -> 1
            NTT.CHORD -> 2
            NTT.BASS -> 3
            NTT.MELODIC_MINOR -> 4
            NTT.HARMONIC_MINOR -> 6
            NTT.HARMONIC_MINOR_5TH -> 7
            NTT.NATURAL_MINOR -> 8
            NTT.NATURAL_MINOR_5TH -> if (isBassTrack) 3 else 9
            NTT.DORIAN -> 8
            NTT.DORIAN_5TH -> 9
            NTT.PENTATONIC -> 1
            NTT.UNKNOWN -> 2
        }
        val bassOn = forceBassOn ?: (isBassTrack || nttCode == 3)
        val highKey = if (casm.highKey in 0..11) casm.highKey else 11
        val noteLow = casm.noteLowLimit.coerceIn(0, 127)
        val noteHigh = (if (casm.noteHighLimit in 12..127) casm.noteHighLimit else 127).coerceAtLeast(noteLow)

        val freeform = destinationChord.freeformIntervals
        if (!freeform.isNullOrEmpty() && freeform.size >= 4 && nttCode == 2 && !bassOn) {
            val relPc = ((note - sourceChord.rootKey) % 12 + 12) % 12
            val degIdx = when (relPc) {
                0, 1, 2 -> 0
                3, 4, 5 -> 1
                6, 7, 8 -> 2
                else -> 3
            }
            val srcDegSemis = when (degIdx) {
                0 -> 0
                1 -> 4
                2 -> 7
                else -> 11
            }
            val targetSemis = freeform[degIdx]
            var rootDelta = (destinationChord.rootKey - sourceChord.rootKey + 12) % 12
            if ((sourceChord.rootKey + rootDelta) > highKey) {
                rootDelta -= 12
            }
            var outNote = note + rootDelta + (targetSemis - srcDegSemis)
            while (outNote < noteLow) outNote += 12
            while (outNote > noteHigh) outNote -= 12
            return outNote.coerceIn(0, 127)
        }

        val activeEngine = com.example.MidiState.activeArrangerEngine
        return when (activeEngine) {
            com.example.ArrangerEngineType.YAMAHA -> {
                NativeAudioBridge.transposeStyleNote(
                    srcMidiNote = note,
                    srcChannel = casm.sourceChannel.coerceIn(0, 15),
                    dstChannel = casm.destChannel.coerceIn(0, 15),
                    srcRoot = sourceChord.rootKey.coerceIn(0, 11),
                    srcChord = sourceChord.type.yamahaId,
                    ntr = ntrCode,
                    ntt = nttCode,
                    bassOn = bassOn,
                    highKey = highKey,
                    noteLow = noteLow,
                    noteHigh = noteHigh,
                    rtr = casm.retriggerRule.id,
                    playedRoot = destinationChord.rootKey.coerceIn(0, 11),
                    playedChord = destinationChord.type.yamahaId,
                    bassPedalRoot = destinationChord.bassKey.coerceIn(0, 11)
                )
            }
            com.example.ArrangerEngineType.KORG_PA -> {
                val effectiveWrapKey = if (com.example.MidiState.korgWrapAroundEnabled) {
                    com.example.MidiState.korgWrapAroundKey.coerceIn(0, 11)
                } else {
                    -1
                }
                val effectiveNttMode = if (com.example.MidiState.korgNttTablesEnabled) {
                    com.example.MidiState.korgNttMode.modeId
                } else {
                    -1
                }
                NativeAudioBridge.transposeMultiEngineNote(
                    engineType = activeEngine.engineId,
                    srcMidiNote = note,
                    srcChannel = casm.sourceChannel.coerceIn(0, 15),
                    dstChannel = casm.destChannel.coerceIn(0, 15),
                    srcRoot = sourceChord.rootKey.coerceIn(0, 11),
                    srcChord = sourceChord.type.yamahaId,
                    ntr = ntrCode,
                    ntt = nttCode,
                    bassOn = bassOn,
                    highKey = highKey,
                    noteLow = noteLow,
                    noteHigh = noteHigh,
                    playedRoot = destinationChord.rootKey.coerceIn(0, 11),
                    playedChord = destinationChord.type.yamahaId,
                    bassPedalRoot = destinationChord.bassKey.coerceIn(0, 11),
                    korgWrapAroundKey = effectiveWrapKey,
                    bassToLowest = com.example.MidiState.korgBassToLowest,
                    nttMode = effectiveNttMode,
                    closeVoicingEnabled = com.example.MidiState.korgCloseVoicingEnabled,
                    octaveBassEnabled = com.example.MidiState.korgOctaveBassEnabled,
                    fullCv6Enabled = com.example.MidiState.korgFullCv6Enabled
                )
            }
            com.example.ArrangerEngineType.KETRON_SD -> {
                val ketronNtt = if (com.example.MidiState.ketronRiffModeEnabled) 2 else 1
                NativeAudioBridge.transposeMultiEngineNote(
                    engineType = activeEngine.engineId,
                    srcMidiNote = note,
                    srcChannel = casm.sourceChannel.coerceIn(0, 15),
                    dstChannel = casm.destChannel.coerceIn(0, 15),
                    srcRoot = sourceChord.rootKey.coerceIn(0, 11),
                    srcChord = sourceChord.type.yamahaId,
                    ntr = ntrCode,
                    ntt = nttCode,
                    bassOn = bassOn,
                    highKey = highKey,
                    noteLow = noteLow,
                    noteHigh = noteHigh,
                    playedRoot = destinationChord.rootKey.coerceIn(0, 11),
                    playedChord = destinationChord.type.yamahaId,
                    bassPedalRoot = destinationChord.bassKey.coerceIn(0, 11),
                    korgWrapAroundKey = highKey,
                    bassToLowest = com.example.MidiState.ketronBassToLowest,
                    nttMode = ketronNtt,
                    closeVoicingEnabled = false,
                    octaveBassEnabled = false
                )
            }
            com.example.ArrangerEngineType.ROLAND_G8 -> {
                NativeAudioBridge.transposeMultiEngineNote(
                    engineType = activeEngine.engineId,
                    srcMidiNote = note,
                    srcChannel = casm.sourceChannel.coerceIn(0, 15),
                    dstChannel = casm.destChannel.coerceIn(0, 15),
                    srcRoot = sourceChord.rootKey.coerceIn(0, 11),
                    srcChord = sourceChord.type.yamahaId,
                    ntr = ntrCode,
                    ntt = nttCode,
                    bassOn = bassOn,
                    highKey = highKey,
                    noteLow = noteLow,
                    noteHigh = noteHigh,
                    playedRoot = destinationChord.rootKey.coerceIn(0, 11),
                    playedChord = destinationChord.type.yamahaId,
                    bassPedalRoot = destinationChord.bassKey.coerceIn(0, 11),
                    korgWrapAroundKey = highKey,
                    bassToLowest = com.example.MidiState.rolandBassInversionEnabled,
                    nttMode = 0,
                    closeVoicingEnabled = com.example.MidiState.rolandCloseVoicingEnabled,
                    octaveBassEnabled = false
                )
            }
        }
    }
}

class RootFixedRule : YamahaRule by NativeSff1Rule(forceNtr = 1, forceNtt = 2)
class RootTransRule : YamahaRule by NativeSff1Rule(forceNtr = 0, forceNtt = 1)
class BassRule : YamahaRule by NativeSff1Rule(forceNtr = 0, forceNtt = 3, forceBassOn = true)
class MelodyRule : YamahaRule by NativeSff1Rule(forceNtr = null, forceNtt = 1)
class GuitarRule : YamahaRule by NativeSff1Rule(forceNtr = 2, forceNtt = 2)

class BypassRule : YamahaRule {
    override fun transpose(note: Int, sourceChord: Chord, destinationChord: Chord, casm: CasmChannel): Int {
        return note.coerceIn(0, 127)
    }
}

object YamahaRuleFactory {
    private val bypassRule = BypassRule()
    private val sff1Rule = NativeSff1Rule()
    private val bassRule = BassRule()

    fun getRule(ntr: NTR, ntt: NTT, isBassOn: Boolean = false, destChannel: Int = -1): YamahaRule {
        if (ntr == NTR.BYPASS || ntt == NTT.BYPASS) return bypassRule
        if (ntt == NTT.BASS || isBassOn || destChannel == 10) return bassRule
        return sff1Rule
    }
}
