package com.example.domain.chord

import com.example.domain.models.Chord
import com.example.domain.models.ChordFingeringMode
import com.example.domain.models.ChordType

/**
 * Motor Oficial de Reconhecimento dos 34 Tipos de Acordes Yamaha SFF1 / One Man Band 10
 * + Suporte aos 7 Modos de Fingering (Single Finger Yamaha, Single Finger Roland,
 * Full Fingered, Fingered on Bass / Slash Chords, Full Keyboard, Guitar Mode, Chord Fixation Pedal).
 */
class ChordAnalyzer {

    // Mapa ordenado de sets de intervalos (em relação à fundamental) para os 34 tipos de acordes Yamaha
    private val intervalMaps: Map<Set<Int>, ChordType> = linkedMapOf(
        // 5 notas
        setOf(0, 4, 6, 7, 11) to ChordType.Major7Sharp11,     // 3: Maj7(#11)
        setOf(0, 2, 4, 7, 11) to ChordType.Major7_9,          // 5: Maj7(9)
        setOf(0, 2, 4, 7, 9) to ChordType.Major6_9,           // 6: 6(9)
        setOf(0, 2, 3, 7, 10) to ChordType.Minor7_9,          // 13: m7(9)
        setOf(0, 3, 5, 7, 10) to ChordType.Minor7_11,         // 14: m7(11)
        setOf(0, 2, 3, 7, 11) to ChordType.MinorMaj7_9,       // 16: mMaj7(9)
        setOf(0, 2, 4, 7, 10) to ChordType.Major9,            // 22: 7(9)
        setOf(0, 4, 6, 7, 10) to ChordType.Dom7Sharp11,       // 23: 7(#11)
        setOf(0, 4, 7, 9, 10) to ChordType.Major13,           // 24: 7(13)
        setOf(0, 1, 4, 7, 10) to ChordType.Dom7b9,            // 25: 7(b9)
        setOf(0, 4, 7, 8, 10) to ChordType.Dom7b13,           // 26: 7(b13)
        setOf(0, 3, 4, 7, 10) to ChordType.Dom7Sharp9,        // 27: 7(#9)

        // 4 notas (com 5ª omitida para acordes de 9ª, #11, 13ª)
        setOf(0, 4, 6, 11) to ChordType.Major7Sharp11,
        setOf(0, 2, 4, 11) to ChordType.Major7_9,
        setOf(0, 2, 4, 9) to ChordType.Major6_9,
        setOf(0, 2, 3, 10) to ChordType.Minor7_9,
        setOf(0, 3, 5, 10) to ChordType.Minor7_11,
        setOf(0, 2, 3, 11) to ChordType.MinorMaj7_9,
        setOf(0, 2, 4, 10) to ChordType.Major9,
        setOf(0, 4, 9, 10) to ChordType.Major13,
        setOf(0, 1, 4, 10) to ChordType.Dom7b9,
        setOf(0, 3, 4, 10) to ChordType.Dom7Sharp9,

        // 4 notas padrão
        setOf(0, 4, 7, 9) to ChordType.Major6,                // 1: 6
        setOf(0, 4, 7, 11) to ChordType.Major7,               // 2: Maj7
        setOf(0, 2, 4, 7) to ChordType.Add9,                  // 4: add(9)
        setOf(0, 3, 7, 9) to ChordType.Minor6,                // 9: m6
        setOf(0, 3, 7, 10) to ChordType.Minor7,               // 10: m7
        setOf(0, 3, 6, 10) to ChordType.Minor7b5,             // 11: m7b5
        setOf(0, 2, 3, 7) to ChordType.MinorAdd9,             // 12: madd(9)
        setOf(0, 3, 7, 11) to ChordType.MinorMaj7,            // 15: mMaj7
        setOf(0, 3, 6, 9) to ChordType.Diminished7,           // 18: dim7
        setOf(0, 4, 7, 10) to ChordType.Dominant7,            // 19: 7
        setOf(0, 5, 7, 10) to ChordType.Dom7Sus4,             // 20: 7sus4
        setOf(0, 4, 6, 10) to ChordType.Dom7b5,               // 21: 7b5
        setOf(0, 4, 8, 11) to ChordType.Major7Aug,            // 28: Maj7aug
        setOf(0, 4, 8, 10) to ChordType.Dom7Aug,              // 29: 7aug

        // 3 notas (tríades e 7ª sem 5ª)
        setOf(0, 4, 7) to ChordType.Major,                    // 0: Maj
        setOf(0, 3, 7) to ChordType.Minor,                    // 8: m
        setOf(0, 3, 6) to ChordType.Diminished,               // 17: dim
        setOf(0, 4, 8) to ChordType.Augmented,                // 7: aug
        setOf(0, 5, 7) to ChordType.Sus4,                     // 32: sus4
        setOf(0, 2, 7) to ChordType.Sus2,                     // 33: 1+2+5 (sus2)
        setOf(0, 4, 10) to ChordType.Dominant7,
        setOf(0, 4, 11) to ChordType.Major7,
        setOf(0, 3, 10) to ChordType.Minor7,
        setOf(0, 3, 11) to ChordType.MinorMaj7,
        setOf(0, 5, 10) to ChordType.Dom7Sus4
    )

    private fun isBlackKey(pitchClass: Int): Boolean {
        return when ((pitchClass % 12 + 12) % 12) {
            1, 3, 6, 8, 10 -> true
            else -> false
        }
    }

    fun detectChord(
        notes: List<Int>,
        mode: ChordFingeringMode = com.example.MidiState.chordFingeringMode
    ): Chord? {
        if (notes.isEmpty()) return null
        val sortedNotes = notes.sorted()

        val engineSlashBass = when (com.example.MidiState.activeArrangerEngine) {
            com.example.ArrangerEngineType.KORG_PA -> com.example.MidiState.korgBassToLowest
            com.example.ArrangerEngineType.KETRON_SD -> com.example.MidiState.ketronBassToLowest
            com.example.ArrangerEngineType.ROLAND_G8 -> com.example.MidiState.rolandBassInversionEnabled
            else -> false
        }

        val rawChord = when (mode) {
            ChordFingeringMode.SINGLE_FINGER_YAMAHA -> detectSingleFingerYamaha(sortedNotes)
            ChordFingeringMode.SINGLE_FINGER_ROLAND -> detectSingleFingerRoland(sortedNotes)
            ChordFingeringMode.FULL_FINGERED -> detectFullFingered(sortedNotes, allowSlashBass = engineSlashBass)
            ChordFingeringMode.FINGERED_ON_BASS -> detectFullFingered(sortedNotes, allowSlashBass = true)
            ChordFingeringMode.FULL_KEYBOARD -> {
                if (sortedNotes.size < 3) null else detectFullFingered(sortedNotes, allowSlashBass = true)
            }
            ChordFingeringMode.GUITAR_MODE -> detectFullFingered(sortedNotes, allowSlashBass = true)
            ChordFingeringMode.FREEFORM -> detectFreeform(sortedNotes)
            ChordFingeringMode.CHORD_FIXATION_PEDAL -> detectFullFingered(sortedNotes, allowSlashBass = true)
        } ?: return null

        return if (com.example.MidiState.minorChordPedalActive) {
            applyMinorChordPedal(rawChord)
        } else {
            rawChord
        }
    }

    private fun applyMinorChordPedal(chord: Chord): Chord {
        val minorType = when (chord.type) {
            ChordType.Major -> ChordType.Minor
            ChordType.Major6 -> ChordType.Minor6
            ChordType.Major7, ChordType.Major7Sharp11 -> ChordType.Minor7
            ChordType.Add9 -> ChordType.MinorAdd9
            ChordType.Major7_9, ChordType.Major6_9, ChordType.Major9 -> ChordType.Minor7_9
            else -> chord.type
        }
        return if (minorType != chord.type) chord.copy(type = minorType) else chord
    }

    /**
     * Modo Freeform (One Man Band 11.0):
     * Qualquer combinacao de 3 ou 4 teclas tocadas na mao esquerda define diretamente
     * as classes de altura exatas que os canais de Chord devem tocar, usando a nota mais grave
     * como fundamental do baixo (bassKey).
     */
    private fun detectFreeform(sortedNotes: List<Int>): Chord? {
        if (sortedNotes.isEmpty()) return null
        val lowestNote = sortedNotes.first()
        val lowestPc = (lowestNote % 12 + 12) % 12
        val baseChord = detectFullFingered(sortedNotes, allowSlashBass = true)
            ?: Chord(lowestPc, ChordType.Major, lowestPc)
        val rawIntervals = sortedNotes
            .map { ((it - lowestNote) % 12 + 12) % 12 }
            .distinct()
            .sorted()
        val deg4 = when (rawIntervals.size) {
            0 -> listOf(0, 4, 7, 0)
            1 -> listOf(rawIntervals[0], rawIntervals[0], rawIntervals[0], rawIntervals[0])
            2 -> listOf(rawIntervals[0], rawIntervals[1], rawIntervals[1], rawIntervals[0])
            3 -> listOf(rawIntervals[0], rawIntervals[1], rawIntervals[2], rawIntervals[0])
            else -> listOf(rawIntervals[0], rawIntervals[1], rawIntervals[2], rawIntervals[3])
        }
        return Chord(
            rootKey = lowestPc,
            type = baseChord.type,
            bassKey = lowestPc,
            freeformIntervals = deg4
        )
    }

    private fun detectSingleFingerYamaha(sortedNotes: List<Int>): Chord {
        val uniquePc = sortedNotes.map { (it % 12 + 12) % 12 }.distinct()
        if (sortedNotes.size >= 3 && uniquePc.size >= 3) {
            val span = sortedNotes.last() - sortedNotes.first()
            if (span > 3) {
                detectFullFingered(sortedNotes, allowSlashBass = false)?.let { return it }
            }
        }

        val rootNote = sortedNotes.last()
        val rootPc = (rootNote % 12 + 12) % 12
        if (sortedNotes.size == 1) {
            return Chord(rootPc, ChordType.Major, rootPc)
        }

        val lowerNotes = sortedNotes.dropLast(1).filter { rootNote - it in 1..2 }
        if (lowerNotes.isNotEmpty() && (sortedNotes.last() - sortedNotes.first() <= 3)) {
            val hasBlackLeft = lowerNotes.any { isBlackKey(it) }
            val hasWhiteLeft = lowerNotes.any { !isBlackKey(it) }
            val type = when {
                hasBlackLeft && hasWhiteLeft -> ChordType.Minor7
                hasBlackLeft -> ChordType.Minor
                hasWhiteLeft -> ChordType.Dominant7
                else -> ChordType.Major
            }
            return Chord(rootPc, type, rootPc)
        }

        return detectFullFingered(sortedNotes, allowSlashBass = false)
            ?: Chord(rootPc, ChordType.Major, rootPc)
    }

    private fun detectSingleFingerRoland(sortedNotes: List<Int>): Chord {
        val lowest = sortedNotes.first()
        val rootPc = (lowest % 12 + 12) % 12
        if (sortedNotes.size == 1) {
            return Chord(rootPc, ChordType.Major, rootPc)
        }
        if (sortedNotes.size == 2) {
            val diff = (sortedNotes[1] - sortedNotes[0] + 12) % 12
            return when (diff) {
                1 -> Chord(rootPc, ChordType.Major7, rootPc)
                2, 10 -> Chord(rootPc, ChordType.Dominant7, rootPc)
                3 -> Chord(rootPc, ChordType.Minor, rootPc)
                7 -> Chord(rootPc, ChordType.Major, rootPc)
                else -> detectFullFingered(sortedNotes, allowSlashBass = false)
                    ?: Chord(rootPc, ChordType.Major, rootPc)
            }
        }
        return detectFullFingered(sortedNotes, allowSlashBass = false)
            ?: Chord(rootPc, ChordType.Major, rootPc)
    }

    private fun detectFullFingered(sortedNotes: List<Int>, allowSlashBass: Boolean): Chord? {
        if (sortedNotes.isEmpty()) return null
        val uniquePitchClasses = sortedNotes.map { (it % 12 + 12) % 12 }.distinct()
        val lowestPc = (sortedNotes.first() % 12 + 12) % 12

        if (uniquePitchClasses.size == 1) {
            return Chord(lowestPc, ChordType.Major, lowestPc)
        }

        if (uniquePitchClasses.size == 2) {
            // Atalho Yamaha Multi-Finger (2 teclas próximas: Fundamental à direita + Preta/Branca 1..2 semitons à esquerda):
            // Ex: C + Bb = Cm, D + C# = Dm, F + Eb = Fm, G + F# = Gm, A + G# = Am, C + B = C7
            if (sortedNotes.size == 2 && (sortedNotes[1] - sortedNotes[0]) in 1..2) {
                val lowerKey = sortedNotes[0]
                val upperKey = sortedNotes[1]
                val upperPc = (upperKey % 12 + 12) % 12
                if (isBlackKey(lowerKey) && !isBlackKey(upperKey)) {
                    return Chord(upperPc, ChordType.Minor, upperPc)
                } else if (!isBlackKey(lowerKey) && !isBlackKey(upperKey)) {
                    return Chord(upperPc, ChordType.Dominant7, upperPc)
                }
            }
            val n0 = uniquePitchClasses[0]
            val n1 = uniquePitchClasses[1]
            val secondPc = if (n0 == lowestPc) n1 else n0
            val diff = (secondPc - lowestPc + 12) % 12
            return when (diff) {
                4 -> Chord(lowestPc, ChordType.Major, lowestPc)
                3 -> Chord(lowestPc, ChordType.Minor, lowestPc)
                7 -> Chord(lowestPc, ChordType.Major, lowestPc)
                10 -> Chord(lowestPc, ChordType.Dominant7, lowestPc)
                11 -> Chord(lowestPc, ChordType.Major7, lowestPc)
                6 -> Chord(lowestPc, ChordType.Diminished, lowestPc)
                8 -> Chord(secondPc, ChordType.Major, if (allowSlashBass) lowestPc else secondPc)
                9 -> Chord(secondPc, ChordType.Minor, if (allowSlashBass) lowestPc else secondPc)
                5 -> Chord(secondPc, ChordType.Major, if (allowSlashBass) lowestPc else secondPc)
                1, 2 -> {
                    val highNote = sortedNotes.last()
                    val lowNote = sortedNotes.first()
                    val highPc = (highNote % 12 + 12) % 12
                    if (isBlackKey(lowNote)) {
                        Chord(highPc, ChordType.Minor, highPc)
                    } else {
                        Chord(highPc, ChordType.Dominant7, highPc)
                    }
                }
                else -> Chord(lowestPc, ChordType.Major, lowestPc)
            }
        }

        // Atalho Yamaha Multi-Finger de 3 teclas adjacentes (Fundamental + 1 Preta + 1 Branca à esquerda -> Minor7):
        if (sortedNotes.size == 3 && (sortedNotes[2] - sortedNotes[0]) <= 3) {
            val rootNote = sortedNotes[2]
            val rootPc = (rootNote % 12 + 12) % 12
            val lowerTwo = sortedNotes.take(2)
            if (lowerTwo.any { isBlackKey(it) } && lowerTwo.any { !isBlackKey(it) }) {
                return Chord(rootPc, ChordType.Minor7, rootPc)
            }
        }

        val orderedCandidates = listOf(lowestPc) + uniquePitchClasses.sorted().filter { it != lowestPc }

        for (rootCandidate in orderedCandidates) {
            val intervals = uniquePitchClasses.map { (it - rootCandidate + 12) % 12 }.toSet()
            val matchedType = intervalMaps[intervals]
            if (matchedType != null) {
                val effectiveBass = if (allowSlashBass) lowestPc else rootCandidate
                return Chord(rootCandidate, matchedType, effectiveBass)
            }
        }

        for (rootCandidate in orderedCandidates) {
            val intervals = uniquePitchClasses.map { (it - rootCandidate + 12) % 12 }.toSet()
            val hasMaj3 = intervals.contains(4)
            val hasMin3 = intervals.contains(3)
            val has5 = intervals.contains(7)
            val hasDim5 = intervals.contains(6)
            val hasAug5 = intervals.contains(8)
            val hasMaj7 = intervals.contains(11)
            val hasMin7 = intervals.contains(10)
            val has6 = intervals.contains(9)
            val has9 = intervals.contains(2)
            val effectiveBass = if (allowSlashBass) lowestPc else rootCandidate

            when {
                hasMaj3 && hasMin7 && has9 -> return Chord(rootCandidate, ChordType.Major9, effectiveBass)
                hasMaj3 && hasMaj7 && has9 -> return Chord(rootCandidate, ChordType.Major7_9, effectiveBass)
                hasMin3 && hasMin7 && has9 -> return Chord(rootCandidate, ChordType.Minor7_9, effectiveBass)
                hasMaj3 && hasMin7 -> return Chord(rootCandidate, ChordType.Dominant7, effectiveBass)
                hasMaj3 && hasMaj7 -> return Chord(rootCandidate, ChordType.Major7, effectiveBass)
                hasMin3 && hasMin7 && hasDim5 -> return Chord(rootCandidate, ChordType.Minor7b5, effectiveBass)
                hasMin3 && hasMin7 -> return Chord(rootCandidate, ChordType.Minor7, effectiveBass)
                hasMaj3 && has6 -> return Chord(rootCandidate, ChordType.Major6, effectiveBass)
                hasMin3 && has6 && hasDim5 -> return Chord(rootCandidate, ChordType.Diminished7, effectiveBass)
                hasMin3 && has6 -> return Chord(rootCandidate, ChordType.Minor6, effectiveBass)
                hasMaj3 && hasAug5 -> return Chord(rootCandidate, ChordType.Augmented, effectiveBass)
                hasMin3 && hasDim5 -> return Chord(rootCandidate, ChordType.Diminished, effectiveBass)
                hasMaj3 && has5 -> return Chord(rootCandidate, ChordType.Major, effectiveBass)
                hasMin3 && has5 -> return Chord(rootCandidate, ChordType.Minor, effectiveBass)
            }
        }

        val fallbackType = if (uniquePitchClasses.contains((lowestPc + 3) % 12)) ChordType.Minor else ChordType.Major
        return Chord(lowestPc, fallbackType, lowestPc)
    }
}
