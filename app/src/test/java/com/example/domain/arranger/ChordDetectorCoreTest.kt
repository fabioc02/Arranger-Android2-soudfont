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
    fun testUnevenReleaseAndDedilhadoDoNotChangeChordUntilAllReleased() {
        state.leftHoldEnabled.set(false)

        // Play C Major: C1 (36), E1 (40), G1 (43)
        detector.processNoteOn(36, 100)
        detector.processNoteOn(40, 100)
        detector.processNoteOn(43, 100)

        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)

        // Release C1 (36) and E1 (40) first, leaving G1 (43) held: must NOT change to Em or G!
        detector.processNoteOff(36)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)

        detector.processNoteOff(40)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)

        // Dedilhado while keeping G1 (43) held: press and release D1 (38) and E1 (40)
        // Harmony stays C Major (rootKey = 0, type = Major), while bass follows D (2) -> E (4)!
        detector.processNoteOn(38, 100)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)
        assertEquals(2, state.currentBassNote)
        detector.processNoteOff(38)

        detector.processNoteOn(40, 100)
        assertEquals(0, state.currentChord.get().rootKey)
        assertEquals(ChordType.Major, state.currentChord.get().type)
        assertEquals(4, state.currentBassNote)
        detector.processNoteOff(40)

        // Now lift the last held finger G1 (43): still C Major in memory, but latch resets
        detector.processNoteOff(43)
        assertEquals(0, state.currentChord.get().rootKey)

        // Now play D Minor: D1 (38), F1 (41), A1 (45) -> changes cleanly to Dm!
        detector.processNoteOn(38, 100)
        detector.processNoteOn(41, 100)
        detector.processNoteOn(45, 100)
        assertEquals(2, state.currentChord.get().rootKey)
        assertEquals(ChordType.Minor, state.currentChord.get().type)
    }
}
