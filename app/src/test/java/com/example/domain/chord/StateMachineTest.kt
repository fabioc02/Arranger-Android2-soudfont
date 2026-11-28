package com.example.domain.chord

import com.example.ArrangerEngine
import com.example.domain.models.ChordType
import org.junit.Assert.*
import org.junit.Test

class StateMachineTest {

    @Test
    fun testNoteOffDoesNotAlterChord() {
        val activeNotes = mutableListOf<Int>()
        var emittedChord: com.example.domain.models.Chord? = null
        
        val simulateNoteOn = { note: Int ->
            activeNotes.add(note)
            val newChord = ArrangerEngine.detectChord(activeNotes)
            if (newChord != null) {
                emittedChord = newChord
            }
        }
        
        val simulateNoteOff = { note: Int ->
            activeNotes.remove(note)
        }

        // Teste 1: C + E + G -> C Major
        simulateNoteOn(60)
        simulateNoteOn(64)
        simulateNoteOn(67)
        assertEquals(0, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)

        // Teste 2: NoteOff G -> continua C Major
        simulateNoteOff(67)
        assertEquals(0, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)
        
        // Teste 3: NoteOff E -> continua C Major
        simulateNoteOff(64)
        assertEquals(0, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)

        // Teste 4: NoteOff C -> continua C Major
        simulateNoteOff(60)
        assertEquals(0, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)
        assertTrue(activeNotes.isEmpty())

        // Teste 5: Novo acorde F + A + C -> F Major
        simulateNoteOn(65)
        simulateNoteOn(69)
        simulateNoteOn(72)
        assertEquals(5, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)
        
        // Teste 6: F + A + C -> retirar A e C mantendo F preso -> dedilhado (tocar D, G, A) -> deve manter F Major até soltar todos os dedos!
        var chordLockedUntilAllReleased = false
        val simulateRouterNoteOn = { note: Int ->
            if (activeNotes.isEmpty()) chordLockedUntilAllReleased = false
            if (!activeNotes.contains(note)) activeNotes.add(note)
            if (!chordLockedUntilAllReleased && activeNotes.isNotEmpty()) {
                val newChord = ArrangerEngine.detectChord(activeNotes)
                if (newChord != null) emittedChord = newChord
            }
        }
        val simulateRouterNoteOff = { note: Int ->
            if (activeNotes.remove(note)) {
                chordLockedUntilAllReleased = activeNotes.isNotEmpty()
            }
        }

        // Retira A (69) e C (72) mantendo F (65) pressionado
        simulateRouterNoteOff(69)
        simulateRouterNoteOff(72)
        assertEquals(5, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)

        // Dedilhado mantendo F (65) pressionado: toca e solta D (74), A (69), G (67)
        simulateRouterNoteOn(74)
        assertEquals(5, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)
        simulateRouterNoteOff(74)
        simulateRouterNoteOn(67)
        assertEquals(5, emittedChord?.rootKey)
        assertEquals(ChordType.Major, emittedChord?.type)
        simulateRouterNoteOff(67)

        // Somente quando solta TODOS os dedos (retira o último dedo F=65), destrava para o próximo acorde
        simulateRouterNoteOff(65)
        assertTrue(activeNotes.isEmpty())

        // Agora aciona A Menor (A=57, C=60, E=64) -> deve mudar para Am!
        simulateRouterNoteOn(57)
        simulateRouterNoteOn(60)
        simulateRouterNoteOn(64)
        assertEquals(9, emittedChord?.rootKey)
        assertEquals(ChordType.Minor, emittedChord?.type)
    }

    @Test
    fun testNoteOnVelocity0IsNoteOff() {
        val status = 0x90
        val data2 = 0 // Velocity 0
        val command = status and 0xF0
        val isNoteOn = command == 0x90 && data2 > 0
        val isNoteOff = command == 0x80 || (command == 0x90 && data2 == 0)

        assertFalse(isNoteOn)
        assertTrue(isNoteOff)
    }
}
