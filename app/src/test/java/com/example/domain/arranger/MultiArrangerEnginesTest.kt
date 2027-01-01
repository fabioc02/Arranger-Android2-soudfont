package com.example.domain.arranger

import com.example.ArrangerEngineType
import com.example.KorgNttMode
import com.example.MidiState
import com.example.domain.casm.CasmPlaybackEngine
import com.example.domain.chord.NativeSff1Rule
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Auditoria diferencial dos 4 motores de arranjo:
 * - Motor 1: Yamaha SFF1 / SFF2 (intacto)
 * - Motor 2: Korg Pa-Series (Close Voicing bijetivo, NTT Modes, CV1..CV6, Wrap-Around, Sub-Octave, BassToLowest)
 * - Motor 3: Ketron SD / Audya (Riff Mode vs Warm Chord Mode, Aeolian b6, F break-point, BassToLowest)
 * - Motor 4: Roland G8 / EV / STL (Adaptive C4-Centered Voicing vs Parallel STL, F# break-point, Bass Inversion)
 */
class MultiArrangerEnginesTest {

    private var savedEngine = ArrangerEngineType.YAMAHA
    private var savedKorgNttMode = KorgNttMode.AUTO_PARALLEL
    private var savedKorgNttTables = true
    private var savedKorgCloseVoicing = true
    private var savedKorgBassToLowest = false
    private var savedKorgWrapEnabled = true
    private var savedKorgWrapKey = 7
    private var savedKorgFullCv6 = true
    private var savedKorgOctaveBass = false
    private var savedKetronRiff = true
    private var savedKetronBassToLowest = false
    private var savedRolandClose = true
    private var savedRolandBassInv = false

    private val casmEngine = CasmPlaybackEngine(ArrangerCoreState())
    private val rule = NativeSff1Rule()
    private val srcCMaj7 = Chord(0, ChordType.Major7, 0)

    @Before
    fun setUp() {
        savedEngine = MidiState.activeArrangerEngine
        savedKorgNttMode = MidiState.korgNttMode
        savedKorgNttTables = MidiState.korgNttTablesEnabled
        savedKorgCloseVoicing = MidiState.korgCloseVoicingEnabled
        savedKorgBassToLowest = MidiState.korgBassToLowest
        savedKorgWrapEnabled = MidiState.korgWrapAroundEnabled
        savedKorgWrapKey = MidiState.korgWrapAroundKey
        savedKorgFullCv6 = MidiState.korgFullCv6Enabled
        savedKorgOctaveBass = MidiState.korgOctaveBassEnabled
        savedKetronRiff = MidiState.ketronRiffModeEnabled
        savedKetronBassToLowest = MidiState.ketronBassToLowest
        savedRolandClose = MidiState.rolandCloseVoicingEnabled
        savedRolandBassInv = MidiState.rolandBassInversionEnabled

        MidiState.korgNttMode = KorgNttMode.AUTO_PARALLEL
        MidiState.korgNttTablesEnabled = true
        MidiState.korgCloseVoicingEnabled = true
        MidiState.korgBassToLowest = false
        MidiState.korgWrapAroundEnabled = true
        MidiState.korgWrapAroundKey = 7
        MidiState.korgFullCv6Enabled = true
        MidiState.korgOctaveBassEnabled = false
        MidiState.ketronRiffModeEnabled = true
        MidiState.ketronBassToLowest = false
        MidiState.rolandCloseVoicingEnabled = true
        MidiState.rolandBassInversionEnabled = false
    }

    @After
    fun tearDown() {
        MidiState.activeArrangerEngine = savedEngine
        MidiState.korgNttMode = savedKorgNttMode
        MidiState.korgNttTablesEnabled = savedKorgNttTables
        MidiState.korgCloseVoicingEnabled = savedKorgCloseVoicing
        MidiState.korgBassToLowest = savedKorgBassToLowest
        MidiState.korgWrapAroundEnabled = savedKorgWrapEnabled
        MidiState.korgWrapAroundKey = savedKorgWrapKey
        MidiState.korgFullCv6Enabled = savedKorgFullCv6
        MidiState.korgOctaveBassEnabled = savedKorgOctaveBass
        MidiState.ketronRiffModeEnabled = savedKetronRiff
        MidiState.ketronBassToLowest = savedKetronBassToLowest
        MidiState.rolandCloseVoicingEnabled = savedRolandClose
        MidiState.rolandBassInversionEnabled = savedRolandBassInv
    }

    private fun transposeTriad(notes: List<Int>, targetChord: Chord, channel: Int = 11): List<Int> {
        val casm = casmEngine.createDefaultRule(channel)
        return notes.map { rule.transpose(it, srcCMaj7, targetChord, casm) }
    }

    @Test
    fun allFourEngines_ProduceMutuallyDistinctVoicings_OnFAndG7() {
        val srcTriad = listOf(60, 64, 67) // C4, E4, G4
        val chordF = Chord(5, ChordType.Major, 5)
        val chordG7 = Chord(7, ChordType.Dominant7, 7)

        // 1. Yamaha SFF1/SFF2 (RootTrans paralelo)
        MidiState.activeArrangerEngine = ArrangerEngineType.YAMAHA
        val yamahaF = transposeTriad(srcTriad, chordF)
        val yamahaG7 = transposeTriad(srcTriad, chordG7)

        // 2. Korg Pa (Close Voicing bijetivo na janela gravada [60..71])
        MidiState.activeArrangerEngine = ArrangerEngineType.KORG_PA
        MidiState.korgCloseVoicingEnabled = true
        MidiState.korgNttMode = KorgNttMode.AUTO_PARALLEL
        val korgF = transposeTriad(srcTriad, chordF)
        val korgG7 = transposeTriad(srcTriad, chordG7)

        // 3. Ketron SD (Modo Chord quente [53..64])
        MidiState.activeArrangerEngine = ArrangerEngineType.KETRON_SD
        MidiState.ketronRiffModeEnabled = false
        val ketronChordF = transposeTriad(srcTriad, chordF)
        val ketronChordG7 = transposeTriad(srcTriad, chordG7)

        // 4. Roland G8 (Adaptive Close Voicing centrado em C4 [57..68])
        MidiState.activeArrangerEngine = ArrangerEngineType.ROLAND_G8
        MidiState.rolandCloseVoicingEnabled = true
        val rolandF = transposeTriad(srcTriad, chordF)
        val rolandG7 = transposeTriad(srcTriad, chordG7)

        assertEquals("Yamaha C->F paralelo", listOf(65, 69, 72), yamahaF)
        assertEquals("Korg C->F Close Voicing mantém C4(60)!", listOf(60, 65, 69), korgF)
        assertEquals("Ketron Chord C->F voicing quente F3-A3-C4", listOf(53, 57, 60), ketronChordF)
        assertEquals("Roland Adaptive C->F centrado em C4 (A3-C4-F4)", listOf(57, 60, 65), rolandF)

        val uniqueF = setOf(yamahaF, korgF, ketronChordF, rolandF)
        assertEquals("Todos os 4 motores devem produzir voicings distintos em F Maior", 4, uniqueF.size)

        val uniqueG7 = setOf(yamahaG7, korgG7, ketronChordG7, rolandG7)
        assertEquals("Todos os 4 motores devem produzir voicings distintos em G7", 4, uniqueG7.size)
    }

    @Test
    fun yamahaEngine_Remains100PercentIntact() {
        MidiState.activeArrangerEngine = ArrangerEngineType.YAMAHA
        val srcTriad = listOf(60, 64, 67)
        val chordAm = Chord(9, ChordType.Minor, 9)
        val chordC = Chord(0, ChordType.Major, 0)

        // HighKey padrão=7 (G): A(9) > 7 desce oitava -> A3(57), C4(60), E4(64)
        assertEquals(listOf(57, 60, 64), transposeTriad(srcTriad, chordAm))

        // Regra da 4ª nota Yamaha Bass NTT=3: B2(47, relPc=11) em tríade vira Fundamental C2(36) ou 5ª conforme regra
        val bassCasm = casmEngine.createDefaultRule(10)
        val yamahaBass7thOnTriad = rule.transpose(47, srcCMaj7, chordC, bassCasm)
        assertTrue("Yamaha Bass deve respeitar regra clássica SFF1 em tríade", yamahaBass7thOnTriad % 12 in setOf(0, 7))
    }

    @Test
    fun korgEngine_AllModesAndRules_AreAudiblyDistinctAndAuthentic() {
        MidiState.activeArrangerEngine = ArrangerEngineType.KORG_PA
        val srcTriad = listOf(60, 64, 67)
        val srcTetrad = listOf(60, 64, 67, 71)
        val chordF = Chord(5, ChordType.Major, 5)
        val chordAm = Chord(9, ChordType.Minor, 9)
        val chordCMaj7 = Chord(0, ChordType.Major7, 0)
        val chordC = Chord(0, ChordType.Major, 0)

        // 1. Close Voicing em Am mantém C4(60) e E4(64) sem saltar para A3!
        MidiState.korgNttMode = KorgNttMode.AUTO_PARALLEL
        MidiState.korgCloseVoicingEnabled = true
        assertEquals("Korg Close Voicing em Am segura C4 e E4", listOf(60, 64, 69), transposeTriad(srcTriad, chordAm))

        // 2. RIFF_FORCE desliga Close Voicing e força transposição paralela
        MidiState.korgNttMode = KorgNttMode.RIFF_FORCE
        assertEquals("Korg RIFF_FORCE faz paralelo em F", listOf(65, 69, 72), transposeTriad(srcTriad, chordF))

        // 3. FIXED_CLOSE força Close Voicing até na track Phrase 1 (ch 14) mesmo com closeVoicingEnabled=false
        MidiState.korgCloseVoicingEnabled = false
        MidiState.korgNttMode = KorgNttMode.FIXED_CLOSE
        assertEquals("Korg FIXED_CLOSE aplica Close Voicing em Phrase 1", listOf(60, 65, 69), transposeTriad(srcTriad, chordF, channel = 14))

        // 4. CHORD_ROOT_FIFTH produz voicing aberto apenas de Tônica e 5ª (sem 3ª!)
        MidiState.korgCloseVoicingEnabled = true
        MidiState.korgNttMode = KorgNttMode.CHORD_ROOT_FIFTH
        val openF = transposeTriad(srcTriad, chordF)
        assertTrue(
            "Korg Root-5th em F só deve conter F(5) e C(0), nunca A(9): $openF",
            openF.all { (it % 12) == 5 || (it % 12) == 0 }
        )

        // 5. CV1..CV6 ON preserva Maj7 (B4=71); CV1..CV3 OFF simplifica para tríade pura (C5=72)
        MidiState.korgNttMode = KorgNttMode.AUTO_PARALLEL
        MidiState.korgCloseVoicingEnabled = true
        MidiState.korgFullCv6Enabled = true
        val cv6Maj7 = transposeTriad(srcTetrad, chordCMaj7)
        MidiState.korgFullCv6Enabled = false
        val cv3Maj7 = transposeTriad(srcTetrad, chordCMaj7)
        assertEquals("CV1..CV6 ON preserva 7ª maior B4(71)", 71, cv6Maj7[3])
        assertEquals("CV1..CV3 OFF reduz Maj7 para tríade pura C5(72)", 72, cv3Maj7[3])
        assertNotEquals("CV1..CV6 ON e OFF devem soar distintos em Cmaj7", cv6Maj7, cv3Maj7)

        // 6. Korg Wrap-Around Point (E=4 vs G=7) altera a oitava do contrabaixo em F(5)
        val bassCasm = casmEngine.createDefaultRule(10)
        MidiState.korgOctaveBassEnabled = false
        MidiState.korgWrapAroundEnabled = true
        MidiState.korgWrapAroundKey = 7 // G -> F(5) <= 7 sobe para F2(41)
        val bassFWrapG = rule.transpose(36, srcCMaj7, chordF, bassCasm)
        MidiState.korgWrapAroundKey = 4 // E -> F(5) > 4 dobra oitava para F1(29)
        val bassFWrapE = rule.transpose(36, srcCMaj7, chordF, bassCasm)
        assertEquals("Wrap G mantém baixo F em F2(41)", 41, bassFWrapG)
        assertEquals("Wrap E dobra baixo F para F1(29)", 29, bassFWrapE)

        // 7. Korg Bass 7ª maior (B2=47) em tríade C resolve para Oitava C3(48) (não 5ª G2!)
        val korgBass7thOnTriad = rule.transpose(47, srcCMaj7, chordC, bassCasm)
        assertEquals("Korg Bass resolve 7ª maior em tríade para oitava C3(48)", 48, korgBass7thOnTriad)
    }

    @Test
    fun ketronEngine_RiffModeVsChordMode_NotInvertedAndDistinct() {
        MidiState.activeArrangerEngine = ArrangerEngineType.KETRON_SD
        val srcTriad = listOf(60, 64, 67)
        val chordF = Chord(5, ChordType.Major, 5)
        val chordG = Chord(7, ChordType.Major, 7)
        val chordAm = Chord(9, ChordType.Minor, 9)

        // 1. Modo RIFF (ketronRiffModeEnabled = true): paralelo melódico + break-point F(5)
        MidiState.ketronRiffModeEnabled = true
        val riffF = transposeTriad(srcTriad, chordF)
        val riffG = transposeTriad(srcTriad, chordG)
        assertEquals("Ketron Riff F(5 <= 5) sobe paralelo", listOf(65, 69, 72), riffF)
        assertEquals("Ketron Riff G(7 > 5) desce pelo break-point F", listOf(55, 59, 62), riffG)

        // Passing tone 6ª maior (A4=69, relPc=9) em acorde menor (Am) vira b6 Eólio (F4=65 -> F3=53 com break F)
        val chord1Casm = casmEngine.createDefaultRule(11)
        val riffMinor6th = rule.transpose(69, srcCMaj7, chordAm, chord1Casm)
        assertEquals("Ketron Riff em menor adapta 6ª para b6 Eólio (F = pc 5)", 5, riffMinor6th % 12)

        // 2. Modo CHORD (ketronRiffModeEnabled = false): voicing quente fechado em Chord 1..5
        MidiState.ketronRiffModeEnabled = false
        val chordModeF = transposeTriad(srcTriad, chordF)
        assertEquals("Ketron Chord Mode C->F usa voicing fechado quente", listOf(53, 57, 60), chordModeF)
        assertNotEquals("Ketron Riff Mode e Chord Mode NÃO podem soar iguais!", riffF, chordModeF)

        // 3. Ketron BassToLowest com acorde invertido C/E
        val bassCasm = casmEngine.createDefaultRule(10)
        val chordCOverE = Chord(0, ChordType.Major, 4)
        MidiState.ketronBassToLowest = false
        val bassRootC = rule.transpose(36, srcCMaj7, chordCOverE, bassCasm)
        MidiState.ketronBassToLowest = true
        val bassSlashE = rule.transpose(36, srcCMaj7, chordCOverE, bassCasm)
        assertEquals("Ketron BassToLowest OFF toca fundamental C(0)", 0, bassRootC % 12)
        assertEquals("Ketron BassToLowest ON toca baixo invertido E(4)", 4, bassSlashE % 12)
    }

    @Test
    fun rolandEngine_AdaptiveVoicingVsParallelSTL_AndBassInversion() {
        MidiState.activeArrangerEngine = ArrangerEngineType.ROLAND_G8
        val srcTriad = listOf(60, 64, 67)
        val chordD = Chord(2, ChordType.Major, 2)
        val chordF = Chord(5, ChordType.Major, 5)
        val chordG = Chord(7, ChordType.Major, 7)

        // 1. Roland Adaptive Close Voicing ON: janela fixa [57 (A3) .. 68 (Ab4)]
        MidiState.rolandCloseVoicingEnabled = true
        assertEquals("Roland Adaptive C->D = A3-D4-F#4", listOf(57, 62, 66), transposeTriad(srcTriad, chordD))
        assertEquals("Roland Adaptive C->F = A3-C4-F4", listOf(57, 60, 65), transposeTriad(srcTriad, chordF))

        // 2. Roland Adaptive OFF: Parallel STL com break-point F#(6)
        MidiState.rolandCloseVoicingEnabled = false
        val parallelF = transposeTriad(srcTriad, chordF)
        val parallelG = transposeTriad(srcTriad, chordG)
        assertEquals("Roland Parallel F(5 <= 6) paralelo", listOf(65, 69, 72), parallelF)
        assertEquals("Roland Parallel G(7 > 6) dobra -12 pelo break F#", listOf(55, 59, 62), parallelG)

        // 3. Roland Bass Inversion (C/E)
        val bassCasm = casmEngine.createDefaultRule(10)
        val chordCOverE = Chord(0, ChordType.Major, 4)
        MidiState.rolandBassInversionEnabled = false
        val bassRootC = rule.transpose(36, srcCMaj7, chordCOverE, bassCasm)
        MidiState.rolandBassInversionEnabled = true
        val bassSlashE = rule.transpose(36, srcCMaj7, chordCOverE, bassCasm)
        assertEquals("Roland Bass Inversion OFF toca fundamental C(0)", 0, bassRootC % 12)
        assertEquals("Roland Bass Inversion ON toca baixo invertido E(4)", 4, bassSlashE % 12)
    }
}
