package com.example.domain.models

/**
 * Os 34 Tipos Oficiais de Acordes do One Man Band 10 / Yamaha SFF1 (CASM)
 * Ordem exata de bits (0..33) do ChordMuteMask e SourceChordType extraída do omb.exe (0xD4900..0xD5D00).
 */
enum class ChordType(val displayName: String, val yamahaId: Int = 0) {
    Major("M", 0),                  // 0: Maj (C, E, G)
    Major6("6", 1),                 // 1: 6 (C, E, G, A)
    Major7("M7", 2),                // 2: Maj7 (C, E, G, B) - Padrão CASM
    Major7Sharp11("M7(#11)", 3),    // 3: Maj7(#11) (C, E, F#, G, B)
    Add9("add9", 4),                // 4: add(9) (C, D, E, G)
    Major7_9("M7(9)", 5),           // 5: Maj7(9) (C, D, E, G, B)
    Major6_9("6(9)", 6),            // 6: 6(9) (C, D, E, G, A)
    Augmented("aug", 7),            // 7: aug (C, E, G#)
    Minor("m", 8),                  // 8: m (C, Eb, G)
    Minor6("m6", 9),                // 9: m6 (C, Eb, G, A)
    Minor7("m7", 10),               // 10: m7 (C, Eb, G, Bb)
    Minor7b5("m7b5", 11),           // 11: m7b5 (C, Eb, Gb, Bb)
    MinorAdd9("m(9)", 12),          // 12: madd(9) (C, D, Eb, G)
    Minor7_9("m7(9)", 13),          // 13: m7(9) (C, D, Eb, G, Bb)
    Minor7_11("m7(11)", 14),        // 14: m7(11) (C, Eb, F, G, Bb)
    MinorMaj7("mM7", 15),           // 15: mMaj7 (C, Eb, G, B)
    MinorMaj7_9("mM7(9)", 16),      // 16: mMaj7(9) (C, D, Eb, G, B)
    Diminished("dim", 17),          // 17: dim (C, Eb, Gb)
    Diminished7("dim7", 18),        // 18: dim7 (C, Eb, Gb, A)
    Dominant7("7", 19),             // 19: 7 (C, E, G, Bb)
    Dom7Sus4("7sus4", 20),          // 20: 7sus4 (C, F, G, Bb)
    Dom7b5("7b5", 21),              // 21: 7b5 (C, E, Gb, Bb)
    Major9("9", 22),                // 22: 7(9) (C, D, E, G, Bb)
    Dom7Sharp11("7(#11)", 23),      // 23: 7(#11) (C, E, F#, G, Bb)
    Major13("13", 24),              // 24: 7(13) (C, E, G, A, Bb)
    Dom7b9("7(b9)", 25),            // 25: 7(b9) (C, Db, E, G, Bb)
    Dom7b13("7(b13)", 26),          // 26: 7(b13) (C, E, G, Ab, Bb)
    Dom7Sharp9("7(#9)", 27),        // 27: 7(#9) (C, D#, E, G, Bb)
    Major7Aug("M7aug", 28),         // 28: Maj7aug (C, E, G#, B)
    Dom7Aug("7aug", 29),            // 29: 7aug (C, E, G#, Bb)
    OnePlusEight("1+8", 30),        // 30: 1+8 (C Oitava)
    OnePlusFive("1+5", 31),         // 31: 1+5 (C, G Power Chord)
    Sus4("sus4", 32),               // 32: sus4 (C, F, G)
    Sus2("sus2", 33),               // 33: 1+2+5 (C, D, G sus2)
    Major11("11", 14);              // Compatibilidade com código legado

    companion object {
        fun fromYamahaId(id: Int): ChordType = when (id) {
            0 -> Major
            1 -> Major6
            2 -> Major7
            3 -> Major7Sharp11
            4 -> Add9
            5 -> Major7_9
            6 -> Major6_9
            7 -> Augmented
            8 -> Minor
            9 -> Minor6
            10 -> Minor7
            11 -> Minor7b5
            12 -> MinorAdd9
            13 -> Minor7_9
            14 -> Minor7_11
            15 -> MinorMaj7
            16 -> MinorMaj7_9
            17 -> Diminished
            18 -> Diminished7
            19 -> Dominant7
            20 -> Dom7Sus4
            21 -> Dom7b5
            22 -> Major9
            23 -> Dom7Sharp11
            24 -> Major13
            25 -> Dom7b9
            26 -> Dom7b13
            27 -> Dom7Sharp9
            28 -> Major7Aug
            29 -> Dom7Aug
            30 -> OnePlusEight
            31 -> OnePlusFive
            32 -> Sus4
            33 -> Sus2
            else -> Major7
        }

        fun fromCasmName(name: String): ChordType = when (name.trim().lowercase()) {
            "maj", "m" -> if (name.trim() == "m") Minor else Major
            "maj6", "6" -> Major6
            "maj7", "major7", "m7" -> if (name.trim() == "m7") Minor7 else Major7
            "maj7(#11)" -> Major7Sharp11
            "maj(9)", "add9", "add(9)" -> Add9
            "maj7(9)" -> Major7_9
            "maj6(9)", "6(9)" -> Major6_9
            "aug" -> Augmented
            "min", "minor" -> Minor
            "min6", "m6" -> Minor6
            "min7", "minor7" -> Minor7
            "min7b5", "m7b5" -> Minor7b5
            "min(9)", "madd(9)" -> MinorAdd9
            "min7(9)", "m7(9)" -> Minor7_9
            "min7(11)", "m7(11)" -> Minor7_11
            "minmaj7", "mmaj7" -> MinorMaj7
            "minmaj7(9)", "mmaj7(9)" -> MinorMaj7_9
            "dim" -> Diminished
            "dim7" -> Diminished7
            "7th", "7", "dom7" -> Dominant7
            "7sus4" -> Dom7Sus4
            "7b5" -> Dom7b5
            "7(9)", "9" -> Major9
            "7(#11)" -> Dom7Sharp11
            "7(13)", "13" -> Major13
            "7(b9)" -> Dom7b9
            "7(b13)" -> Dom7b13
            "7(#9)" -> Dom7Sharp9
            "maj7aug" -> Major7Aug
            "7aug" -> Dom7Aug
            "1+8" -> OnePlusEight
            "1+5" -> OnePlusFive
            "sus4" -> Sus4
            "1+2+5", "sus2" -> Sus2
            else -> Major7
        }
    }
}

/**
 * Os Modos de Reconhecimento de Acordes do One Man Band 10 & 11.0 (jmseq.dll)
 */
enum class ChordFingeringMode(val displayName: String, val shortLabel: String) {
    FINGERED_ON_BASS("Fingered on Bass (Slash Chords)", "On Bass"),
    FULL_FINGERED("Full Fingered (Tradicional)", "Fingered"),
    SINGLE_FINGER_YAMAHA("Single Finger Yamaha", "1-Ded YMH"),
    SINGLE_FINGER_ROLAND("Single Finger Roland", "1-Ded ROL"),
    FULL_KEYBOARD("Full Keyboard (Piano 2 Mãos)", "Full Kbd"),
    GUITAR_MODE("Guitar Mode", "Guitar"),
    FREEFORM("Freeform (Notas Exatas 3-4 Dedos)", "Freeform"),
    CHORD_FIXATION_PEDAL("Chord Fixation Pedal", "Fix Pedal")
}

data class Chord(
    val rootKey: Int, // 0 = C, 1 = C#, etc.
    val type: ChordType,
    val bassKey: Int = rootKey,
    val freeformIntervals: List<Int>? = null
) {
    val displayName: String
        get() {
            val rootName = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")[(rootKey % 12 + 12) % 12]
            val normBass = (bassKey % 12 + 12) % 12
            val normRoot = (rootKey % 12 + 12) % 12
            val bassName = if (normBass != normRoot) {
                "/" + arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")[normBass]
            } else {
                ""
            }
            val freeTag = if (!freeformIntervals.isNullOrEmpty()) " [Free]" else ""
            return "$rootName${type.displayName}$bassName$freeTag"
        }
}
