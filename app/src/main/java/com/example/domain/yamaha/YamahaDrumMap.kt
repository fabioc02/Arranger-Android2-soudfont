package com.example.domain.yamaha

import com.example.domain.audio.NativeAudioBridge

/**
 * Mapeamento e Tradução Oficial de Bateria Yamaha XG -> GM (XgDrumSetToGm.sty / One Man Band 10)
 * + Suporte estendido para kits especiais do PSR-S750 / Korg Triton.
 */
object YamahaDrumMap {

    /**
     * Tabela oficial extraída de XgDrumSetToGm.sty (One Man Band 10) + extensões agudas (85..91).
     */
    val defaultTranslationMap: Map<Int, Int> = mapOf(
        // XgDrumSetToGm.sty (13..34)
        13 to 64, // Surdo Mute -> Low Conga (64)
        14 to 48, // Surdo Open -> Hi-Mid Tom (48)
        15 to 62, // Hi Q -> Mute Hi Conga (62)
        16 to 39, // Whip Slap -> Hand Clap (39)
        17 to 69, // Scratch Push -> Cabasa (69)
        18 to 69, // Scratch Pull -> Cabasa (69)
        19 to 62, // Finger Snap -> Mute Hi Conga (62)
        20 to 62, // Click Noise -> Mute Hi Conga (62)
        21 to 37, // Metronome Click -> Side Stick (37)
        22 to 75, // Metronome Bell -> Claves (75)
        23 to 75, // Seq Click L -> Claves (75)
        24 to 75, // Seq Click H -> Claves (75)
        25 to 69, // Brush Tap -> Cabasa (69)
        26 to 46, // Brush Swirl -> Open Hi-Hat (46)
        27 to 42, // Brush Slap -> Closed Hi-Hat (42)
        28 to 46, // Brush Tap Swirl -> Open Hi-Hat (46)
        29 to 46, // Snare Roll -> Open Hi-Hat (46)
        30 to 37, // Castanet -> Side Stick (37)
        31 to 38, // Snare Soft -> Acoustic Snare (38)
        32 to 37, // Sticks -> Side Stick (37)
        33 to 35, // Bass Drum Soft -> Acoustic Bass Drum (35)
        34 to 40, // Open Rim Shot -> Electric Snare (40)

        // XgDrumSetToGm.sty (82..84)
        82 to 70, // Shaker -> Maracas (70)
        83 to 54, // Jingle Bell -> Tambourine (54)
        84 to 58, // Bell Tree -> Vibraslap (58)

        // Extensões de kits eletrônicos (85..91)
        85 to 38, // Snare Hip 1 / Piccolo -> Snare
        86 to 38, // Snare Hip 2 / Snare T8 -> Snare
        87 to 42, // Hi-Hat Closed Break -> Closed Hi-Hat
        88 to 38, // Snare Break 4 -> Snare
        89 to 36, // Kick Blip -> Kick
        90 to 49, // Snare FX / Crash -> Crash Cymbal 1
        91 to 36  // Kick Sustain -> Kick
    )

    /**
     * Resolve a nota de bateria a ser tocada:
     * 1. Se o usuário definiu uma regra manual no VoiceManager, ela tem prioridade total.
     * 2. Se a nota estiver no range XG especial (13..34 ou 82..84), aplica o mapeamento C++ XgDrumSetToGm.sty.
     * 3. Se a nota for padrão GM (35..81), preserva a nota original.
     * 4. Notas fora de 27..87 que não existam na tabela oficial são filtradas (-1) para nunca disparar efeitos sonoros aleatórios!
     */
    fun resolveDrumNote(originalNote: Int, userOverrides: Map<Int, Int>? = null): Int {
        userOverrides?.get(originalNote)?.let { return it }

        if (originalNote in 13..34 || originalNote in 82..84) {
            return NativeAudioBridge.remapXgDrumToGm(originalNote)
        }

        if (originalNote in 35..81) {
            return originalNote
        }

        val mapped = defaultTranslationMap[originalNote]
        if (mapped != null) return mapped

        if (com.example.MidiState.antiWhistleFilterEnabled && (originalNote < 27 || originalNote > 87)) {
            return -1
        }
        return originalNote.coerceIn(35, 81)
    }

    /**
     * Informações de instrumentos do Data List para exibição ao usuário
     */
    fun getInstrumentName(note: Int): String = when (note) {
        35 -> "Acoustic Bass Drum (Bumbo Acústico)"
        36 -> "Bass Drum 1 (Bumbo Principal)"
        37 -> "Side Stick (Aro da Caixa)"
        38 -> "Acoustic Snare (Caixa Acústica)"
        39 -> "Hand Clap (Palmas)"
        40 -> "Electric Snare (Caixa Eletrônica)"
        41 -> "Low Floor Tom (Surdo Grave)"
        42 -> "Closed Hi-Hat (Chimbal Fechado)"
        43 -> "High Floor Tom (Surdo Médio)"
        44 -> "Pedal Hi-Hat (Chimbal Pedal)"
        45 -> "Low Tom (Tom Grave)"
        46 -> "Open Hi-Hat (Chimbal Aberto)"
        47 -> "Low-Mid Tom (Tom Médio)"
        48 -> "Hi-Mid Tom (Tom Agudo)"
        49 -> "Crash Cymbal 1 (Prato de Ataque 1)"
        50 -> "High Tom (Tom Super Agudo)"
        51 -> "Ride Cymbal 1 (Prato de Condução)"
        52 -> "Chinese Cymbal (Prato Chinês)"
        53 -> "Ride Bell (Cúpula do Prato)"
        54 -> "Tambourine (Pandeirola)"
        55 -> "Splash Cymbal (Prato Splash)"
        56 -> "Cowbell (Caneca)"
        57 -> "Crash Cymbal 2 (Prato de Ataque 2)"
        58 -> "Vibraslap"
        59 -> "Ride Cymbal 2 (Condução 2)"
        60 -> "Hi Bongo"
        61 -> "Low Bongo"
        62 -> "Mute Hi Conga"
        63 -> "Open Hi Conga"
        64 -> "Low Conga"
        65 -> "High Timbale"
        66 -> "Low Timbale"
        67 -> "High Agogo"
        68 -> "Low Agogo"
        69 -> "Cabasa"
        70 -> "Maracas"
        71 -> "Short Whistle"
        72 -> "Long Whistle"
        73 -> "Short Guiro"
        74 -> "Long Guiro"
        75 -> "Claves"
        76 -> "Hi Wood Block"
        77 -> "Low Wood Block"
        78 -> "Mute Cuica"
        79 -> "Open Cuica"
        80 -> "Mute Triangle"
        81 -> "Open Triangle"
        82 -> "Shaker (XG -> Maracas)"
        83 -> "Jingle Bell (XG -> Tambourine)"
        84 -> "Bell Tree (XG -> Vibraslap)"
        else -> "Percussão Especial (Nota $note)"
    }
}
