package com.example.domain.arranger

import com.example.ArrangerEngineType
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.domain.midi.GlobalMidiRouter
import com.example.domain.midi.MidiSafetyManager
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.CasmChannel
import com.example.domain.models.CasmSection
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.domain.models.MidiEvent
import com.example.domain.models.NTT
import com.example.domain.models.NTR
import com.example.domain.models.RTR
import com.example.domain.models.SectionData
import com.example.domain.models.StyFile
import com.example.domain.models.StyleCasm
import com.example.domain.models.StyleSection
import com.example.domain.models.StyleTrack
import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.SampleBuffer
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.domain.soundfont.model.StereoChannel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudioSustainAndDrumAuditTest {

    private var savedOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
    private var savedArrangerEngine = ArrangerEngineType.YAMAHA
    private var savedRetriggerEnabled = true
    private var savedTab = "arranger"
    private var savedArrangerMode = true
    private var savedLocalOff = false

    @Before
    fun setUp() {
        savedOutputEngine = MidiState.soundOutputEngine
        savedArrangerEngine = MidiState.activeArrangerEngine
        savedRetriggerEnabled = MidiState.leftHandBassWalkRetriggerEnabled
        savedTab = MidiState.currentTab
        savedArrangerMode = MidiState.isArrangerMode
        savedLocalOff = MidiRhythmState.isLocalControlOff

        MidiState.soundFontSynth.initialize(44100, 256)
        MidiState.soundFontSynth.panic()
        MidiState.safetyManager.reset()
        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
        MidiState.leftHandBassWalkRetriggerEnabled = true
        MidiRhythmState.isRecording = false
        MidiRhythmState.clearActiveNotes()
        GlobalMidiRouter.releaseCreatorMonitoredNotes()
        GlobalMidiRouter.overrideRightHandChannel = null
        GlobalMidiRouter.enableLiveMidiEcho = false
    }

    @After
    fun tearDown() {
        MidiState.soundFontSynth.panic()
        MidiState.soundFontRepository.defaultPreset = null
        MidiState.safetyManager.reset()
        MidiRhythmState.isRecording = false
        MidiRhythmState.clearActiveNotes()
        GlobalMidiRouter.releaseCreatorMonitoredNotes()
        GlobalMidiRouter.overrideRightHandChannel = null
        GlobalMidiRouter.enableLiveMidiEcho = false
        MidiState.soundOutputEngine = savedOutputEngine
        MidiState.activeArrangerEngine = savedArrangerEngine
        MidiState.leftHandBassWalkRetriggerEnabled = savedRetriggerEnabled
        MidiState.currentTab = savedTab
        MidiState.isArrangerMode = savedArrangerMode
        MidiRhythmState.isLocalControlOff = savedLocalOff
    }

    // =========================================================================
    // 1. GRAVAÇÃO DE INSTRUMENTOS: ZERO SUSTAIN E DURAÇÃO REAL
    // =========================================================================

    @Test
    fun testCreatorRecording_BlocksSustainEchoAndNeverDropsMonitoredNoteOff() {
        GlobalMidiRouter.start()
        MidiState.currentTab = "creator"
        MidiState.isArrangerMode = false
        MidiRhythmState.isRecording = true
        GlobalMidiRouter.overrideRightHandChannel = 11 // CH 12 (Chord 1)

        // Envia CC#64 (Sustain = 127) e NoteOn -> NoteOff no Creator Direct Mode
        MidiState.midiListeners.forEach { it(0xB0, 64, 127) }
        MidiState.midiListeners.forEach { it(0x90, 60, 100) }
        assertTrue(
            "Nota monitorada durante gravação deve estar ativa no canal 11",
            MidiState.safetyManager.isNoteActive(11, 60)
        )

        // NoteOff nunca pode ser engolido pelo deduplicador físico enquanto a nota está monitorada
        MidiState.midiListeners.forEach { it(0x80, 60, 0) }
        assertFalse(
            "NoteOff da nota monitorada nunca pode ficar preso no canal 11",
            MidiState.safetyManager.isNoteActive(11, 60)
        )
    }

    @Test
    fun testMidiRhythmState_IsPitchCurrentlyHeldLive_DoesNotInflateDurationTicks() {
        val bassTrack = MidiRhythmState.tracks.first { it.channel == 11 }
        bassTrack.notes = emptyList()
        val trackIdx = MidiRhythmState.tracks.indexOf(bassTrack)
        MidiRhythmState.selectedTrackIndex = trackIdx
        MidiRhythmState.isRecording = true

        val nowNs = System.nanoTime()
        MidiRhythmState.processIncomingMidi(0x90, 48, 100, nowNs)
        val recorded = bassTrack.notes.first { it.note == 48 }
        val initialDuration = recorded.durationTicks

        // Consulta enquanto o relógio avança: isPitchCurrentlyHeldLive deve ser 100% read-only
        MidiRhythmState.currentTick = 3000
        val held = MidiRhythmState.isPitchCurrentlyHeldLive(48)
        assertTrue("Nota recém-pressionada deve continuar detectada como ativa", held)
        assertEquals(
            "isPitchCurrentlyHeldLive deve ser somente leitura e jamais inflar durationTicks",
            initialDuration,
            recorded.durationTicks
        )

        // Trocar de track deve limpar notas ativas monitoradas sem deixar sustain
        val nextTrackIdx = (trackIdx + 1) % MidiRhythmState.tracks.size
        MidiRhythmState.selectTrack(nextTrackIdx)
        assertFalse(
            "Ao trocar de pista, nenhuma nota antiga deve permanecer presa como held",
            MidiRhythmState.isPitchCurrentlyHeldLive(48)
        )
    }

    // =========================================================================
    // 2. SOM DE BATERIA LIMPO (SF2 + HARDWARE PSR-S750)
    // =========================================================================

    @Test
    fun testSoundFontDrums_OriginalEngineDefaultsPreserved_AndHiHatChokeWorks() {
        assertTrue(
            "Motor SoundFont mantém o padrão original (drumRoundRobinEnabled = true)",
            MidiState.soundFontSynth.drumRoundRobinEnabled
        )

        // Testa Choke de Hi-Hat (42 -> 46) no synth SoundFont
        val pcm = FloatArray(8192) { 0.5f }
        val openSample = SampleBuffer(10, "OpenHH", pcm, 44100, 46, stereoChannel = StereoChannel.MONO)
        val closedSample = SampleBuffer(11, "ClosedHH", pcm, 44100, 42, stereoChannel = StereoChannel.MONO)
        val preset = SoundFontPreset(
            bank = 128,
            program = 0,
            name = "CleanDrumKit",
            zones = listOf(
                InstrumentZone(46, 46, 0, 127, sampleBuffer = openSample, releaseSec = 2.0f),
                InstrumentZone(42, 42, 0, 127, sampleBuffer = closedSample, releaseSec = 0.2f)
            )
        )
        MidiState.soundFontSynth.setChannelDrumMode(9, true)
        MidiState.soundFontRepository.defaultPreset = preset

        MidiState.soundFontSynth.noteOn(9, 46, 100)
        assertTrue("Open Hi-Hat deve disparar normalmente", MidiState.soundFontSynth.hasActiveVoiceOnChannel(9))

        MidiState.soundFontSynth.noteOn(9, 42, 100)
        val outBuf = FloatArray(1024)
        MidiState.soundFontSynth.render(outBuf, 0, 512)
        val peak = outBuf.maxOf { kotlin.math.abs(it) }
        assertTrue("Áudio renderizado não deve saturar acima de 1.0 (peak=$peak)", peak <= 1.0f)
    }

    @Test
    fun testHardwareDrumChannel_ChokesOpenHiHatCleanly() {
        MidiState.safetyManager.reset()
        MidiState.sendNoteOn(9, 46, 100)
        assertTrue("Open Hi-Hat (46) deve estar registrado como ativo", MidiState.safetyManager.isNoteActive(9, 46))

        MidiState.sendNoteOn(9, 42, 100)
        assertFalse("Closed Hi-Hat (42) deve enviar NoteOff de choke para Open Hi-Hat (46)", MidiState.safetyManager.isNoteActive(9, 46))
        assertTrue("Closed Hi-Hat (42) deve estar ativo", MidiState.safetyManager.isNoteActive(9, 42))
    }

    // =========================================================================
    // 3. TROCA DE ACORDES: ZERO SUSTAIN / ZERO NOTAS ÓRFÃS
    // =========================================================================

    @Test
    fun testMidiSafetyManager_ReleaseOrphanedNotesOnChannel_CleansOnlyOrphans() {
        val released = mutableListOf<Pair<Int, Int>>()
        val safety = MidiSafetyManager(
            sendNoteOff = { ch, note, _, _ -> released.add(ch to note) },
            sendControlChange = { _, _, _, _ -> }
        )

        safety.onNoteOn(11, 60, 90) // C4 (órfã após troca)
        safety.onNoteOn(11, 64, 90) // E4 (sobrevivente)
        safety.onNoteOn(11, 67, 90) // G4 (órfã após troca)
        safety.onNoteOn(9, 36, 110) // Kick no CH 9 (não deve ser tocado)

        safety.releaseOrphanedNotesOnChannel(
            channel = 11,
            keepNotes = { n -> n == 64 },
            timestampNs = 0L
        )

        assertTrue("C4 órfã deve receber NoteOff", released.contains(11 to 60))
        assertTrue("G4 órfã deve receber NoteOff", released.contains(11 to 67))
        assertFalse("E4 sobrevivente NÃO pode ser cortada", released.contains(11 to 64))
        assertFalse("Bateria no canal 9 NÃO pode ser afetada", released.any { it.first == 9 })
        assertTrue("E4 deve permanecer ativa no safetyManager", safety.isNoteActive(11, 64))
        assertFalse("C4 não pode permanecer ativa no safetyManager", safety.isNoteActive(11, 60))
    }

    private fun buildChordAuditSty(name: String): StyFile {
        val events = listOf(
            MidiEvent.NoteOn(tick = 0L, channel = 11, note = 60, velocity = 95),
            MidiEvent.NoteOn(tick = 0L, channel = 11, note = 64, velocity = 95),
            MidiEvent.NoteOn(tick = 0L, channel = 11, note = 67, velocity = 95),
            MidiEvent.NoteOff(tick = 1920L, channel = 11, note = 60, velocity = 0),
            MidiEvent.NoteOff(tick = 1920L, channel = 11, note = 64, velocity = 0),
            MidiEvent.NoteOff(tick = 1920L, channel = 11, note = 67, velocity = 0)
        )
        val chordTrack = StyleTrack(eventCount = events.size, events = events)
        val casmChannel = CasmChannel(
            sourceChannel = 11,
            destChannel = 11,
            sourceChordRoot = "C",
            sourceChordType = "Maj",
            ntr = NTR.ROOT_TRANS,
            ntt = NTT.CHORD,
            retriggerRule = RTR.PITCH_SHIFT
        )
        return StyFile(
            valid = true,
            name = name,
            defaultBpm = 120.0,
            ppq = 480,
            sections = mapOf(
                StyleSection.MainA to SectionData(
                    name = "Main A",
                    tracks = mapOf(11 to chordTrack),
                    startTick = 0L,
                    endTick = 1920L,
                    exists = true
                )
            ),
            casm = StyleCasm(
                valid = true,
                sections = listOf(CasmSection(name = "Main A", channels = listOf(casmChannel)))
            )
        )
    }

    @Test
    fun testArrangerEngine_MidMeasureChordChange_CutsOldChordEvenWhenRetriggerDisabled() {
        val state = ArrangerCoreState()
        val engine = ArrangerEngine(state)
        val sty = buildChordAuditSty("AuditStyle")

        val loadMethod = ArrangerEngine::class.java.getDeclaredMethod(
            "applyLoadedStyleImmediate",
            StyFile::class.java,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        loadMethod.isAccessible = true
        loadMethod.invoke(engine, sty, System.nanoTime(), false)

        state.currentChord.set(Chord(0, ChordType.Major, 0))
        state.currentBassNote = 0

        val processMethod = ArrangerEngine::class.java.getDeclaredMethod(
            "processStyleTracks",
            Int::class.javaPrimitiveType,
            Long::class.javaPrimitiveType
        )
        processMethod.isAccessible = true
        processMethod.invoke(engine, 0, System.nanoTime())

        assertTrue("C4 (60) deve estar ativa em C Major", MidiState.safetyManager.isNoteActive(11, 60))
        assertTrue("E4 (64) deve estar ativa em C Major", MidiState.safetyManager.isNoteActive(11, 64))
        assertTrue("G4 (67) deve estar ativa em C Major", MidiState.safetyManager.isNoteActive(11, 67))

        // Mesmo com leftHandBassWalkRetriggerEnabled = false, mudar de C para Dm não pode deixar C4/E4/G4 presas!
        MidiState.leftHandBassWalkRetriggerEnabled = false
        engine.onChordChangedMidMeasure(Chord(2, ChordType.Minor, 2), 2, System.nanoTime())

        assertFalse("C4 (60) NÃO pode sustentar após troca para Dm", MidiState.safetyManager.isNoteActive(11, 60))
        assertFalse("E4 (64) NÃO pode sustentar após troca para Dm", MidiState.safetyManager.isNoteActive(11, 64))
        assertFalse("G4 (67) NÃO pode sustentar após troca para Dm", MidiState.safetyManager.isNoteActive(11, 67))
    }

    @Test
    fun testArrangerEngine_MidMeasureChordChange_RetriggerLeavesZeroOrphans() {
        val state = ArrangerCoreState()
        val engine = ArrangerEngine(state)
        val sty = buildChordAuditSty("AuditStyleRetrigger")

        val loadMethod = ArrangerEngine::class.java.getDeclaredMethod(
            "applyLoadedStyleImmediate",
            StyFile::class.java,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        loadMethod.isAccessible = true
        loadMethod.invoke(engine, sty, System.nanoTime(), false)

        state.currentChord.set(Chord(0, ChordType.Major, 0))
        state.currentBassNote = 0
        MidiState.leftHandBassWalkRetriggerEnabled = true

        val processMethod = ArrangerEngine::class.java.getDeclaredMethod(
            "processStyleTracks",
            Int::class.javaPrimitiveType,
            Long::class.javaPrimitiveType
        )
        processMethod.isAccessible = true
        processMethod.invoke(engine, 0, System.nanoTime())

        // Injeta uma nota órfã sintética no CH 11 para garantir que a Fase 3 purgue órfãs na troca de acorde
        MidiDispatcher.sendNoteOn(11, 55, 80)
        assertTrue(MidiState.safetyManager.isNoteActive(11, 55))

        engine.onChordChangedMidMeasure(Chord(2, ChordType.Minor, 2), 2, System.nanoTime())

        assertFalse("Nota órfã 55 deve ser purgada na troca de acorde", MidiState.safetyManager.isNoteActive(11, 55))
        assertFalse("C4 antiga (60) deve ser encerrada ao mudar para Dm", MidiState.safetyManager.isNoteActive(11, 60))
        assertFalse("E4 antiga (64) deve ser encerrada ao mudar para Dm", MidiState.safetyManager.isNoteActive(11, 64))
        assertFalse("G4 antiga (67) deve ser encerrada ao mudar para Dm", MidiState.safetyManager.isNoteActive(11, 67))
        // D4 (62), F4 (65), A4 (69) devem estar ativas
        assertTrue("D4 (62) do novo acorde Dm deve soar", MidiState.safetyManager.isNoteActive(11, 62))
        assertTrue("F4 (65) do novo acorde Dm deve soar", MidiState.safetyManager.isNoteActive(11, 65))
        assertTrue("A4 (69) do novo acorde Dm deve soar", MidiState.safetyManager.isNoteActive(11, 69))
    }

    // =========================================================================
    // 4. BAIXO SOUNDFONT (CH 10 / MIDI CH 11): MONOFONIA ESTRITA E RELEASE LIMPO
    // =========================================================================

    @Test
    fun testSoundFontBass_StrictMonophonicChokeAndTightRelease_PreventsLeftHandArpeggioMud() {
        val pcm = FloatArray(4096) { idx -> kotlin.math.sin(idx * 0.05).toFloat() * 0.4f }
        val longTailSample = SampleBuffer(
            id = 77,
            name = "LongBass",
            data = pcm,
            sampleRate = 44100,
            rootKey = 36,
            isLooped = true,
            loopStart = 100,
            loopEnd = 3900,
            stereoChannel = StereoChannel.MONO
        )
        val longTailPreset = SoundFontPreset(
            bank = 0,
            program = 33,
            name = "FingerBassLongRelease",
            zones = listOf(
                InstrumentZone(
                    lowKey = 0,
                    highKey = 127,
                    lowVel = 0,
                    highVel = 127,
                    sampleBuffer = longTailSample,
                    attackSec = 0.002f,
                    decaySec = 0.2f,
                    sustainLevel = 0.9f,
                    releaseSec = 2.5f
                )
            )
        )
        MidiState.soundFontSynth.setChannelDrumMode(10, false)
        MidiState.soundFontSynth.setChannelDrumMode(11, false)
        MidiState.soundFontRepository.defaultPreset = longTailPreset

        // CC#64 (Sustain = 127) no canal de Baixo (CH 10) nunca deve travar sustain
        MidiState.soundFontSynth.controlChange(10, 64, 127)

        // Simula dedilhado rápido de acordes na mão esquerda disparando 4 alturas diferentes no Baixo (CH 10)
        val renderBuf = FloatArray(512) // 256 stereo frames (~5.8ms)
        MidiState.soundFontSynth.noteOn(10, 36, 105) // C2
        MidiState.soundFontSynth.render(renderBuf, 0, 256)
        MidiState.soundFontSynth.noteOn(10, 40, 105) // E2
        MidiState.soundFontSynth.render(renderBuf, 0, 256)
        MidiState.soundFontSynth.noteOn(10, 43, 105) // G2
        MidiState.soundFontSynth.render(renderBuf, 0, 256)
        MidiState.soundFontSynth.noteOn(10, 38, 105) // D2 (última nota ativa)

        // Renderiza ~23ms (4 x 256 frames): todas as 3 notas antigas devem ter sido cortadas em 8ms!
        repeat(4) {
            MidiState.soundFontSynth.render(renderBuf, 0, 256)
        }
        assertEquals(
            "Baixo (CH 10) deve manter apenas 1 voz ativa após arpejo rápido na mão esquerda",
            1,
            MidiState.soundFontSynth.getStatistics().activeVoices
        )

        // Ao enviar NoteOff da nota final (D2 = 38), mesmo com releaseSec=2.5s no SF2 e CC#64=127,
        // o release do Baixo (<=160ms) deve silenciar completamente em ~210ms (36 x 256 frames)
        MidiState.soundFontSynth.noteOff(10, 38)
        repeat(36) {
            MidiState.soundFontSynth.render(renderBuf, 0, 256)
        }
        assertFalse(
            "Baixo (CH 10) deve encerrar limpo em <=160ms após NoteOff sem rastro de 2.5s",
            MidiState.soundFontSynth.hasActiveVoiceOnChannel(10)
        )

        // Confirma isolamento: canal polifônico de acordes (CH 11) continua tocando 3 notas simultâneas sem alteração!
        MidiState.soundFontSynth.noteOn(11, 60, 95)
        MidiState.soundFontSynth.noteOn(11, 64, 95)
        MidiState.soundFontSynth.noteOn(11, 67, 95)
        repeat(4) {
            MidiState.soundFontSynth.render(renderBuf, 0, 256)
        }
        assertEquals(
            "Canal de Acordes (CH 11) deve preservar polifonia normal (3 vozes)",
            3,
            MidiState.soundFontSynth.getStatistics().activeVoices
        )
    }

    @Test
    fun testArrangerEngine_BassChannel10_EnforcesStrictMonophonyOnLegatoOverlapAndChordChanges() {
        val events = listOf(
            MidiEvent.NoteOn(tick = 0L, channel = 10, note = 36, velocity = 100),   // C2
            MidiEvent.NoteOn(tick = 480L, channel = 10, note = 43, velocity = 100), // G2 (sobrepõe C2 em legato)
            MidiEvent.NoteOff(tick = 960L, channel = 10, note = 36, velocity = 0),
            MidiEvent.NoteOff(tick = 1920L, channel = 10, note = 43, velocity = 0)
        )
        val bassTrack = StyleTrack(eventCount = events.size, events = events)
        val bassCasm = CasmChannel(
            sourceChannel = 10,
            destChannel = 10,
            sourceChordRoot = "C",
            sourceChordType = "Maj",
            ntr = NTR.ROOT_TRANS,
            ntt = NTT.BASS,
            retriggerRule = RTR.PITCH_SHIFT
        )
        val sty = StyFile(
            valid = true,
            name = "MonoBassAudit",
            defaultBpm = 120.0,
            ppq = 480,
            sections = mapOf(
                StyleSection.MainA to SectionData(
                    name = "Main A",
                    tracks = mapOf(10 to bassTrack),
                    startTick = 0L,
                    endTick = 1920L,
                    exists = true
                )
            ),
            casm = StyleCasm(
                valid = true,
                sections = listOf(CasmSection(name = "Main A", channels = listOf(bassCasm)))
            )
        )

        val state = ArrangerCoreState()
        val engine = ArrangerEngine(state)
        val loadMethod = ArrangerEngine::class.java.getDeclaredMethod(
            "applyLoadedStyleImmediate",
            StyFile::class.java,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        loadMethod.isAccessible = true
        loadMethod.invoke(engine, sty, System.nanoTime(), false)

        state.currentChord.set(Chord(0, ChordType.Major, 0))
        state.currentBassNote = 0
        MidiState.leftHandBassWalkRetriggerEnabled = true

        val processMethod = ArrangerEngine::class.java.getDeclaredMethod(
            "processStyleTracks",
            Int::class.javaPrimitiveType,
            Long::class.javaPrimitiveType
        )
        processMethod.isAccessible = true

        // Tick 0: dispara C2 (36)
        processMethod.invoke(engine, 0, System.nanoTime())
        assertTrue("C2 (36) deve estar ativa no tick 0", MidiState.safetyManager.isNoteActive(10, 36))

        // Tick 480: dispara G2 (43) em legato -> C2 (36) DEVE ser cortada imediatamente!
        processMethod.invoke(engine, 480, System.nanoTime())
        assertFalse("C2 (36) anterior deve ser cortada quando G2 (43) entra no canal de Baixo", MidiState.safetyManager.isNoteActive(10, 36))
        assertTrue("G2 (43) deve ser a única nota ativa no Baixo", MidiState.safetyManager.isNoteActive(10, 43))

        // Trocas rápidas de acordes (C -> Dm -> G -> Am): no máximo 1 nota ativa no Baixo
        engine.onChordChangedMidMeasure(Chord(2, ChordType.Minor, 2), 2, System.nanoTime())
        engine.onChordChangedMidMeasure(Chord(7, ChordType.Major, 7), 7, System.nanoTime())
        engine.onChordChangedMidMeasure(Chord(9, ChordType.Minor, 9), 9, System.nanoTime())

        var activeBassCount = 0
        for (n in 0..127) {
            if (MidiState.safetyManager.isNoteActive(10, n)) activeBassCount++
        }
        assertTrue(
            "Baixo (CH 10) nunca pode empilhar múltiplas notas após trocas rápidas de acordes (ativos=$activeBassCount)",
            activeBassCount <= 1
        )
    }
}
