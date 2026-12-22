package com.example.domain.arranger

import com.example.ArrangerEngineType
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.domain.casm.CasmPlaybackEngine
import com.example.domain.chord.ChordAnalyzer
import com.example.domain.chord.NativeSff1Rule
import com.example.domain.midi.GlobalMidiRouter
import com.example.domain.midi.MidiSafetyManager
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.Chord
import com.example.domain.models.ChordFingeringMode
import com.example.domain.models.ChordType
import com.example.domain.models.VoiceEngine
import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.SampleBuffer
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.domain.soundfont.model.StereoChannel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SustainRoutingAndKorgAuditTest {

    private var savedEngine = SoundOutputEngine.YAMAHA_HARDWARE
    private var savedArrangerEngine = ArrangerEngineType.YAMAHA
    private var savedLocalOff = false
    private var savedKorgBassToLowest = false
    private var savedKorgOctaveBass = false
    private var savedKorgCloseVoicing = true
    private var savedKorgWrapEnabled = true
    private var savedKorgWrapKey = 7

    @Before
    fun setUp() {
        savedEngine = MidiState.soundOutputEngine
        savedArrangerEngine = MidiState.activeArrangerEngine
        savedLocalOff = MidiRhythmState.isLocalControlOff
        savedKorgBassToLowest = MidiState.korgBassToLowest
        savedKorgOctaveBass = MidiState.korgOctaveBassEnabled
        savedKorgCloseVoicing = MidiState.korgCloseVoicingEnabled
        savedKorgWrapEnabled = MidiState.korgWrapAroundEnabled
        savedKorgWrapKey = MidiState.korgWrapAroundKey

        MidiState.soundFontSynth.initialize(44100, 256)
        MidiState.soundFontSynth.panic()
        MidiState.safetyManager.reset()
        for (ch in 0..15) {
            MidiState.soundFontSynth.setChannelVoice(ch, null)
            VoiceEngine.channels[ch].isSoundFontMode = false
            VoiceEngine.channels[ch].soundFontVoice = null
            VoiceEngine.channels[ch].isEnabled = true
        }
        MidiRhythmState.tracks.forEach {
            it.soundFontVoice = null
            it.ccEvents = emptyList()
        }
        MidiRhythmState.isLocalControlOff = false
        GlobalMidiRouter.enableLiveMidiEcho = false
        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
    }

    @After
    fun tearDown() {
        MidiState.soundFontSynth.panic()
        MidiState.soundFontRepository.defaultPreset = null
        MidiState.safetyManager.reset()
        for (ch in 0..15) {
            MidiState.soundFontSynth.setChannelVoice(ch, null)
            VoiceEngine.channels[ch].isSoundFontMode = false
            VoiceEngine.channels[ch].soundFontVoice = null
        }
        MidiRhythmState.tracks.forEach {
            it.soundFontVoice = null
            it.ccEvents = emptyList()
        }
        MidiRhythmState.isRecording = false
        MidiRhythmState.isLocalControlOff = savedLocalOff
        GlobalMidiRouter.enableLiveMidiEcho = false
        GlobalMidiRouter.overrideRightHandChannel = null
        MidiState.soundOutputEngine = savedEngine
        MidiState.activeArrangerEngine = savedArrangerEngine
        MidiState.korgBassToLowest = savedKorgBassToLowest
        MidiState.korgOctaveBassEnabled = savedKorgOctaveBass
        MidiState.korgCloseVoicingEnabled = savedKorgCloseVoicing
        MidiState.korgWrapAroundEnabled = savedKorgWrapEnabled
        MidiState.korgWrapAroundKey = savedKorgWrapKey
    }

    // =========================================================================
    // BUG 1: Sustain excessivo no modo Yamaha + limpeza de CC#64 / CC#66
    // =========================================================================

    @Test
    fun testPanicMidi_ResetsSustainAndSostenutoOnAll16Channels() {
        val sentCCs = mutableListOf<Triple<Int, Int, Int>>()
        val safety = MidiSafetyManager(
            sendNoteOff = { _, _, _, _ -> },
            sendControlChange = { ch, cc, v, _ -> sentCCs.add(Triple(ch, cc, v)) }
        )

        safety.onNoteOn(0, 60, 100)
        safety.panicMidi()

        for (ch in 0..15) {
            assertTrue("Canal $ch deve receber CC#64=0 no panic", sentCCs.contains(Triple(ch, 64, 0)))
            assertTrue("Canal $ch deve receber CC#66=0 no panic", sentCCs.contains(Triple(ch, 66, 0)))
        }
        assertTrue("Canal ativo 0 deve receber CC#123=0", sentCCs.contains(Triple(0, 123, 0)))
    }

    @Test
    fun testYamahaHardwareLocalOn_NeverEchoesSustainOrNotesBackToLiveChannels() {
        GlobalMidiRouter.start()
        val drumSf = SoundFontVoice("drums.sf2#128#0", "Kit", "Drums", "drums.sf2", SoundFontType.SF2, 128, 0)
        VoiceEngine.channels[0].isSoundFontMode = true
        VoiceEngine.channels[0].soundFontVoice = drumSf

        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
        MidiRhythmState.isLocalControlOff = false
        GlobalMidiRouter.enableLiveMidiEcho = false
        MidiState.isArrangerMode = true
        MidiState.currentTab = "arranger"

        // Simula CC#64 e NoteOn vindos do teclado físico no canal 0 com Local ON em modo Yamaha Hardware
        MidiState.midiListeners.forEach { it(0xB0, 64, 127) }
        MidiState.midiListeners.forEach { it(0x90, 64, 100) }

        assertFalse(
            "Nota física com Local ON em YAMAHA_HARDWARE nunca deve ser reenviada ao hardware no canal 0",
            MidiState.safetyManager.isNoteActive(0, 64)
        )
        assertEquals(
            "Synth SoundFont interno deve ficar 100% mudo em YAMAHA_HARDWARE",
            0,
            MidiState.soundFontSynth.getStatistics().activeVoices
        )
    }

    @Test
    fun testStyleRecording_BlocksSostenutoAndReleaseCCs() {
        val drumTrack = MidiRhythmState.tracks.first { it.channel == 9 }
        drumTrack.ccEvents = emptyList()
        MidiRhythmState.selectedTrackIndex = MidiRhythmState.tracks.indexOf(drumTrack)
        MidiRhythmState.isRecording = true

        val nowNs = System.nanoTime()
        MidiRhythmState.processIncomingMidi(0xB0, 66, 127, nowNs)
        MidiRhythmState.processIncomingMidi(0xB0, 72, 120, nowNs)
        MidiRhythmState.processIncomingMidi(0xB0, 1, 50, nowNs) // Modulation permitida

        assertFalse("CC#66 não deve ser gravado em loop de estilo", drumTrack.ccEvents.any { it.cc == 66 })
        assertFalse("CC#72 não deve ser gravado em loop de estilo", drumTrack.ccEvents.any { it.cc == 72 })
        assertTrue("CC#1 (Modulation) deve continuar gravando normalmente", drumTrack.ccEvents.any { it.cc == 1 && it.value == 50 })
    }

    // =========================================================================
    // BUG 2: Isolamento estrito entre YAMAHA_HARDWARE, HYBRID_BOTH e SOUNDFONT_INTERNAL
    // =========================================================================

    @Test
    fun testStrictThreeModeAudioIsolation_DrumsSf2AndBassYamaha() {
        // Configura um preset de áudio real no SoundFontRepository (inclusive como defaultPreset)
        // para garantir que canais SEM SoundFont atribuído (ex: Bass CH 10) NUNCA vazem via defaultPreset!
        val pcm = FloatArray(4096) { 0.35f }
        val sample = SampleBuffer(1, "TestWave", pcm, 44100, 60, stereoChannel = StereoChannel.MONO)
        val zone = InstrumentZone(0, 127, 0, 127, sampleBuffer = sample)
        val preset = SoundFontPreset(0, 0, "TestPreset", zones = listOf(zone))
        MidiState.soundFontRepository.defaultPreset = preset

        val sfDrum1 = SoundFontVoice("kit1.sf2#128#0", "DrumKit1", "Drums", "kit1.sf2", SoundFontType.SF2, 128, 0)
        val sfDrum2 = SoundFontVoice("kit2.sf2#128#0", "DrumKit2", "Drums", "kit2.sf2", SoundFontType.SF2, 128, 0)

        MidiRhythmState.tracks.first { it.channel == 9 }.soundFontVoice = sfDrum1
        MidiRhythmState.tracks.first { it.channel == 10 }.soundFontVoice = sfDrum2
        MidiRhythmState.tracks.first { it.channel == 11 }.soundFontVoice = null

        // 1) MODO YAMAHA_HARDWARE: CH 8, 9 e 10 vão para hardware; 0 vozes internas SF2
        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
        MidiState.soundFontSynth.panic()
        MidiState.safetyManager.reset()

        MidiDispatcher.sendNoteOn(8, 36, 100)
        MidiDispatcher.sendNoteOn(9, 38, 100)
        MidiDispatcher.sendNoteOn(10, 40, 100)

        assertTrue("YAMAHA_HARDWARE: CH 8 deve ir ao hardware", MidiState.safetyManager.isNoteActive(8, 36))
        assertTrue("YAMAHA_HARDWARE: CH 9 deve ir ao hardware", MidiState.safetyManager.isNoteActive(9, 38))
        assertTrue("YAMAHA_HARDWARE: CH 10 deve ir ao hardware", MidiState.safetyManager.isNoteActive(10, 40))
        assertEquals("YAMAHA_HARDWARE: 0 vozes no synth interno", 0, MidiState.soundFontSynth.getStatistics().activeVoices)

        // 2) MODO HYBRID_BOTH: CH 8 e 9 (com SF2) -> APENAS SF2 (0 hardware!); CH 10 (sem SF2) -> APENAS hardware (0 SF2!)
        MidiState.soundOutputEngine = SoundOutputEngine.HYBRID_BOTH
        MidiState.soundFontSynth.panic()
        MidiState.safetyManager.reset()

        MidiDispatcher.sendNoteOn(8, 36, 100)
        MidiDispatcher.sendNoteOn(9, 38, 100)
        MidiDispatcher.sendNoteOn(10, 40, 100)

        assertFalse("HYBRID_BOTH: CH 8 (SF2) NÃO pode vazar para o hardware PSR-S750", MidiState.safetyManager.isNoteActive(8, 36))
        assertFalse("HYBRID_BOTH: CH 9 (SF2) NÃO pode vazar para o hardware PSR-S750", MidiState.safetyManager.isNoteActive(9, 38))
        assertTrue("HYBRID_BOTH: CH 10 (sem SF2) deve tocar no hardware PSR-S750", MidiState.safetyManager.isNoteActive(10, 40))
        assertTrue("HYBRID_BOTH: CH 8 deve tocar no synth SF2 interno", MidiState.soundFontSynth.hasActiveVoiceOnChannel(8))
        assertTrue("HYBRID_BOTH: CH 9 deve tocar no synth SF2 interno", MidiState.soundFontSynth.hasActiveVoiceOnChannel(9))
        assertFalse("HYBRID_BOTH: CH 10 (sem SF2) NÃO pode tocar no synth SF2 interno", MidiState.soundFontSynth.hasActiveVoiceOnChannel(10))

        // 3) MODO SOUNDFONT_INTERNAL: ZERO saída para hardware em TODOS os canais;
        //    CH 8 e 9 tocam SF2; CH 10 (sem SF2) fica 100% MUDO em ambos os motores!
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        MidiState.soundFontSynth.panic()
        MidiState.safetyManager.reset()

        MidiDispatcher.sendNoteOn(8, 36, 100)
        MidiDispatcher.sendNoteOn(9, 38, 100)
        MidiDispatcher.sendNoteOn(10, 40, 100)

        assertEquals("SOUNDFONT_INTERNAL: ZERO notas ativas no hardware PSR-S750", 0, MidiState.safetyManager.getActiveNotesCount())
        assertTrue("SOUNDFONT_INTERNAL: CH 8 (com SF2) deve tocar no synth SF2", MidiState.soundFontSynth.hasActiveVoiceOnChannel(8))
        assertTrue("SOUNDFONT_INTERNAL: CH 9 (com SF2) deve tocar no synth SF2", MidiState.soundFontSynth.hasActiveVoiceOnChannel(9))
        assertFalse(
            "SOUNDFONT_INTERNAL: CH 10 (sem SF2) deve ficar 100% silenciado no synth interno",
            MidiState.soundFontSynth.hasActiveVoiceOnChannel(10)
        )
    }

    // =========================================================================
    // BUG 3: Motor Korg Pa — Bass Inversion (BassToLowest), Sub-Octave e C/D -> Dm
    // =========================================================================

    @Test
    fun testKorgBassToLowest_WorksInFullFingeredAndPreservesDefaultOffBehavior() {
        val analyzer = ChordAnalyzer()
        MidiState.activeArrangerEngine = ArrangerEngineType.KORG_PA

        // Com korgBassToLowest = false (padrão), inversão D/F# mantém baixo na tônica D (2)
        MidiState.korgBassToLowest = false
        val dDefault = analyzer.detectChord(listOf(42, 45, 50), ChordFingeringMode.FULL_FINGERED)
        assertNotNull(dDefault)
        assertEquals(2, dDefault!!.rootKey)
        assertEquals(2, dDefault.bassKey)

        // Com korgBassToLowest = true, FULL_FINGERED detecta slash bass real!
        MidiState.korgBassToLowest = true
        val cOverE = analyzer.detectChord(listOf(40, 43, 48), ChordFingeringMode.FULL_FINGERED) // E2, G2, C3 -> C/E
        assertNotNull(cOverE)
        assertEquals(0, cOverE!!.rootKey)
        assertEquals(ChordType.Major, cOverE.type)
        assertEquals("C/E deve ter baixo em E (4)", 4, cOverE.bassKey)

        val dmOverF = analyzer.detectChord(listOf(41, 45, 50), ChordFingeringMode.FULL_FINGERED) // F2, A2, D3 -> Dm/F
        assertNotNull(dmOverF)
        assertEquals(2, dmOverF!!.rootKey)
        assertEquals(ChordType.Minor, dmOverF.type)
        assertEquals("Dm/F deve ter baixo em F (5)", 5, dmOverF.bassKey)

        // Verifica transposição da fundamental do Baixo Korg para o baixo invertido (E e F)
        val casmEngine = CasmPlaybackEngine(ArrangerCoreState())
        val bassRule = casmEngine.createDefaultRule(10)
        val rule = NativeSff1Rule()
        val srcC = Chord(0, ChordType.Major7, 0)

        val bassOutCE = rule.transpose(36, srcC, cOverE, bassRule)
        assertEquals("Baixo Korg em C/E deve soar nota E (pitch class 4)", 4, bassOutCE % 12)

        val bassOutDmF = rule.transpose(36, srcC, dmOverF, bassRule)
        assertEquals("Baixo Korg em Dm/F deve soar nota F (pitch class 5)", 5, bassOutDmF % 12)
    }

    @Test
    fun testKorgEngine_SmoothTransitions_C_D_Dm_AndContinuousSubOctaveBass() {
        MidiState.activeArrangerEngine = ArrangerEngineType.KORG_PA
        MidiState.korgWrapAroundEnabled = true
        MidiState.korgWrapAroundKey = 7 // G
        MidiState.korgBassToLowest = false
        MidiState.korgCloseVoicingEnabled = true

        val casmEngine = CasmPlaybackEngine(ArrangerCoreState())
        val bassRule = casmEngine.createDefaultRule(10)
        val chord1Rule = casmEngine.createDefaultRule(11)
        val rule = NativeSff1Rule()
        val srcC = Chord(0, ChordType.Major7, 0)

        val chordC = Chord(0, ChordType.Major, 0)
        val chordD = Chord(2, ChordType.Major, 2)
        val chordDm = Chord(2, ChordType.Minor, 2)

        // 1. Chord1 (C4=60, E4=64, G4=67) em C -> D -> Dm sem salto brusco de -12 em A4(69)!
        val c1InC = listOf(60, 64, 67).map { rule.transpose(it, srcC, chordC, chord1Rule) }
        val c1InD = listOf(60, 64, 67).map { rule.transpose(it, srcC, chordD, chord1Rule) }
        val c1InDm = listOf(60, 64, 67).map { rule.transpose(it, srcC, chordDm, chord1Rule) }

        assertEquals(listOf(60, 64, 67), c1InC)
        assertEquals("D Maior deve ter F#4 (66) e A4 (69) sem salto para A3", listOf(62, 66, 69), c1InD)
        assertEquals("Dm deve soar distinta de D Maior com F4 (65) e A4 (69) sem salto para A3", listOf(62, 65, 69), c1InDm)

        // 2. Baixo normal (korgOctaveBassEnabled = false): C -> Dm -> E suave e 3ª menor distinta
        MidiState.korgOctaveBassEnabled = false
        val bassC = listOf(36, 40, 43).map { rule.transpose(it, srcC, chordC, bassRule) }
        val bassD = listOf(36, 40, 43).map { rule.transpose(it, srcC, chordD, bassRule) }
        val bassDm = listOf(36, 40, 43).map { rule.transpose(it, srcC, chordDm, bassRule) }
        assertEquals(listOf(36, 40, 43), bassC)
        assertEquals(listOf(38, 42, 45), bassD)
        assertEquals("Dm no baixo deve ter 3ª menor F2 (41)", listOf(38, 41, 45), bassDm)

        // 3. Korg Sub-Octave Bass (korgOctaveBassEnabled = true): escala contínua C1(24)..B1(35)
        //    em todos os 12 tons, sem saltos bruscos e sem 5ª invertida abaixo da tônica!
        MidiState.korgOctaveBassEnabled = true
        for (rootPc in 0..11) {
            val targetChord = Chord(rootPc, ChordType.Minor, rootPc)
            val rootOut = rule.transpose(36, srcC, targetChord, bassRule)
            val thirdOut = rule.transpose(40, srcC, targetChord, bassRule)
            val fifthOut = rule.transpose(43, srcC, targetChord, bassRule)

            assertEquals("Tom $rootPc deve estar na escala grave contínua C1..B1", 24 + rootPc, rootOut)
            assertEquals("3ª menor do tom $rootPc deve ficar +3 semitons acima da tônica", rootOut + 3, thirdOut)
            assertEquals("5ª justa do tom $rootPc nunca pode cair abaixo da tônica", rootOut + 7, fifthOut)
        }
    }
}
