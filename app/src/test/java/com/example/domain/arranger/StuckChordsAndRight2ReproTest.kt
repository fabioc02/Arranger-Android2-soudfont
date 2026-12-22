package com.example.domain.arranger

import com.example.ArrangerEngineType
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.RecordedCC
import com.example.RecordedNote
import com.example.StyleSection as CreatorStyleSection
import com.example.data.parser.StyReader
import com.example.domain.audio.NativeAudioBridge
import com.example.domain.midi.CasmWriter
import com.example.domain.midi.GlobalMidiRouter
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.CasmChannel
import com.example.domain.models.CasmSection
import com.example.domain.models.Chord
import com.example.domain.models.ChordFingeringMode
import com.example.domain.models.ChordType
import com.example.domain.models.MidiEvent
import com.example.domain.models.NTR
import com.example.domain.models.NTT
import com.example.domain.models.RTR
import com.example.domain.models.SectionData
import com.example.domain.models.StyFile
import com.example.domain.models.StyleCasm
import com.example.domain.models.StyleSection
import com.example.domain.models.StyleTrack
import com.example.domain.models.VoiceEngine
import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.LoopMode
import com.example.domain.soundfont.model.SampleBuffer
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * SoundFont + MIDI + Chord Stress Reproduction Suite
 * Tests real PCM SoundFont rendering, MidiDispatcher, GlobalMidiRouter,
 * ArrangerEngine, StyleCreatorEngine, CasmWriter/StyReader, and VoiceEngine
 * to catch stuck notes, Right-2 routing gaps, and chord/bass bugs deterministically.
 */
class StuckChordsAndRight2ReproTest {

    private lateinit var testPreset: SoundFontPreset
    private lateinit var testSfVoice: SoundFontVoice

    @Before
    fun setUp() {
        MidiRhythmState.isPlaying = false
        MidiRhythmState.isRecording = false
        MidiRhythmState.syncPlaybackEngine()
        MidiRhythmState.clearActiveNotes()
        MidiRhythmState.clearActiveArrangerNotesThreadSafe()
        MidiRhythmState.isLocalControlOff = false
        MidiRhythmState.bpm = 120f
        MidiRhythmState.switchSection(CreatorStyleSection.MAIN_A)
        MidiRhythmState.tracks.forEach { trk ->
            trk.notes = emptyList()
            trk.ccEvents = emptyList()
            trk.isMuted = false
            trk.soundFontVoice = null
        }
        MidiRhythmState.selectedTrackIndex = 0

        MidiState.isArrangerMode = false
        MidiState.isMainArrangerPlaying = false
        MidiState.currentTab = "arranger"
        MidiState.isLeftSplitEnabled = false
        MidiState.isLeftVoiceHoldEnabled = false
        MidiState.chordFingeringMode = ChordFingeringMode.FULL_FINGERED
        MidiState.activeArrangerEngine = ArrangerEngineType.YAMAHA
        MidiState.korgOctaveBassEnabled = false
        MidiState.korgBassToLowest = false
        MidiState.korgCloseVoicingEnabled = true
        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
        MidiState.safetyManager.reset()
        MidiState.soundFontSynth.panic()
        GlobalMidiRouter.enableLiveMidiEcho = false
        GlobalMidiRouter.overrideRightHandChannel = null
        GlobalMidiRouter.resetLeftHandLatch()

        // Reset VoiceEngine channels cleanly
        for (ch in 0..15) {
            VoiceEngine.channels[ch].isSoundFontMode = false
            VoiceEngine.channels[ch].soundFontVoice = null
            VoiceEngine.channels[ch].isEnabled = (ch == VoiceEngine.CH_RIGHT1 || ch in 8..15)
            MidiState.soundFontSynth.setChannelVoice(ch, null)
            MidiState.soundFontSynth.controlChange(ch, 64, 0)
        }

        // Build real looped PCM SoundFont preset (48000 Hz sine-like wave with short 0.05s release)
        val pcm = FloatArray(4096) { i -> kotlin.math.sin(2.0 * Math.PI * i / 100.0).toFloat() * 0.5f }
        val sampleBuf = SampleBuffer(
            id = 101,
            name = "TestLoopedTone",
            data = pcm,
            sampleRate = 48000,
            rootKey = 60,
            isLooped = true,
            loopStart = 0,
            loopEnd = 4000
        )
        val zone = InstrumentZone(
            lowKey = 0,
            highKey = 127,
            lowVel = 0,
            highVel = 127,
            rootKey = 60,
            pan = 0f,
            loopMode = LoopMode.CONTINUOUS_LOOP,
            attackSec = 0.002f,
            decaySec = 0.01f,
            sustainLevel = 1.0f,
            releaseSec = 0.05f,
            sampleBuffer = sampleBuf
        )
        testPreset = SoundFontPreset(0, 0, "TestLoopedPreset", listOf(zone))
        testSfVoice = SoundFontVoice(
            id = "test://TestLooped.sf2#0#0",
            name = "TestLooped",
            category = "Bass",
            filePath = "/tmp/nonexistent_test.sf2",
            fileType = SoundFontType.SF2
        )
        MidiState.soundFontSynth.initialize(48000, 256)
        MidiState.soundFontRepository.defaultPreset = testPreset
    }

    @After
    fun tearDown() {
        MidiRhythmState.isRecording = false
        MidiRhythmState.isPlaying = false
        MidiRhythmState.syncPlaybackEngine()
        MidiState.soundFontSynth.panic()
        MidiState.soundFontRepository.defaultPreset = null
        MidiState.safetyManager.reset()
        GlobalMidiRouter.resetLeftHandLatch()
    }

    private fun renderReleaseTail(frames: Int = 24000) {
        val buf = FloatArray(512)
        var remaining = frames
        while (remaining > 0) {
            val chunk = minOf(256, remaining)
            MidiState.soundFontSynth.render(buf, 0, chunk)
            remaining -= chunk
        }
    }

    @Test
    fun testRight2AloneInCreator_ReceivesLiveMonitorAndRecords_DefaultSettings() {
        GlobalMidiRouter.start()
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        MidiState.isArrangerMode = false
        MidiState.currentTab = "creator"

        // Select Bass track (index 2 -> channel 11 -> dst ch 10) with a real SoundFont
        MidiRhythmState.selectTrack(2, sendMidiVoice = false)
        MidiRhythmState.tracks[2].soundFontVoice = testSfVoice
        VoiceEngine.channels[10].isEnabled = true
        VoiceEngine.channels[10].isSoundFontMode = true
        VoiceEngine.channels[10].soundFontVoice = testSfVoice

        MidiRhythmState.isRecording = true

        // Enable ONLY Right 2 (MIDI ch 1 -> status 0x91) on physical keyboard and play E2 (40)
        MidiState.dispatchMidi(0x91, 40, 100, 10_000_000L)

        // Render one frame so any SoundFont allocation / signal is exercised
        renderReleaseTail(512)

        assertTrue(
            "Right 2 (Ch 2 / status 0x91) must produce live monitor audio in SoundFont synth when creating rhythm",
            MidiState.soundFontSynth.getStatistics().activeVoices > 0
        )
        assertEquals(
            "Right 2 (Ch 2 / status 0x91) must record onto the active Creator track with default settings",
            1,
            MidiRhythmState.tracks[2].notes.size
        )

        MidiState.dispatchMidi(0x81, 40, 0, 150_000_000L)
        renderReleaseTail(12000)
        assertEquals("Right 2 NoteOff must release SoundFont voice cleanly", 0, MidiState.soundFontSynth.getStatistics().activeVoices)
    }

    @Test
    fun testDisabledChannelWhileSounding_DoesNotLeaveStuckSoundFontOrHardwareVoice() {
        MidiState.soundOutputEngine = SoundOutputEngine.HYBRID_BOTH
        VoiceEngine.channels[1].isEnabled = true
        VoiceEngine.channels[1].isSoundFontMode = true
        VoiceEngine.channels[1].soundFontVoice = testSfVoice

        MidiDispatcher.sendNoteOn(1, 60, 100)
        renderReleaseTail(512)
        assertTrue("SoundFont voice should be sounding", MidiState.soundFontSynth.getStatistics().activeVoices > 0)

        // User disables Right 2 while note 60 is still held, then releases key
        VoiceEngine.channels[1].isEnabled = false
        MidiDispatcher.sendNoteOff(1, 60, 0)
        renderReleaseTail(12000)

        assertEquals(
            "Disabling channel before NoteOff must NEVER leave a latched SoundFont voice!",
            0,
            MidiState.soundFontSynth.getStatistics().activeVoices
        )

        // Now verify external PSR-S750 hardware tracking when LocalControl changes while key is held
        MidiRhythmState.isLocalControlOff = true
        VoiceEngine.channels[1].isSoundFontMode = false
        VoiceEngine.channels[1].isEnabled = true
        MidiDispatcher.sendNoteOn(1, 62, 100)
        assertTrue("Hardware NoteOn should be active in safetyManager", MidiState.safetyManager.isNoteActive(1, 62))

        MidiRhythmState.isLocalControlOff = false
        VoiceEngine.channels[1].isEnabled = false
        MidiDispatcher.sendNoteOff(1, 62, 0)

        assertFalse(
            "Changing LocalControl or disabling channel before NoteOff must STILL send hardware NoteOff!",
            MidiState.safetyManager.isNoteActive(1, 62)
        )
    }

    @Test
    fun testGlobalMidiRouter_DualChannelAsymmetricNoteOff_DoesNotClobberPrimaryChannel() {
        GlobalMidiRouter.start()
        MidiState.isArrangerMode = true
        MidiState.currentTab = "arranger"
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL

        VoiceEngine.channels[0].isEnabled = true
        VoiceEngine.channels[0].isSoundFontMode = true
        VoiceEngine.channels[0].soundFontVoice = testSfVoice

        // 1. Right-hand melody key 60 (C4 > splitPoint 54) sent on dual channels (Ch 0 and Ch 1)
        MidiState.dispatchMidi(0x90, 60, 100, 10_000_000L)
        MidiState.dispatchMidi(0x91, 60, 100, 12_000_000L)
        // 2. Left-hand chord key 48 (C3 <= splitPoint 54) sent on dual channels (Ch 0 and Ch 1)
        MidiState.dispatchMidi(0x90, 48, 100, 14_000_000L)
        MidiState.dispatchMidi(0x91, 48, 100, 16_000_000L)
        renderReleaseTail(256)

        assertTrue("Right 1 Note 60 should be sounding in SoundFont synth", MidiState.soundFontSynth.getStatistics().activeVoices > 0)
        assertTrue("Left chord note 48 should be held", MidiRhythmState.getActiveArrangerNotesSnapshot().contains(48))
        assertEquals("SOUNDFONT_INTERNAL must never leak hardware notes to safetyManager", 0, MidiState.safetyManager.getActiveNotesCount())

        // Secondary channel Ch 1 drops early while physical keys are still held on Ch 0
        MidiState.dispatchMidi(0x81, 60, 0, 30_000_000L)
        MidiState.dispatchMidi(0x81, 48, 0, 32_000_000L)
        renderReleaseTail(12000)

        assertTrue(
            "NoteOff from secondary suppressed channel 0x81 must NOT kill primary Ch 0 Right-1 voice or Left chord key!",
            MidiRhythmState.getActiveArrangerNotesSnapshot().contains(48) &&
                MidiState.soundFontSynth.getStatistics().activeVoices > 0
        )

        // Now primary channel Ch 0 releases
        MidiState.dispatchMidi(0x80, 60, 0, 200_000_000L)
        MidiState.dispatchMidi(0x80, 48, 0, 202_000_000L)
        renderReleaseTail(12000)
        assertFalse(
            "Note 48 must release cleanly once all pressed channels emit NoteOff",
            MidiRhythmState.getActiveArrangerNotesSnapshot().contains(48)
        )
        assertEquals(
            "SoundFont synth must have 0 stuck voices after full release",
            0,
            MidiState.soundFontSynth.getStatistics().activeVoices
        )
    }

    @Test
    fun testVoiceEngineDefaultMixerVolumesAllAt100() {
        for (ch in 0..15) {
            assertEquals(
                "Channel ${ch + 1} default mixer volume must be 100",
                100,
                VoiceEngine.channels[ch].volume
            )
        }
    }

    @Test
    fun testHardwareChannelRouting_NeverTransmitsDualChannelsWhenLocalOn() {
        GlobalMidiRouter.start()
        MidiState.isArrangerMode = true
        MidiState.currentTab = "arranger"
        MidiState.soundOutputEngine = SoundOutputEngine.YAMAHA_HARDWARE
        MidiRhythmState.isLocalControlOff = false
        GlobalMidiRouter.enableLiveMidiEcho = false

        VoiceEngine.channels[0].isEnabled = true
        VoiceEngine.channels[1].isEnabled = false
        VoiceEngine.channels[2].isEnabled = false
        VoiceEngine.channels[3].isEnabled = false

        // Press C minor chord (C3, Eb3, G3) on Ch 0
        MidiState.dispatchMidi(0x90, 48, 100)
        MidiState.dispatchMidi(0x90, 51, 100)
        MidiState.dispatchMidi(0x90, 55, 100)

        assertEquals(
            "With Local ON and hardware mode, app must send 0 live MIDI echoes back to Ch 1..4",
            0,
            MidiState.safetyManager.getActiveNotesCount()
        )
    }

    private fun buildStressStyle(): StyFile {
        // 1 bar (7680 ticks @ 1920 PPQ):
        // - Ch 9 Drums: Kick 36 @ 0
        // - Ch 10 Bass: C2 (36) held 0..1800, G2 (43) held 1920..3720, E2 (40) held 3840..5640, C3 (48) held 5760..7500
        // - Ch 11 Chord 1: C3(48), E3(52), G3(55), B3(59) held 0..7400
        // - Ch 14 Phrase 1: E4(64) 0..3600, G4(67) 3840..7200
        val events = mutableListOf<MidiEvent>(
            MidiEvent.NoteOn(0L, 9, 36, 110),
            MidiEvent.NoteOff(480L, 9, 36, 0),

            MidiEvent.NoteOn(0L, 10, 36, 105),
            MidiEvent.NoteOff(1800L, 10, 36, 0),
            MidiEvent.NoteOn(1920L, 10, 43, 100),
            MidiEvent.NoteOff(3720L, 10, 43, 0),
            MidiEvent.NoteOn(3840L, 10, 40, 100),
            MidiEvent.NoteOff(5640L, 10, 40, 0),
            MidiEvent.NoteOn(5760L, 10, 48, 105),
            MidiEvent.NoteOff(7500L, 10, 48, 0),

            MidiEvent.NoteOn(0L, 11, 48, 95),
            MidiEvent.NoteOn(0L, 11, 52, 95),
            MidiEvent.NoteOn(0L, 11, 55, 95),
            MidiEvent.NoteOn(0L, 11, 59, 90),
            MidiEvent.NoteOff(7400L, 11, 48, 0),
            MidiEvent.NoteOff(7400L, 11, 52, 0),
            MidiEvent.NoteOff(7400L, 11, 55, 0),
            MidiEvent.NoteOff(7400L, 11, 59, 0),

            MidiEvent.NoteOn(0L, 14, 64, 95),
            MidiEvent.NoteOff(3600L, 14, 64, 0),
            MidiEvent.NoteOn(3840L, 14, 67, 95),
            MidiEvent.NoteOff(7200L, 14, 67, 0)
        )

        val section = SectionData(
            name = "Main A",
            tracks = mapOf(0 to StyleTrack(events.size, events)),
            startTick = 0L,
            endTick = 7680L,
            exists = true
        )
        val casmRules = listOf(
            CasmChannel(9, 9, ntr = NTR.ROOT_FIXED, ntt = NTT.BYPASS, highKey = 0, noteLowLimit = 0, noteHighLimit = 127),
            CasmChannel(10, 10, sourceChordRoot = "C", sourceChordType = "Maj7", ntr = NTR.ROOT_TRANS, ntt = NTT.BASS, isBassOn = true, highKey = 7, noteLowLimit = 28, noteHighLimit = 55),
            CasmChannel(11, 11, sourceChordRoot = "C", sourceChordType = "Maj7", ntr = NTR.ROOT_TRANS, ntt = NTT.CHORD, highKey = 6, noteLowLimit = 40, noteHighLimit = 68),
            CasmChannel(14, 14, sourceChordRoot = "C", sourceChordType = "Maj7", ntr = NTR.ROOT_TRANS, ntt = NTT.MELODY, highKey = 7, noteLowLimit = 48, noteHighLimit = 84)
        )
        return StyFile(
            valid = true,
            name = "StressTestStyle.sty",
            defaultBpm = 120.0,
            ppq = 1920,
            tracksCount = 1,
            sections = mapOf(StyleSection.MainA to section),
            casm = StyleCasm(valid = true, sections = listOf(CasmSection("Main A", casmRules)))
        )
    }

    @Test
    fun testMinorChords_SubOctaveBass_AndCloseRootBassTransposition_NoStuckVoices() {
        MidiState.soundOutputEngine = SoundOutputEngine.SOUNDFONT_INTERNAL
        MidiState.isArrangerMode = true
        MidiState.currentTab = "arranger"

        for (ch in listOf(9, 10, 11, 14)) {
            VoiceEngine.channels[ch].isEnabled = true
            VoiceEngine.channels[ch].isSoundFontMode = true
            VoiceEngine.channels[ch].soundFontVoice = testSfVoice
            MidiState.soundFontSynth.setChannelVoice(ch, testSfVoice)
        }
        MidiState.soundFontSynth.setChannelDrumMode(9, true)

        val state = ArrangerCoreState()
        val engine = ArrangerEngine(state, ppq = 1920)
        val onTickMethod = ArrangerEngine::class.java.getDeclaredMethod("onTick", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
        onTickMethod.isAccessible = true

        val style = buildStressStyle()
        engine.sendCommand(ArrangerCommand.LoadStyle(style))

        // Stress Korg Pa (Sub-Octave Bass ON, Close Voicing OFF & ON) + Yamaha + Ketron + Roland
        val configs = listOf(
            Triple(ArrangerEngineType.KORG_PA, false, true), // Korg: Close Voicing OFF, Sub-Octave Bass ON
            Triple(ArrangerEngineType.KORG_PA, true, true),  // Korg: Close Voicing ON, Sub-Octave Bass ON
            Triple(ArrangerEngineType.YAMAHA, true, false),
            Triple(ArrangerEngineType.KETRON_SD, true, false),
            Triple(ArrangerEngineType.ROLAND_G8, true, false)
        )

        val closeProgression = listOf(
            Chord(0, ChordType.Major, 0),    // C
            Chord(0, ChordType.Minor, 0),    // Cm
            Chord(1, ChordType.Major, 1),    // Db
            Chord(2, ChordType.Minor, 2),    // Dm
            Chord(3, ChordType.Major, 3),    // Eb
            Chord(4, ChordType.Minor, 4),    // Em
            Chord(5, ChordType.Major, 5),    // F
            Chord(6, ChordType.Minor, 6),    // F#m
            Chord(7, ChordType.Dominant7, 7),// G7
            Chord(8, ChordType.Major, 8),    // Ab
            Chord(9, ChordType.Minor, 9),    // Am
            Chord(10, ChordType.Major, 10),  // Bb
            Chord(11, ChordType.Diminished, 11) // Bdim
        )

        for ((engineType, closeVoicing, subOctaveBass) in configs) {
            MidiState.activeArrangerEngine = engineType
            MidiState.korgCloseVoicingEnabled = closeVoicing
            MidiState.korgOctaveBassEnabled = subOctaveBass
            MidiState.korgBassToLowest = false

            state.resetTick()
            state.currentSection.set(StyleSection.MainA)
            state.isPlaying.set(true)

            val seenBassDownbeatPitches = mutableMapOf<Int, Int>()

            for (chord in closeProgression) {
                state.currentChord.set(chord)
                state.currentBassNote = chord.rootKey

                // Step through 1 full bar in 120-tick increments (plus exact NoteOn/NoteOff event ticks)
                val stepTicks = listOf(0, 480, 960, 1800, 1920, 2400, 3600, 3720, 3840, 4800, 5640, 5760, 6720, 7200, 7400, 7500)
                for (t in stepTicks) {
                    if (t == 0) {
                        val baseNote = 36 // C2 recorded downbeat bass
                        val outBass = engine.casmEngine.processNote(baseNote, 10, "Main A", chord, chord.rootKey)
                        seenBassDownbeatPitches[chord.rootKey] = (outBass % 12 + 12) % 12
                    }
                    if (t == 960) {
                        // Switch mid-measure to minor/relative chord to stress RTR minor retrigger + Sub-Octave Bass
                        val midChord = Chord(chord.rootKey, ChordType.Minor, chord.rootKey)
                        state.currentChord.set(midChord)
                        state.currentBassNote = midChord.rootKey
                    }
                    state.currentTick.set(t)
                    onTickMethod.invoke(engine, t, System.nanoTime())
                }
                // Wrap to next bar (tick 7680)
                state.currentTick.set(7680)
                onTickMethod.invoke(engine, 7680, System.nanoTime())
            }

            engine.stop()
            renderReleaseTail(12000)

            assertEquals(
                "No SoundFont voices may stay latched after stopping $engineType (close=$closeVoicing, subOct=$subOctaveBass)",
                0,
                MidiState.soundFontSynth.getStatistics().activeVoices
            )
            assertEquals(
                "No hardware notes may stay latched in safetyManager for $engineType",
                0,
                MidiState.safetyManager.getActiveNotesCount()
            )
            // Verify Bass tracks EVERY root in the close chromatic/minor progression
            for (chord in closeProgression) {
                val expectedPc = chord.rootKey
                val actualPc = seenBassDownbeatPitches[expectedPc]
                assertEquals(
                    "Bass on $engineType (close=$closeVoicing, subOct=$subOctaveBass) failed to move to root=${chord.rootKey} on chord $chord!",
                    expectedPc,
                    actualPc
                )
            }
        }
    }

    @Test
    fun testCreatorRecordingDuration_StyleSaveLoadRoundTrip_AndQuantizeUnquantizeLIFO() {
        MidiRhythmState.selectTrack(2, sendMidiVoice = false) // Bass (Ch 11)
        MidiRhythmState.bpm = 135f
        MidiRhythmState.recordInputSource = MidiRhythmState.RecordInputSource.ALL_RIGHT
        MidiRhythmState.isRecording = true
        MidiRhythmState.isPlaying = false

        // Record note at tick 0 with 500ms hold even while transport is stopped/stepping
        MidiRhythmState.currentTick = 0
        MidiRhythmState.processIncomingMidi(0x90, 48, 100, 1_000_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 48, 0, 1_500_000_000L)

        val recNote = MidiRhythmState.tracks[2].notes.firstOrNull()
        assertNotNull("Recorded note must exist", recNote)
        assertTrue(
            "Held note duration must reflect hold length (>= 900 ticks at 135 BPM, not cut to 45!), got=${recNote?.durationTicks}",
            (recNote?.durationTicks ?: 0) >= 900
        )

        // Export via CasmWriter and re-read via StyReader
        val styBytes = CasmWriter.writeStyle(
            sections = MidiRhythmState.sectionTracks,
            ppq = 1920,
            tempoBpm = 135.0
        )
        val parsed = StyReader().read(styBytes, "RoundTrip135.sty")
        assertTrue("Re-imported STY must be valid", parsed.valid)
        assertEquals("Re-imported STY must preserve 135 BPM", 135.0, parsed.defaultBpm, 0.5)

        val mainA = parsed.sections[StyleSection.MainA]
        assertNotNull("Main A must exist in exported STY", mainA)
        val allEvs = mainA!!.tracks.values.flatMap { it.events }
        val noteOn = allEvs.filterIsInstance<MidiEvent.NoteOn>().firstOrNull { it.channel == 10 && it.note == 48 && it.velocity > 0 }
        val noteOff = allEvs.filterIsInstance<MidiEvent.NoteOff>().firstOrNull { it.channel == 10 && it.note == 48 }
        assertNotNull("Bass NoteOn must be saved into Main A", noteOn)
        assertNotNull("Bass NoteOff must be saved into Main A", noteOff)
        val savedDuration = noteOff!!.tick - noteOn!!.tick
        assertTrue(
            "Saved STY note duration must preserve recorded length (>= 900 ticks), got=$savedDuration",
            savedDuration >= 900
        )

        // Test Q / U on Drums (Ch 10, index 1): Take 1 (Kick) quantized -> Take 2 (Snare) quantized -> 1 press of U reverts ONLY Snare!
        MidiRhythmState.selectTrack(1, sendMidiVoice = false)
        val drumTrack = MidiRhythmState.tracks[1]
        drumTrack.notes = emptyList()
        MidiRhythmState.currentSubdivision = com.example.RhythmSubdivision.SIXTEENTH

        // Take 1: 3 Kick notes (36) slightly off-grid
        MidiRhythmState.currentTick = 120; MidiRhythmState.processIncomingMidi(0x90, 36, 110, 2_000_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 36, 0, 2_050_000_000L)
        MidiRhythmState.currentTick = 1960; MidiRhythmState.processIncomingMidi(0x90, 36, 110, 2_200_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 36, 0, 2_250_000_000L)
        MidiRhythmState.quantizeTrack(1)

        // Take 2: 2 Snare notes (38) slightly off-grid
        MidiRhythmState.currentTick = 1970; MidiRhythmState.processIncomingMidi(0x90, 38, 110, 3_000_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 38, 0, 3_050_000_000L)
        MidiRhythmState.currentTick = 5810; MidiRhythmState.processIncomingMidi(0x90, 38, 110, 3_400_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 38, 0, 3_450_000_000L)
        MidiRhythmState.quantizeTrack(1)

        // 1 press of U (Unquantize) must revert ALL of Take 2 (Snare) while keeping ALL of Take 1 (Kick) quantized!
        MidiRhythmState.unquantizeTrack(1)
        val kicksAfterU = drumTrack.notes.filter { it.note == 36 }
        val snaresAfterU = drumTrack.notes.filter { it.note == 38 }
        assertTrue("All Kick notes from Take 1 must remain quantized", kicksAfterU.all { it.isQuantized })
        assertTrue("All Snare notes from Take 2 must revert to unquantized in a single U press", snaresAfterU.none { it.isQuantized })
    }
}
