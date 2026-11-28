package com.example.domain.chord

import com.example.domain.models.ChordType

/**
 * Tabela oficial dos 34 tipos de acordes Yamaha SFF1 / One Man Band 10 (0x00..0x21).
 */
object ChordTables {
    val chordIntervals: Map<ChordType, List<Int>> = mapOf(
        ChordType.Major to listOf(0, 4, 7),               // 0: Maj
        ChordType.Major6 to listOf(0, 4, 7, 9),           // 1: 6
        ChordType.Major7 to listOf(0, 4, 7, 11),          // 2: Maj7
        ChordType.Major7Sharp11 to listOf(0, 4, 6, 7, 11),// 3: Maj7(#11)
        ChordType.Add9 to listOf(0, 2, 4, 7),             // 4: add(9)
        ChordType.Major7_9 to listOf(0, 2, 4, 7, 11),     // 5: Maj7(9)
        ChordType.Major6_9 to listOf(0, 2, 4, 7, 9),      // 6: 6(9)
        ChordType.Augmented to listOf(0, 4, 8),           // 7: aug
        ChordType.Minor to listOf(0, 3, 7),               // 8: m
        ChordType.Minor6 to listOf(0, 3, 7, 9),           // 9: m6
        ChordType.Minor7 to listOf(0, 3, 7, 10),          // 10: m7
        ChordType.Minor7b5 to listOf(0, 3, 6, 10),        // 11: m7b5
        ChordType.MinorAdd9 to listOf(0, 2, 3, 7),        // 12: madd(9)
        ChordType.Minor7_9 to listOf(0, 2, 3, 7, 10),     // 13: m7(9)
        ChordType.Minor7_11 to listOf(0, 3, 5, 7, 10),    // 14: m7(11)
        ChordType.MinorMaj7 to listOf(0, 3, 7, 11),       // 15: mMaj7
        ChordType.MinorMaj7_9 to listOf(0, 2, 3, 7, 11),  // 16: mMaj7(9)
        ChordType.Diminished to listOf(0, 3, 6),          // 17: dim
        ChordType.Diminished7 to listOf(0, 3, 6, 9),      // 18: dim7
        ChordType.Dominant7 to listOf(0, 4, 7, 10),       // 19: 7
        ChordType.Dom7Sus4 to listOf(0, 5, 7, 10),        // 20: 7sus4
        ChordType.Dom7b5 to listOf(0, 4, 6, 10),          // 21: 7b5
        ChordType.Major9 to listOf(0, 2, 4, 7, 10),       // 22: 7(9)
        ChordType.Dom7Sharp11 to listOf(0, 4, 6, 7, 10),  // 23: 7(#11)
        ChordType.Major13 to listOf(0, 4, 7, 9, 10),      // 24: 7(13)
        ChordType.Dom7b9 to listOf(0, 1, 4, 7, 10),       // 25: 7(b9)
        ChordType.Dom7b13 to listOf(0, 4, 7, 8, 10),      // 26: 7(b13)
        ChordType.Dom7Sharp9 to listOf(0, 3, 4, 7, 10),   // 27: 7(#9)
        ChordType.Major7Aug to listOf(0, 4, 8, 11),       // 28: Maj7aug
        ChordType.Dom7Aug to listOf(0, 4, 8, 10),         // 29: 7aug
        ChordType.OnePlusEight to listOf(0),              // 30: 1+8
        ChordType.OnePlusFive to listOf(0, 7),            // 31: 1+5
        ChordType.Sus4 to listOf(0, 5, 7),                // 32: sus4
        ChordType.Sus2 to listOf(0, 2, 7),                // 33: 1+2+5 (sus2)
        ChordType.Major11 to listOf(0, 4, 7, 10, 14, 17)
    )

    fun getIntervals(type: ChordType): List<Int> {
        return chordIntervals[type] ?: listOf(0, 4, 7)
    }
}
