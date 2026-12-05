package com.example.domain.arranger

import com.example.domain.models.ChordType
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ChordDetectorCoreTest {

    private lateinit var state: ArrangerCoreState
    private lateinit var detector: ChordDetectorCore

    @Before
    fun setup() {
        state = ArrangerCoreState()
        detector = ChordDetectorCore(state)
        state.splitPoint = 54 // F#2
    }

    @Test
    fun testMajorChordDetection() {
        // C Major: C2 (48), E2 (52), G2 (55 - Wait, G2 is above F#2 if split is 54)
        // Let's use lower octave: C1 (36), E1 (40), G1 (43)
        detector.processNoteOn(36, 100)
        detector.processNoteOn(40, 100)
        detector.processNoteOn(43, 100)

        val chord = state.currentChord.get()
        assertEquals(0, chord.rootKey) // C
        assertEquals(ChordType.Major, chord.type)
        assertEquals(0, state.currentBassNote)
    }

    @Test
    fun testIgnoreNotesAboveSplitPoint() {
        // C1 (36), E1 (40), C3 (60 - should be ignored)
        detector.processNoteOn(36, 100)
        detector.processNoteOn(40, 100)
        detector.processNoteOn(60, 100)

        // It should still detect based only on 36 and 40.
        // C, E alone might not form a full triad, but currently our fallback takes root.
        val chord = state.currentChord.get()
        assertEquals(0, chord.rootKey)
    }

    @Test
    fun testLeftHoldMaintainsChordAfterNoteOff() {
        state.leftHoldEnabled.set(true)
        
        // Play C Major
        detector.processNoteOn(36, 100)
        detector.processNoteOn(40, 100)
        detector.processNoteOn(43, 100)

        var chord = state.currentChord.get()
        assertEquals(0, chord.rootKey)

        // Release keys
        detector.processNoteOff(36)
        detector.processNoteOff(40)
        detector.processNoteOff(43)

        // Because left hold is true, chord should still be C Major
        chord = state.currentChord.get()
        assertEquals(0, chord.rootKey)
    }

    @Test
    fun testUnevenReleaseRetainsChordAndWhitePlusBlackKeysPlaceChords() {
        state.leftHoldEnabled.set(false)

        // Play C Major: C1 (36), E1 (40), G1 (43)
        detector.processNoteOn(36, 100)
        detector.processNoteOn(40, 100)
        detector.processNoteOn(43, 100)

        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)

        // Release E1 (40) and press black key Eb1 (39) while still holding white keys C1 (36) and G1 (43):
        // Must detect C Minor (Cm), NOT just a single note!
        detector.processNoteOff(40)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)

        detector.processNoteOn(39, 100)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Minor, state.currentChord.get().type)

        // Release all keys one by one (uneven release): must keep Cm in memory!
        detector.processNoteOff(36)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Minor, state.currentChord.get().type)

        detector.processNoteOff(39)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Minor, state.currentChord.get().type)

        detector.processNoteOff(43)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Minor, state.currentChord.get().type)

        // Play D Major (white D1 38 + black F#1 42 + white A1 45):
        detector.processNoteOn(38, 100)
        detector.processNoteOn(42, 100)
        detector.processNoteOn(45, 100)
        assertEquals(2, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)
        detector.processNoteOff(38)
        detector.processNoteOff(42)
        detector.processNoteOff(45)

        // Play 2-key Yamaha shortcut: white C2 (48) + black Bb1 (46) -> C Minor (Cm)!
        detector.processNoteOn(48, 100)
        detector.processNoteOn(46, 100)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Minor, state.currentChord.get().type)
    }
}
