package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RhythmCreatorTest {

    @Test
    fun testOfficialSubdivisions_1920PPQ() {
        val ppq = MidiRhythmState.PPQ
        assertEquals(1920, ppq)

        // Official Yamaha 1920 PPQ Submultiples
        val quarter = (ppq * 4) / 4
        val eighth = (ppq * 4) / 8
        val sixteenth = (ppq * 4) / 16
        val thirtySecond = (ppq * 4) / 32
        val sixtyFourth = (ppq * 4) / 64
        val oneTwentyEighth = (ppq * 4) / 128
        val twoFiftySixth = (ppq * 4) / 256

        assertEquals(1920, quarter)
        assertEquals(960, eighth)
        assertEquals(480, sixteenth)
        assertEquals(240, thirtySecond)
        assertEquals(120, sixtyFourth)
        assertEquals(60, oneTwentyEighth)
        assertEquals(30, twoFiftySixth)
    }

    @Test
    fun testTimeSignatures_4_4() {
        val ppq = MidiRhythmState.PPQ
        val timeSigNumerator = 4
        val timeSigDenominator = 4
        val measures = 2
        
        val ticksPerBeat = (ppq * 4) / timeSigDenominator
        val totalTicks = timeSigNumerator * measures * ticksPerBeat
        
        assertEquals(1920, ticksPerBeat)
        assertEquals(15360, totalTicks) // 4 * 1920 * 2 = 15360
    }

    @Test
    fun testTimeSignatures_6_8() {
        val ppq = MidiRhythmState.PPQ
        val timeSigNumerator = 6
        val timeSigDenominator = 8
        val measures = 2
        
        val ticksPerBeat = (ppq * 4) / timeSigDenominator
        val totalTicks = timeSigNumerator * measures * ticksPerBeat
        
        assertEquals(960, ticksPerBeat)
        assertEquals(11520, totalTicks) // 6 * 960 * 2 = 11520
    }
    
    @Test
    fun testTimeSignatures_3_4() {
        val ppq = MidiRhythmState.PPQ
        val timeSigNumerator = 3
        val timeSigDenominator = 4
        val measures = 2
        
        val ticksPerBeat = (ppq * 4) / timeSigDenominator
        val totalTicks = timeSigNumerator * measures * ticksPerBeat
        
        assertEquals(1920, ticksPerBeat)
        assertEquals(11520, totalTicks) // 3 * 1920 * 2 = 11520
    }
    
    @Test
    fun testTimeSignatures_12_8() {
        val ppq = MidiRhythmState.PPQ
        val timeSigNumerator = 12
        val timeSigDenominator = 8
        val measures = 1
        
        val ticksPerBeat = (ppq * 4) / timeSigDenominator
        val totalTicks = timeSigNumerator * measures * ticksPerBeat
        
        assertEquals(960, ticksPerBeat)
        assertEquals(11520, totalTicks) // 12 * 960 * 1 = 11520
    }

    @Test
    fun testQuantizationPrecision() {
        val totalTicks = 15360 // 2 bars of 4/4 at 1920 PPQ

        // Note played slightly ahead of beat 2 (tick 1900 instead of 1920)
        val qQuarter = MidiRhythmState.quantizeTick(1900, 4, totalTicks)
        assertEquals(1920, qQuarter)

        // Note played slightly behind beat 2 (tick 1940 instead of 1920)
        val qQuarterBehind = MidiRhythmState.quantizeTick(1940, 4, totalTicks)
        assertEquals(1920, qQuarterBehind)

        // 16th note quantize (grid step = 480)
        // Note played at 460 should snap to 480
        val q16th = MidiRhythmState.quantizeTick(460, 16, totalTicks)
        assertEquals(480, q16th)

        // Note played at 15355 (near wrap around end of loop) snaps to 0
        val qWrap = MidiRhythmState.quantizeTick(15355, 16, totalTicks)
        assertEquals(0, qWrap)
    }

    @Test
    fun testMathematicalIndependence() {
        val timeSignatures = listOf(
            Pair(2, 4), Pair(3, 4), Pair(4, 4), Pair(5, 4), Pair(6, 4), Pair(7, 4), Pair(9, 4), Pair(12, 4),
            Pair(2, 8), Pair(3, 8), Pair(5, 8), Pair(6, 8), Pair(7, 8), Pair(9, 8), Pair(11, 8), Pair(12, 8),
            Pair(2, 2), Pair(3, 2), Pair(4, 2)
        )
        
        val measuresList = listOf(1, 2, 3, 4, 5, 6, 7, 8, 16, 32, 64)
        val ppq = MidiRhythmState.PPQ
        
        for ((num, den) in timeSignatures) {
            for (measures in measuresList) {
                val ticksPerBeat = (ppq * 4) / den
                val totalTicks = num * measures * ticksPerBeat
                
                assertTrue("Ticks per beat should be positive for $num/$den", ticksPerBeat > 0)
                assertTrue("Total ticks should be positive for $num/$den with $measures measures", totalTicks > 0)
            }
        }
    }

    @Test
    fun testNoteOnNoteOffPairingAndRecording() {
        MidiState.isArrangerMode = false
        MidiRhythmState.isRecording = true
        MidiRhythmState.selectedTrackIndex = 0
        val track = MidiRhythmState.tracks[0]
        track.notes = emptyList()

        val fakeTimestamp1 = 1_000_000_000L
        val fakeTimestamp2 = 1_500_000_000L

        MidiRhythmState.currentTick = 100
        // Note On channel 0, note 60 (Middle C), vel 100
        MidiRhythmState.processIncomingMidi(0x90, 60, 100, fakeTimestamp1)

        assertEquals(1, track.notes.size)
        val recordedNote = track.notes[0]
        assertEquals(60, recordedNote.note)
        assertEquals(100, recordedNote.velocity)
        assertEquals(100, recordedNote.tick)
        assertEquals(fakeTimestamp1, recordedNote.timestampNs)

        // Advance tick by 480 (a sixteenth note in 1920 PPQ)
        MidiRhythmState.currentTick = 580
        // Note Off channel 0, note 60, vel 0
        MidiRhythmState.processIncomingMidi(0x80, 60, 0, fakeTimestamp2)

        // Track notes size remains 1 (no new list, no map)
        assertEquals(1, track.notes.size)
        // Duration correctly updated to 480 ticks
        assertEquals(480, track.notes[0].durationTicks)

        // Discard unmatched Note Off safely without crashing or leaking
        MidiRhythmState.processIncomingMidi(0x80, 72, 0, fakeTimestamp2)
        assertEquals(1, track.notes.size)

        MidiRhythmState.isRecording = false
        MidiRhythmState.clearActiveNotes()
    }

    @Test
    fun testBassTrackRecordingPreservesAllNotesAndDurationsAcrossChannelsAndRepeats() {
        MidiState.isArrangerMode = false
        MidiRhythmState.isRecording = true
        // Select Bass track (Channel 11 -> index 2)
        val bassIdx = MidiRhythmState.tracks.indexOfFirst { it.channel == 11 }.coerceAtLeast(0)
        MidiRhythmState.selectTrack(bassIdx, sendMidiVoice = false)
        val bassTrack = MidiRhythmState.tracks[bassIdx]
        bassTrack.notes = emptyList()

        // Record 4 bass notes in sequence, including rapid re-strikes and cross-channel NoteOff (ch=0 on, ch=2 off)
        // Note 1: C2 (36) from tick 0 to tick 480 (250ms at 120 BPM)
        MidiRhythmState.currentTick = 0
        MidiRhythmState.processIncomingMidi(0x90, 36, 110, 1_000_000_000L)
        MidiRhythmState.currentTick = 480
        // NoteOff arrives on channel 2 (split channel on PSR-S750)
        MidiRhythmState.processIncomingMidi(0x82, 36, 0, 1_250_000_000L)

        // Note 2: Rapid re-strike of C2 (36) only 15ms after NoteOff (tick 510 to 960)
        MidiRhythmState.currentTick = 510
        MidiRhythmState.processIncomingMidi(0x90, 36, 105, 1_265_000_000L)
        MidiRhythmState.currentTick = 960
        MidiRhythmState.processIncomingMidi(0x80, 36, 0, 1_500_000_000L)

        // Note 3: G2 (43) from tick 960 to 1440
        MidiRhythmState.currentTick = 960
        MidiRhythmState.processIncomingMidi(0x90, 43, 108, 1_510_000_000L)
        MidiRhythmState.currentTick = 1440
        MidiRhythmState.processIncomingMidi(0x82, 43, 0, 1_760_000_000L)

        // Note 4: C3 (48) from tick 1440 to 1920
        MidiRhythmState.currentTick = 1440
        MidiRhythmState.processIncomingMidi(0x90, 48, 112, 1_770_000_000L)
        MidiRhythmState.currentTick = 1920
        MidiRhythmState.processIncomingMidi(0x80, 48, 0, 2_020_000_000L)

        assertEquals("All 4 bass notes must be recorded without dropping rapid re-strikes", 4, bassTrack.notes.size)
        for (n in bassTrack.notes) {
            assertTrue("Every bass note must have isBeingRecorded == false after NoteOff", !n.isBeingRecorded)
            assertTrue("Every bass note must preserve full duration >= 400 ticks (got ${n.durationTicks})", n.durationTicks >= 400)
        }

        MidiRhythmState.isRecording = false
        MidiRhythmState.clearActiveNotes()
    }

    @Test
    fun testWhiteAndBlackKeyChordsAcrossAllFingeringModes() {
        val analyzer = com.example.domain.chord.ChordAnalyzer()

        // 1. White + Black triad: C Minor (C2=36, Eb2=39, G2=43)
        val cm = analyzer.detectChord(listOf(36, 39, 43), com.example.domain.models.ChordFingeringMode.FULL_FINGERED)
        assertEquals(0, cm?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Minor, cm?.type)

        // 2. White + Black triad: D Major (D2=38, F#2=42, A2=45)
        val dMaj = analyzer.detectChord(listOf(38, 42, 45), com.example.domain.models.ChordFingeringMode.FULL_FINGERED)
        assertEquals(2, dMaj?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Major, dMaj?.type)

        // 3. Inverted triad with black key at bottom: F#1 (42), A1 (45), D2 (50) -> D Major with root bass D (2) in FULL_FINGERED
        val dMajInv = analyzer.detectChord(listOf(42, 45, 50), com.example.domain.models.ChordFingeringMode.FULL_FINGERED)
        assertEquals(2, dMajInv?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Major, dMajInv?.type)
        assertEquals(2, dMajInv?.bassKey)

        // 4. White + Black 2-note interval: C2 (36) + Eb2 (39) -> C Minor
        val cm2 = analyzer.detectChord(listOf(36, 39), com.example.domain.models.ChordFingeringMode.FULL_FINGERED)
        assertEquals(0, cm2?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Minor, cm2?.type)

        // 5. Yamaha Multi-Finger 2-key shortcut: White root F2 (41) + Black key Eb2 (39) on left -> F Minor
        val fmShortcut = analyzer.detectChord(listOf(39, 41), com.example.domain.models.ChordFingeringMode.FULL_FINGERED)
        assertEquals(5, fmShortcut?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Minor, fmShortcut?.type)

        // 6. Yamaha Single-Finger: Root C2 (48) + Black Bb1 (46) -> C Minor; Root C2 (48) + White B1 (47) -> C7
        val sfCm = analyzer.detectChord(listOf(46, 48), com.example.domain.models.ChordFingeringMode.SINGLE_FINGER_YAMAHA)
        assertEquals(0, sfCm?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Minor, sfCm?.type)

        val sfC7 = analyzer.detectChord(listOf(47, 48), com.example.domain.models.ChordFingeringMode.SINGLE_FINGER_YAMAHA)
        assertEquals(0, sfC7?.rootKey)
        assertEquals(com.example.domain.models.ChordType.Dominant7, sfC7?.type)
    }

    @Test
    fun testDrumQuantizeAndUnquantizeByPassInsteadOfPerNote() {
        MidiState.isArrangerMode = false
        MidiRhythmState.inputQuantizeEnabled = false
        MidiRhythmState.currentSubdivision = RhythmSubdivision.SIXTEENTH // 480 ticks
        MidiRhythmState.isRecording = true

        val drumIdx = MidiRhythmState.tracks.indexOfFirst { it.isDrumTrack }.coerceAtLeast(0)
        MidiRhythmState.selectTrack(drumIdx, sendMidiVoice = false)
        val drumTrack = MidiRhythmState.tracks[drumIdx]
        drumTrack.notes = emptyList()

        // Pass 1: Record Kick (36) at tick 25 -> Quantize (Q) -> snaps to tick 0
        MidiRhythmState.currentTick = 25
        MidiRhythmState.processIncomingMidi(0x90, 36, 110, 100_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 36, 0, 120_000_000L)
        MidiRhythmState.quantizeTrack(drumIdx)
        assertEquals(0, drumTrack.notes.first { it.note == 36 }.tick)
        assertTrue(drumTrack.notes.first { it.note == 36 }.isQuantized)

        // Pass 2: Record alternating Snare (38) and Hi-Hat (42) in the same pass, off-grid (ticks 495, 945, 1455)
        MidiRhythmState.currentTick = 495
        MidiRhythmState.processIncomingMidi(0x90, 42, 95, 200_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 42, 0, 220_000_000L)

        MidiRhythmState.currentTick = 945
        MidiRhythmState.processIncomingMidi(0x90, 38, 115, 300_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 38, 0, 320_000_000L)

        MidiRhythmState.currentTick = 1455
        MidiRhythmState.processIncomingMidi(0x90, 42, 92, 400_000_000L)
        MidiRhythmState.processIncomingMidi(0x80, 42, 0, 420_000_000L)

        // Press Q once -> quantizes all 3 notes of Pass 2 to 480, 960, 1440
        MidiRhythmState.quantizeTrack(drumIdx)
        assertTrue("All notes should now be quantized", drumTrack.notes.all { it.isQuantized })
        assertEquals(listOf(0, 480, 960, 1440), drumTrack.notes.map { it.tick })

        // Press U ONCE -> must unquantize ALL 3 notes of Pass 2 at once (back to 495, 945, 1455), while keeping Pass 1 Kick quantized at 0!
        MidiRhythmState.unquantizeTrack(drumIdx)
        val kickAfterU = drumTrack.notes.first { it.note == 36 }
        assertTrue("Pass 1 Kick must remain quantized after 1 click of U", kickAfterU.isQuantized)
        assertEquals(0, kickAfterU.tick)

        val pass2TicksAfterSingleU = drumTrack.notes.filter { it.note != 36 }.map { it.tick }
        assertEquals("All 3 alternating drum hits in Pass 2 must be unquantized in 1 single click of U", listOf(495, 945, 1455), pass2TicksAfterSingleU)

        MidiRhythmState.isRecording = false
        MidiRhythmState.clearActiveNotes()
    }

    @Test
    fun testMultiMidiMixAndMatchSectionAndFullStyleDetection() {
        val toolkit = com.example.domain.rhythm.OmbStylemakerToolkit
        assertEquals(StyleSection.MAIN_A, toolkit.detectTargetSectionFromFileName("variacao1_completa.mid"))
        assertEquals(StyleSection.MAIN_B, toolkit.detectTargetSectionFromFileName("var_2_baixo.mid"))
        assertEquals(StyleSection.MAIN_C, toolkit.detectTargetSectionFromFileName("main_c_drums.mid"))
        assertEquals(StyleSection.MAIN_D, toolkit.detectTargetSectionFromFileName("variacao_4.mid"))
        assertEquals(StyleSection.FILL_A, toolkit.detectTargetSectionFromFileName("virada_1.mid"))
        assertEquals(StyleSection.FILL_B, toolkit.detectTargetSectionFromFileName("fill_b.mid"))
        assertEquals(StyleSection.INTRO_A, toolkit.detectTargetSectionFromFileName("intro_1.mid"))
        assertEquals(StyleSection.ENDING_A, toolkit.detectTargetSectionFromFileName("final_1.mid"))
    }
}

