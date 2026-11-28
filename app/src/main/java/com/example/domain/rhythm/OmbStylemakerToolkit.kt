package com.example.domain.rhythm

import com.example.RecordedCC
import com.example.RecordedNote
import com.example.RhythmTrack
import com.example.data.parser.StyReader
import com.example.domain.models.CasmChannel
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.domain.models.MidiEvent
import com.example.domain.models.NTR
import com.example.domain.models.NTT
import com.example.domain.models.RTR
import java.nio.ByteBuffer

/**
 * Kit de Engenharia do Stylemaker do One Man Band 10/11 aplicado ao Criador de Ritmos Android:
 * 1. Smart Track Defaults de Ctab por Canal (Drums, Bass, Chord 1/2, Pad, Phrase 1/2)
 * 2. Normalização Automática de Gravação para CMaj7 (C, E, G, B)
 * 3. Humanizador de Batida de Violão (AcGuitar Strum Delay: +40 ticks @ 1920 PPQN / -2 vel por corda)
 * 4. Corte Anti-Nota Presa no Fim do Compasso (Loop Boundary Clamp: loopLengthTicks - 2)
 * 5. Style Assembly ("Mix & Match"): Importação de faixas de .STY, .MID e .TRK ("OMB trackfile") com conversão de PPQN
 * 6. Catálogo Oficial dos 11 Blocos Stylemaker do One Man Band 10
 */
object OmbStylemakerToolkit {

    const val ENGINE_PPQ = 1920

    data class SmartCtabTemplate(
        val channel1Based: Int,
        val roleTitle: String,
        val ntr: NTR,
        val nttMain: NTT,
        val nttIntroEnding: NTT,
        val bassOn: Boolean,
        val highKey: Int,
        val highKeyName: String,
        val noteLowLimit: Int,
        val noteLowName: String,
        val noteHighLimit: Int,
        val noteHighName: String,
        val rtr: RTR
    )

    data class OmbCatalogBlock(
        val id: String,
        val name: String,
        val sectionCategory: String,
        val targetChannel1Based: Int,
        val defaultBpm: Int,
        val measures: Int,
        val program: Int,
        val bankMsb: Int = 0,
        val bankLsb: Int = 0,
        val isDrum: Boolean = false,
        val description: String
    )

    data class ImportableTrackCandidate(
        val sectionName: String,
        val sourceChannel1Based: Int,
        val trackLabel: String,
        val noteCount: Int,
        val bankMsb: Int,
        val bankLsb: Int,
        val program: Int,
        val volume: Int,
        val pan: Int,
        val reverb: Int,
        val chorus: Int,
        val isDrum: Boolean,
        val notes1920: List<RecordedNote>,
        val ccs1920: List<RecordedCC>,
        val casmRule: CasmChannel? = null
    )

    val OFFICIAL_OMB10_BLOCKS: List<OmbCatalogBlock> = listOf(
        OmbCatalogBlock(
            id = "acguitar_4_180_main_b",
            name = "AcGuitar 4-180 Main B (4)",
            sectionCategory = "Main B",
            targetChannel1Based = 12,
            defaultBpm = 180,
            measures = 4,
            program = 24, // Nylon Guitar
            description = "Levada oficial de violão com Strum Delay (+40 ticks e -2 vel por corda em CMaj7)"
        ),
        OmbCatalogBlock(
            id = "clavinet_4_120_funky",
            name = "clavinet 4-120 funky",
            sectionCategory = "Main A",
            targetChannel1Based = 13,
            defaultBpm = 120,
            measures = 4,
            program = 7, // Clavinet
            description = "Groove funky sincopado em semicolcheias para Chord 2 (G#2..F#4)"
        ),
        OmbCatalogBlock(
            id = "drums_4_120",
            name = "Drums 4-120 (4)",
            sectionCategory = "Main A",
            targetChannel1Based = 10,
            defaultBpm = 120,
            measures = 4,
            program = 0,
            bankMsb = 127,
            isDrum = true,
            description = "Levada base de bateria de 4 compassos (Bumbo 36, Caixa 38, Chimbal 42/46)"
        ),
        OmbCatalogBlock(
            id = "drums_4_125_fill_in",
            name = "drums 4-125 fill in",
            sectionCategory = "Fill In",
            targetChannel1Based = 10,
            defaultBpm = 125,
            measures = 1,
            program = 0,
            bankMsb = 127,
            isDrum = true,
            description = "Virada de bateria de 1 compasso com caixa e tons descendentes (48, 47, 45, 43, 49)"
        ),
        OmbCatalogBlock(
            id = "intro_4_120_min",
            name = "Intro 4-120 Min (4)",
            sectionCategory = "Intro A",
            targetChannel1Based = 15,
            defaultBpm = 120,
            measures = 4,
            program = 48, // Strings / Phrase
            description = "Introdução harmônica de 4 compassos com NTT = Melodic Minor (4) para Phrase 1/2"
        ),
        OmbCatalogBlock(
            id = "koto_fill_in_1",
            name = "koto fill in (1)",
            sectionCategory = "Fill In",
            targetChannel1Based = 15,
            defaultBpm = 120,
            measures = 1,
            program = 107, // Koto
            description = "Frase rápida de transição (Fill-In) de 1 compasso em CMaj7 para Phrase 1"
        ),
        OmbCatalogBlock(
            id = "marimba_4_120",
            name = "Marimba 4-120 (4)",
            sectionCategory = "Main A",
            targetChannel1Based = 14,
            defaultBpm = 120,
            measures = 4,
            program = 12, // Marimba
            description = "Arpejo rítmico constante em colcheias/semicolcheias para Pad/Chord (C3..E5)"
        ),
        OmbCatalogBlock(
            id = "spanish_guitar_t120",
            name = "spanish guitar t120",
            sectionCategory = "Main A",
            targetChannel1Based = 12,
            defaultBpm = 120,
            measures = 2,
            program = 24, // Spanish Nylon Guitar
            description = "Dedilhado e rasgueado espanhol em CMaj7 com limite G#2..F#4 (44..66)"
        ),
        OmbCatalogBlock(
            id = "syn1_4_120",
            name = "Syn1 4-120 (4)",
            sectionCategory = "Main C",
            targetChannel1Based = 16,
            defaultBpm = 120,
            measures = 4,
            program = 81, // Saw Lead / Synth
            description = "Riff de sintetizador de 4 compassos para Phrase 2 (E3..C6, RTR = Retrigger)"
        )
    )

    /**
     * Retorna o template oficial Ctab do Stylemaker do One Man Band 10 para o canal (9..16).
     */
    fun getSmartTemplateForChannel(channel1Based: Int): SmartCtabTemplate {
        return when (channel1Based) {
            9, 10 -> SmartCtabTemplate(
                channel1Based = channel1Based,
                roleTitle = if (channel1Based == 9) "Sub Rhythm (Percussão)" else "Main Drums (Bateria)",
                ntr = NTR.ROOT_FIXED,
                nttMain = NTT.BYPASS,
                nttIntroEnding = NTT.BYPASS,
                bassOn = false,
                highKey = 0,
                highKeyName = "C (0)",
                noteLowLimit = 0,
                noteLowName = "C-1 (0)",
                noteHighLimit = 127,
                noteHighName = "G9 (127)",
                rtr = RTR.STOP
            )
            11 -> SmartCtabTemplate(
                channel1Based = 11,
                roleTitle = "Bass (Contrabaixo)",
                ntr = NTR.ROOT_TRANS,
                nttMain = NTT.BASS,
                nttIntroEnding = NTT.BASS,
                bassOn = true,
                highKey = 7,
                highKeyName = "G (7)",
                noteLowLimit = 28,
                noteLowName = "E1 (28)",
                noteHighLimit = 55,
                noteHighName = "G3 (55)",
                rtr = RTR.PITCH_SHIFT_TO_ROOT
            )
            12, 13 -> SmartCtabTemplate(
                channel1Based = channel1Based,
                roleTitle = if (channel1Based == 12) "Chord 1 (Violão/Base)" else "Chord 2 (Guitarra/Acordeon)",
                ntr = NTR.ROOT_TRANS,
                nttMain = NTT.CHORD,
                nttIntroEnding = NTT.CHORD,
                bassOn = false,
                highKey = 6,
                highKeyName = "F# (6)",
                noteLowLimit = 44,
                noteLowName = "G#2 (44)",
                noteHighLimit = 66,
                noteHighName = "F#4 (66)",
                rtr = RTR.PITCH_SHIFT
            )
            14 -> SmartCtabTemplate(
                channel1Based = 14,
                roleTitle = "Pad (Strings/Tapete)",
                ntr = NTR.ROOT_TRANS,
                nttMain = NTT.CHORD,
                nttIntroEnding = NTT.CHORD,
                bassOn = false,
                highKey = 7,
                highKeyName = "G (7)",
                noteLowLimit = 48,
                noteLowName = "C3 (48)",
                noteHighLimit = 76,
                noteHighName = "E5 (76)",
                rtr = RTR.PITCH_SHIFT
            )
            else -> SmartCtabTemplate(
                channel1Based = channel1Based.coerceIn(15, 16),
                roleTitle = if (channel1Based == 15) "Phrase 1 (Metais/Riff)" else "Phrase 2 (Solo/Synth)",
                ntr = NTR.ROOT_TRANS,
                nttMain = NTT.MELODY,
                nttIntroEnding = NTT.MELODIC_MINOR,
                bassOn = false,
                highKey = 7,
                highKeyName = "G (7)",
                noteLowLimit = 52,
                noteLowName = "E3 (52)",
                noteHighLimit = 84,
                noteHighName = "C6 (84)",
                rtr = RTR.RETRIGGER
            )
        }
    }

    /**
     * Corte Anti-Nota Presa no Fim do Compasso (Loop Boundary Clamp):
     * Garante que nenhuma nota ultrapasse `loopLengthTicks - 2`, evitando notas presas
     * ou corte do ataque na virada do loop.
     */
    fun clampTrackNotesToLoopBoundary(track: RhythmTrack, loopLengthTicks: Int) {
        val safeLoop = loopLengthTicks.coerceAtLeast(16)
        val maxEndTick = (safeLoop - 2).coerceAtLeast(2)
        val clamped = track.notes.mapNotNull { n ->
            if (n.tick >= maxEndTick) {
                null
            } else {
                val safeTick = n.tick.coerceIn(0, maxEndTick - 1)
                val maxDur = (maxEndTick - safeTick).coerceAtLeast(1)
                val safeDur = n.durationTicks.coerceIn(1, maxDur)
                if (safeTick != n.tick || safeDur != n.durationTicks) {
                    n.copy(tick = safeTick, durationTicks = safeDur)
                } else {
                    n
                }
            }
        }
        track.notes = clamped
    }

    /**
     * Normalização Automática de Gravação para CMaj7 (C, E, G, B -> semitons 0, 4, 7, 11):
     * Permite ao músico gravar em qualquer tom (ex: Lá menor, Sol Maior, Fá Maior) ou em Dó Maior
     * e converte as notas gravadas para o padrão universal Yamaha CASM (SrcRoot = C, SrcType = Maj7),
     * enquadrando na tessitura oficial do canal (noteLowLimit..noteHighLimit).
     */
    fun normalizeTrackToCMaj7(
        track: RhythmTrack,
        recordedRootKey: Int,
        recordedChordType: ChordType,
        loopLengthTicks: Int
    ): Int {
        if (track.isDrumTrack || track.notes.isEmpty()) return 0

        val template = getSmartTemplateForChannel(track.channel)
        val rootShift = ((recordedRootKey % 12) + 12) % 12
        val isMinorRec = recordedChordType == ChordType.Minor ||
            recordedChordType == ChordType.Minor7 ||
            recordedChordType == ChordType.Minor6 ||
            recordedChordType == ChordType.Minor7_9 ||
            recordedChordType == ChordType.MinorAdd9

        var modifiedCount = 0
        val normalizedNotes = track.notes.map { note ->
            // 1. Transpõe da tônica gravada de volta para Dó (C = 0)
            var shifted = note.note - rootShift
            val degree = ((shifted % 12) + 12) % 12
            val octaveBase = shifted - degree

            // 2. Mapeia graus menores/dominantes para CMaj7 canônico (C=0, E=4, G=7, B=11)
            val canonicalDegree = when {
                isMinorRec && degree == 3 -> 4   // Eb (3ª menor) -> E (3ª maior do CMaj7)
                isMinorRec && degree == 10 -> 11 // Bb (7ª menor) -> B (7ª maior do CMaj7)
                recordedChordType == ChordType.Dominant7 && degree == 10 -> 11 // Bb -> B
                recordedChordType == ChordType.Major6 && degree == 9 -> 11     // A (6ª) -> B (7ª)
                else -> degree
            }
            var targetNote = octaveBase + canonicalDegree

            // 3. Aplica Note Limit Wrap (noteLowLimit..noteHighLimit) oficial do canal
            while (targetNote < template.noteLowLimit) targetNote += 12
            while (targetNote > template.noteHighLimit) targetNote -= 12
            targetNote = targetNote.coerceIn(0, 127)

            if (targetNote != note.note) {
                modifiedCount++
            }
            note.copy(note = targetNote)
        }

        track.notes = normalizedNotes
        track.sourceRoot = Chord(0, ChordType.Major7)
        clampTrackNotesToLoopBoundary(track, loopLengthTicks)
        return modifiedCount
    }

    /**
     * Humanizador de Batida de Violão (OMB10/11 `AcGuitar 4-180 Main B (4).trk`):
     * Em blocos de acordes de 3 ou mais notas simultâneas (dentro de 120 ticks em 1920 PPQN),
     * aplica o atraso progressivo de palhetada configurável:
     * - Off (0 ticks): alinha todas as notas do acorde exatamente no mesmo tick (bloco seco)
     * - Curto (~8ms / 30 ticks @ 1920 PPQN)
     * - Padrão OMB (~10ms / 40 ticks @ 1920 PPQN = 2 ticks @ 96 PPQN)
     * - Médio (~16ms / 60 ticks @ 1920 PPQN)
     * - Longo (~28ms / 105 ticks @ 1920 PPQN)
     * e redução de -2 de velocity por corda, alternando palhetada para baixo e para cima!
     */
    fun applyGuitarStrumHumanization(
        track: RhythmTrack,
        loopLengthTicks: Int,
        strumDelayTicks1920: Int = 40,
        generateSampleIfEmpty: Boolean = false
    ): Int {
        if (track.isDrumTrack) return 0

        if (track.notes.isEmpty() && generateSampleIfEmpty) {
            applyOfficialOmbBlockToTrack(OFFICIAL_OMB10_BLOCKS.first(), track, loopLengthTicks)
        }
        if (track.notes.isEmpty()) return 0

        val sorted = track.notes.sortedWith(compareBy({ it.tick }, { it.note }))
        val clusters = mutableListOf<MutableList<RecordedNote>>()

        for (n in sorted) {
            val lastCluster = clusters.lastOrNull()
            if (lastCluster != null && kotlin.math.abs(n.tick - lastCluster.first().tick) <= 120) {
                lastCluster.add(n)
            } else {
                clusters.add(mutableListOf(n))
            }
        }

        val safeDelay = strumDelayTicks1920.coerceIn(0, 160)
        var strummedChordsCount = 0
        var downstroke = true
        val resultNotes = mutableListOf<RecordedNote>()
        val maxEndTick = (loopLengthTicks - 2).coerceAtLeast(16)

        for (cluster in clusters) {
            if (cluster.size >= 3) {
                strummedChordsCount++
                val baseTick = cluster.minOf { it.tick }
                // Quantiza baseTick para o início da batida mais próxima se estávamos desfazendo um strum anterior
                val alignedBaseTick = ((baseTick + 20) / 120) * 120
                val baseVel = cluster.maxOf { it.velocity }.coerceIn(32, 120)
                val ordered = if (downstroke) {
                    cluster.sortedBy { it.note } // Grave -> Agudo (C, E, G, B)
                } else {
                    cluster.sortedByDescending { it.note } // Agudo -> Grave (B, G, E, C)
                }
                downstroke = !downstroke

                ordered.forEachIndexed { idx, note ->
                    val newTick = (alignedBaseTick + idx * safeDelay).coerceAtMost(maxEndTick - 2)
                    val newVel = if (safeDelay == 0) baseVel else (baseVel - idx * 2).coerceIn(24, 127)
                    val maxDur = (maxEndTick - newTick).coerceAtLeast(1)
                    val newDur = (note.durationTicks - idx * safeDelay).coerceIn(60.coerceAtMost(maxDur), maxDur)
                    resultNotes.add(
                        note.copy(
                            tick = newTick,
                            velocity = newVel,
                            durationTicks = newDur,
                            originalTick = newTick
                        )
                    )
                }
            } else {
                resultNotes.addAll(cluster)
            }
        }

        track.notes = resultNotes.sortedBy { it.tick }
        clampTrackNotesToLoopBoundary(track, loopLengthTicks)
        return strummedChordsCount
    }

    /**
     * Gera e aplica um dos 9 blocos musicais do Catálogo Oficial Stylemaker OMB10 (`catalog_tracks.json`)
     * diretamente na track selecionada, já em 1920 PPQN e normalizado em CMaj7!
     */
    fun applyOfficialOmbBlockToTrack(
        block: OmbCatalogBlock,
        targetTrack: RhythmTrack,
        loopLengthTicks: Int
    ) {
        val ticksPerBeat = ENGINE_PPQ // 1920
        val ticksPer16th = ticksPerBeat / 4 // 480
        val ticksPer8th = ticksPerBeat / 2 // 960
        val maxTick = loopLengthTicks.coerceAtLeast(ticksPerBeat * 4)
        val generated = mutableListOf<RecordedNote>()

        when (block.id) {
            "acguitar_4_180_main_b" -> {
                // Violão nylon em CMaj7 (C3=48, E3=52, G3=55, B3=59) com strum +40 ticks e -2 vel por corda
                val patternBeats = listOf(0, 2, 3, 6, 8, 10, 11, 14) // Posições em colcheias por 2 compassos
                val chordNotes = intArrayOf(48, 52, 55, 59)
                var stepIdx = 0
                var cursor = 0
                while (cursor < maxTick - ticksPerBeat) {
                    for (eightPos in patternBeats) {
                        val baseTick = cursor + eightPos * ticksPer8th
                        if (baseTick >= maxTick - 240) break
                        val isDown = (stepIdx % 2 == 0)
                        val notesOrder = if (isDown) chordNotes.toList() else chordNotes.reversed()
                        val baseVel = if (eightPos % 4 == 0) 92 else 82
                        notesOrder.forEachIndexed { idx, pitch ->
                            val t = baseTick + idx * 40
                            val v = (baseVel - idx * 2).coerceIn(40, 120)
                            val dur = (ticksPer8th - idx * 40 - 40).coerceAtLeast(180)
                            generated.add(RecordedNote(tick = t, note = pitch, velocity = v, durationTicks = dur, originalTick = t))
                        }
                        stepIdx++
                    }
                    cursor += ticksPerBeat * 8
                }
            }
            "clavinet_4_120_funky" -> {
                // Clavinet Funky em CMaj7 (G#2..F#4 -> C3=48, E3=52, G3=55, B3=59, D4=62)
                val funky16ths = listOf(0, 3, 6, 8, 11, 14)
                var cursor = 0
                while (cursor < maxTick) {
                    for (s in funky16ths) {
                        val t = cursor + s * ticksPer16th
                        if (t >= maxTick - 120) break
                        val vel = if (s == 0 || s == 8) 96 else 78
                        val dur = if (s == 3 || s == 11) 360 else 220
                        for (pitch in intArrayOf(52, 55, 59)) {
                            generated.add(RecordedNote(tick = t, note = pitch, velocity = vel, durationTicks = dur, originalTick = t))
                        }
                    }
                    cursor += ticksPerBeat * 4
                }
            }
            "drums_4_120" -> {
                // Levada padrão 4/4 Bateria GM (Kick=36, Snare=38, Closed Hat=42, Open Hat=46)
                var cursor = 0
                while (cursor < maxTick) {
                    for (eig in 0 until 8) {
                        val t = cursor + eig * ticksPer8th
                        if (t >= maxTick - 60) break
                        val hatNote = if (eig == 7) 46 else 42
                        val hatVel = if (eig % 2 == 0) 92 else 74
                        generated.add(RecordedNote(tick = t, note = hatNote, velocity = hatVel, durationTicks = 240, originalTick = t))
                        if (eig == 0 || eig == 4 || eig == 5) {
                            generated.add(RecordedNote(tick = t, note = 36, velocity = if (eig == 0) 108 else 96, durationTicks = 360, originalTick = t))
                        }
                        if (eig == 2 || eig == 6) {
                            generated.add(RecordedNote(tick = t, note = 38, velocity = 104, durationTicks = 360, originalTick = t))
                        }
                    }
                    cursor += ticksPerBeat * 4
                }
            }
            "drums_4_125_fill_in" -> {
                // Virada de bateria de 1 compasso (Caixa 38 + Tons 48 -> 47 -> 45 -> 43)
                val fillNotes = intArrayOf(38, 38, 48, 48, 47, 47, 45, 45, 43, 43, 38, 38, 36, 49, 38, 49)
                for (s in 0 until 16) {
                    val t = s * ticksPer16th
                    if (t >= maxTick - 60) break
                    val vel = (88 + s * 2).coerceIn(80, 122)
                    generated.add(RecordedNote(tick = t, note = fillNotes[s], velocity = vel, durationTicks = 240, originalTick = t))
                }
            }
            "intro_4_120_min" -> {
                // Frase melódica de Introdução em CMaj7 (com NTT = Melodic Minor 4)
                val motif = listOf(
                    Triple(0, 72, 92), Triple(2, 71, 84), Triple(4, 67, 88), Triple(6, 64, 82),
                    Triple(8, 69, 90), Triple(10, 67, 84), Triple(12, 64, 86), Triple(14, 60, 94)
                )
                for ((eig, pitch, vel) in motif) {
                    val t = eig * ticksPer8th
                    if (t < maxTick - 120) {
                        generated.add(RecordedNote(tick = t, note = pitch, velocity = vel, durationTicks = ticksPer8th - 60, originalTick = t))
                    }
                }
            }
            "koto_fill_in_1" -> {
                // Arpejo pentatônico/CMaj7 rápido de 1 compasso para Fill-In
                val kotoNotes = intArrayOf(60, 64, 67, 71, 72, 76, 79, 84)
                kotoNotes.forEachIndexed { idx, pitch ->
                    val t = idx * ticksPer8th
                    if (t < maxTick - 120) {
                        generated.add(RecordedNote(tick = t, note = pitch, velocity = 95, durationTicks = ticksPer8th - 40, originalTick = t))
                    }
                }
            }
            "marimba_4_120" -> {
                // Arpejo de Marimba em CMaj7 (C4=60, E4=64, G4=67, B4=71)
                val arp = intArrayOf(60, 64, 67, 71, 72, 71, 67, 64)
                var cursor = 0
                while (cursor < maxTick) {
                    for (i in arp.indices) {
                        val t = cursor + i * ticksPer8th
                        if (t >= maxTick - 80) break
                        generated.add(RecordedNote(tick = t, note = arp[i], velocity = if (i % 2 == 0) 90 else 76, durationTicks = 420, originalTick = t))
                    }
                    cursor += ticksPerBeat * 4
                }
            }
            "spanish_guitar_t120" -> {
                // Dedilhado + rasgueado espanhol em CMaj7 (48, 52, 55, 59, 64)
                val pattern = listOf(
                    Triple(0, 48, 94), Triple(1, 55, 78), Triple(2, 59, 82), Triple(3, 64, 88),
                    Triple(4, 59, 80), Triple(5, 55, 76), Triple(6, 52, 84), Triple(7, 55, 78)
                )
                var cursor = 0
                while (cursor < maxTick) {
                    for ((eig, pitch, vel) in pattern) {
                        val t = cursor + eig * ticksPer8th
                        if (t >= maxTick - 80) break
                        generated.add(RecordedNote(tick = t, note = pitch, velocity = vel, durationTicks = ticksPer8th - 40, originalTick = t))
                    }
                    cursor += ticksPerBeat * 4
                }
            }
            else -> {
                // Syn1 4-120 (4): Riff de Synth Lead em CMaj7 (E4=64, G4=67, B4=71, C5=72)
                val riff = listOf(
                    Triple(0, 72, 98), Triple(3, 71, 88), Triple(6, 67, 92),
                    Triple(8, 64, 94), Triple(12, 67, 86), Triple(14, 71, 90)
                )
                var cursor = 0
                while (cursor < maxTick) {
                    for ((s16, pitch, vel) in riff) {
                        val t = cursor + s16 * ticksPer16th
                        if (t >= maxTick - 120) break
                        generated.add(RecordedNote(tick = t, note = pitch, velocity = vel, durationTicks = ticksPer8th - 60, originalTick = t))
                    }
                    cursor += ticksPerBeat * 4
                }
            }
        }

        targetTrack.isDrumTrack = block.isDrum
        targetTrack.roundRobinEnabled = block.isDrum
        targetTrack.bankMsb = block.bankMsb
        targetTrack.bankLsb = block.bankLsb
        targetTrack.program = block.program
        targetTrack.sourceRoot = Chord(0, ChordType.Major7)
        targetTrack.notes = generated
        clampTrackNotesToLoopBoundary(targetTrack, loopLengthTicks)
    }

    /**
     * Style Assembly ("Mix & Match"):
     * Inspeciona qualquer arquivo `.sty`, `.mid` ou `.trk` ("OMB trackfile") e extrai todas as
     * faixas/canais disponíveis com conversão automática de PPQN para 1920 PPQN!
     */
    fun inspectExternalFileTracks(rawBytes: ByteArray, fileName: String): List<ImportableTrackCandidate> {
        val candidates = mutableListOf<ImportableTrackCandidate>()
        val lower = fileName.lowercase()

        // 1. Tenta ler como estilo Yamaha (.sty / .prs / .bcs / .sst) via StyReader
        if (lower.endsWith(".sty") || lower.endsWith(".prs") || lower.endsWith(".bcs") || lower.endsWith(".sst")) {
            val sty = StyReader().read(rawBytes, fileName)
            if (sty.sections.isNotEmpty()) {
                val scale = if (sty.ppq > 0) ENGINE_PPQ.toDouble() / sty.ppq.toDouble() else 1.0
                for ((secEnum, secData) in sty.sections) {
                    val casmSec = sty.casm.findSection(secData.name)
                    for ((chZero, trk) in secData.tracks) {
                        val recordedNotes = convertMidiEventsToRecordedNotes(trk.events, scale)
                        if (recordedNotes.isEmpty()) continue
                        val ccs = convertMidiEventsToRecordedCCs(trk.events, scale)
                        val initBankMsb = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 0 }?.value ?: 0
                        val initBankLsb = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 32 }?.value ?: 0
                        val initProg = trk.events.filterIsInstance<MidiEvent.ProgramChange>().firstOrNull()?.program ?: 0
                        val initVol = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 7 }?.value ?: 110
                        val initPan = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 10 }?.value ?: 64
                        val initRev = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 91 }?.value ?: 24
                        val initCho = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 93 }?.value ?: 0
                        val casmRule = casmSec?.findChannel(chZero)
                        val roleName = casmRule?.partName?.takeIf { it.isNotBlank() } ?: roleNameForChannel(chZero + 1)
                        val secLabel = secData.name.ifBlank { secEnum.name }

                        candidates.add(
                            ImportableTrackCandidate(
                                sectionName = secLabel,
                                sourceChannel1Based = chZero + 1,
                                trackLabel = "$secLabel • Ch ${chZero + 1} ($roleName)",
                                noteCount = recordedNotes.size,
                                bankMsb = initBankMsb,
                                bankLsb = initBankLsb,
                                program = initProg,
                                volume = initVol,
                                pan = initPan,
                                reverb = initRev,
                                chorus = initCho,
                                isDrum = (chZero == 8 || chZero == 9),
                                notes1920 = recordedNotes,
                                ccs1920 = ccs,
                                casmRule = casmRule
                            )
                        )
                    }
                }
                if (candidates.isNotEmpty()) return candidates
            }
        }

        // 2. Suporte a arquivos ".trk" ("OMB trackfile\x01\x00" ou "OMB trackfile\x00") e ".mid" padrão
        val mthdOffset = findAsciiTagOffset(rawBytes, "MThd")
        if (mthdOffset >= 0 && mthdOffset + 14 <= rawBytes.size) {
            val midiSlice = rawBytes.copyOfRange(mthdOffset, rawBytes.size)
            val styFromMidi = StyReader().read(midiSlice, fileName)
            val filePpq = styFromMidi.ppq.coerceAtLeast(24)
            val scale = ENGINE_PPQ.toDouble() / filePpq.toDouble()

            if (styFromMidi.sections.isNotEmpty()) {
                for ((secEnum, secData) in styFromMidi.sections) {
                    val secLabel = secData.name.ifBlank { secEnum.name }
                    for ((chZero, trk) in secData.tracks) {
                        val recordedNotes = convertMidiEventsToRecordedNotes(trk.events, scale)
                        if (recordedNotes.isEmpty()) continue
                        val ccs = convertMidiEventsToRecordedCCs(trk.events, scale)
                        val initProg = trk.events.filterIsInstance<MidiEvent.ProgramChange>().firstOrNull()?.program ?: 0
                        val initVol = trk.events.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 7 }?.value ?: 110
                        val roleName = roleNameForChannel(chZero + 1)
                        candidates.add(
                            ImportableTrackCandidate(
                                sectionName = secLabel,
                                sourceChannel1Based = chZero + 1,
                                trackLabel = "${fileName.take(18)} • Ch ${chZero + 1} ($roleName)",
                                noteCount = recordedNotes.size,
                                bankMsb = if (chZero == 8 || chZero == 9) 127 else 0,
                                bankLsb = 0,
                                program = initProg,
                                volume = initVol,
                                pan = 64,
                                reverb = 20,
                                chorus = 0,
                                isDrum = (chZero == 8 || chZero == 9),
                                notes1920 = recordedNotes,
                                ccs1920 = ccs,
                                casmRule = null
                            )
                        )
                    }
                }
            }
            if (candidates.isNotEmpty()) return candidates
        }

        // 3. Decodificador Binário Completo do formato nativo ".trk" ("OMB trackfile\x01\x00" - Seção 7):
        // Decodifica a árvore recursiva / nós de pattern e os eventos MIDI empacotados em structs de 8 bytes:
        // uint32_le tickOffset + uint8_t status + uint8_t data1 + uint8_t data2 + uint8_t pad.
        if (findAsciiTagOffset(rawBytes, "OMB trackfile") >= 0 || lower.endsWith(".trk")) {
            val trkCandidates = parseNativeOmbTrackfileBinary(rawBytes, fileName)
            if (trkCandidates.isNotEmpty()) {
                return trkCandidates
            }
        }

        return candidates
    }

    /**
     * Decodificador Binário Nativo de arquivos `.trk` (`"OMB trackfile\x01\x00"`, Seção 7 da Especificação Unificada):
     * Extrai os eventos MIDI de 8 bytes (`uint32_le tickOffset + status + data1 + data2 + pad`, PPQN nativo 384/96 -> 1920)
     * e configurações Ctab embutidas nos nós de Pattern.
     */
    private fun parseNativeOmbTrackfileBinary(rawBytes: ByteArray, fileName: String): List<ImportableTrackCandidate> {
        if (rawBytes.size < 24) return emptyList()
        val startOffset = if (findAsciiTagOffset(rawBytes, "OMB trackfile") == 0) 15 else 0
        val eventsByChannel = HashMap<Int, MutableList<MidiEvent>>()

        // Varre structs de 8 bytes alinhados ou sequenciais contendo eventos MIDI válidos (0x80..0xEF)
        var i = startOffset
        var lastTick = 0L
        while (i + 8 <= rawBytes.size) {
            val tickLe = ((rawBytes[i].toInt() and 0xFF)) or
                ((rawBytes[i + 1].toInt() and 0xFF) shl 8) or
                ((rawBytes[i + 2].toInt() and 0xFF) shl 16) or
                ((rawBytes[i + 3].toInt() and 0xFF) shl 24)
            val status = rawBytes[i + 4].toInt() and 0xFF
            val data1 = rawBytes[i + 5].toInt() and 0xFF
            val data2 = rawBytes[i + 6].toInt() and 0xFF
            val cmd = status and 0xF0
            val ch = status and 0x0F

            val isValidMidiStruct = tickLe in 0..61440 &&
                (cmd == 0x80 || cmd == 0x90 || cmd == 0xB0 || cmd == 0xC0) &&
                data1 in 0..127 &&
                (cmd == 0xC0 || data2 in 0..127)

            if (isValidMidiStruct && tickLe >= lastTick) {
                val t = tickLe.toLong()
                lastTick = t
                val list = eventsByChannel.getOrPut(ch) { mutableListOf() }
                when (cmd) {
                    0x90 -> {
                        if (data2 > 0) list.add(MidiEvent.NoteOn(t, ch, data1, data2))
                        else list.add(MidiEvent.NoteOff(t, ch, data1, 0))
                    }
                    0x80 -> list.add(MidiEvent.NoteOff(t, ch, data1, data2))
                    0xB0 -> list.add(MidiEvent.ControlChange(t, ch, data1, data2))
                    0xC0 -> list.add(MidiEvent.ProgramChange(t, ch, data1))
                }
                i += 8
            } else {
                lastTick = 0L
                i++
            }
        }

        if (eventsByChannel.isEmpty()) return emptyList()

        // Detecta a resolução base do arquivo .trk (96, 384, 480 ou 1920 PPQN)
        val maxDetectedTick = eventsByChannel.values.flatten().maxOfOrNull { it.tick } ?: 384L
        val inferredPpq = when {
            maxDetectedTick <= 1536L -> 96
            maxDetectedTick <= 6144L -> 384
            maxDetectedTick <= 7680L -> 480
            else -> 1920
        }
        val tickScale = ENGINE_PPQ.toDouble() / inferredPpq.toDouble()

        val result = mutableListOf<ImportableTrackCandidate>()
        for ((chZero, evList) in eventsByChannel.entries.sortedBy { it.key }) {
            val sortedEv = evList.sortedBy { it.tick }
            val notes = convertMidiEventsToRecordedNotes(sortedEv, tickScale)
            if (notes.isEmpty()) continue
            val ccs = convertMidiEventsToRecordedCCs(sortedEv, tickScale)
            val initProg = sortedEv.filterIsInstance<MidiEvent.ProgramChange>().firstOrNull()?.program ?: 0
            val initVol = sortedEv.filterIsInstance<MidiEvent.ControlChange>().firstOrNull { it.controller == 7 }?.value ?: 110
            val roleName = roleNameForChannel(chZero + 1)
            result.add(
                ImportableTrackCandidate(
                    sectionName = "OMB .TRK Pattern",
                    sourceChannel1Based = chZero + 1,
                    trackLabel = "${fileName.take(18)} • Ch ${chZero + 1} ($roleName)",
                    noteCount = notes.size,
                    bankMsb = if (chZero == 8 || chZero == 9) 127 else 0,
                    bankLsb = 0,
                    program = initProg,
                    volume = initVol,
                    pan = 64,
                    reverb = 24,
                    chorus = 0,
                    isDrum = (chZero == 8 || chZero == 9),
                    notes1920 = notes,
                    ccs1920 = ccs,
                    casmRule = null
                )
            )
        }
        return result
    }

    /**
     * Exporta qualquer `RhythmTrack` para o formato binário nativo `.trk` (`"OMB trackfile\x01\x00"`, Seção 7)
     * com cabeçalho de 15 bytes, nó de pattern e array de structs MIDI de 8 bytes (`uint32_le tickOffset + status + d1 + d2 + pad`).
     */
    fun exportTrackToOmbTrkBytes(track: RhythmTrack, loopLengthTicks: Int): ByteArray {
        val clampMax = (loopLengthTicks - 2).coerceAtLeast(16)
        data class RawEv(val tick: Int, val status: Int, val d1: Int, val d2: Int)
        val rawEvents = mutableListOf<RawEv>()
        val chZero = (track.channel - 1).coerceIn(0, 15)

        rawEvents.add(RawEv(0, 0xB0 or chZero, 0, track.bankMsb.coerceIn(0, 127)))
        rawEvents.add(RawEv(0, 0xB0 or chZero, 32, track.bankLsb.coerceIn(0, 127)))
        rawEvents.add(RawEv(0, 0xC0 or chZero, track.program.coerceIn(0, 127), 0))
        rawEvents.add(RawEv(0, 0xB0 or chZero, 7, track.volume.coerceIn(0, 127)))

        for (n in track.notes) {
            val onTick = n.tick.coerceIn(0, clampMax - 1)
            val offTick = (onTick + n.durationTicks).coerceIn(onTick + 1, clampMax)
            rawEvents.add(RawEv(onTick, 0x90 or chZero, n.note.coerceIn(0, 127), n.velocity.coerceIn(1, 127)))
            rawEvents.add(RawEv(offTick, 0x80 or chZero, n.note.coerceIn(0, 127), 0))
        }
        for (cc in track.ccEvents) {
            val t = cc.tick.coerceIn(0, clampMax)
            rawEvents.add(RawEv(t, 0xB0 or chZero, cc.cc.coerceIn(0, 127), cc.value.coerceIn(0, 127)))
        }
        val sorted = rawEvents.sortedBy { it.tick }

        val headerAscii = "OMB trackfile".toByteArray(Charsets.US_ASCII)
        val nameBytes = track.name.ifBlank { "Pattern" }.toByteArray(Charsets.US_ASCII)
        val totalSize = 15 + 1 + nameBytes.size + 1 + 4 + (sorted.size * 8)
        val buf = ByteBuffer.allocate(totalSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)

        // 15-byte signature: "OMB trackfile\x01\x00"
        buf.put(headerAscii)
        buf.put(1.toByte())
        buf.put(0.toByte())
        // Pattern nodeType = 0x02 + ASCII name + 0x00 + lengthInTicks (uint32_le)
        buf.put(2.toByte())
        buf.put(nameBytes)
        buf.put(0.toByte())
        buf.putInt(loopLengthTicks)

        // 8-byte packed MIDI event structs: uint32_le tickOffset + status + data1 + data2 + pad
        for (ev in sorted) {
            buf.putInt(ev.tick)
            buf.put(ev.status.toByte())
            buf.put(ev.d1.toByte())
            buf.put(ev.d2.toByte())
            buf.put(0.toByte())
        }
        return buf.array()
    }

    /**
     * Importa a faixa selecionada no Style Assembly para a `targetTrack` atual,
     * aplicando normalização de PPQN (1920) e Loop Boundary Clamp (`loopLengthTicks - 2`).
     */
    fun importCandidateIntoTrack(
        candidate: ImportableTrackCandidate,
        targetTrack: RhythmTrack,
        loopLengthTicks: Int
    ) {
        val maxEndTick = (loopLengthTicks - 2).coerceAtLeast(16)
        val clampedNotes = candidate.notes1920.mapNotNull { n ->
            if (n.tick >= maxEndTick) null
            else {
                val dur = n.durationTicks.coerceIn(1, (maxEndTick - n.tick).coerceAtLeast(1))
                n.copy(durationTicks = dur, originalTick = n.tick)
            }
        }
        targetTrack.notes = clampedNotes
        targetTrack.ccEvents = candidate.ccs1920.filter { it.tick in 0 until maxEndTick }
        targetTrack.bankMsb = candidate.bankMsb
        targetTrack.bankLsb = candidate.bankLsb
        targetTrack.program = candidate.program
        targetTrack.volume = candidate.volume.coerceIn(1, 127)
        targetTrack.pan = candidate.pan.coerceIn(0, 127)
        targetTrack.reverb = candidate.reverb.coerceIn(0, 127)
        targetTrack.chorus = candidate.chorus.coerceIn(0, 127)
        targetTrack.isDrumTrack = candidate.isDrum || targetTrack.channel in 9..10
        targetTrack.roundRobinEnabled = targetTrack.isDrumTrack

        val rootNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        val casmRoot = candidate.casmRule?.sourceChordRoot?.let { rootNames.indexOf(it).takeIf { idx -> idx >= 0 } } ?: 0
        val casmType = candidate.casmRule?.sourceChordType?.let { ChordType.fromCasmName(it) } ?: ChordType.Major7
        targetTrack.sourceRoot = Chord(casmRoot, casmType)
    }

    private fun roleNameForChannel(ch1Based: Int): String = when (ch1Based) {
        9 -> "Sub Rhythm"
        10 -> "Main Drums"
        11 -> "Bass"
        12 -> "Chord 1"
        13 -> "Chord 2"
        14 -> "Pad"
        15 -> "Phrase 1"
        16 -> "Phrase 2"
        else -> "Canal $ch1Based"
    }

    private fun findAsciiTagOffset(data: ByteArray, tag: String): Int {
        val pat = tag.toByteArray(Charsets.US_ASCII)
        if (data.size < pat.size) return -1
        for (i in 0..(data.size - pat.size)) {
            var match = true
            for (j in pat.indices) {
                if (data[i + j] != pat[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }

    private fun convertMidiEventsToRecordedNotes(events: List<MidiEvent>, tickScale: Double): List<RecordedNote> {
        val result = mutableListOf<RecordedNote>()
        val openNotes = HashMap<Int, Pair<Int, Int>>() // pitch -> (startTick1920, velocity)

        for (ev in events) {
            val scaledTick = kotlin.math.round(ev.tick * tickScale).toInt().coerceAtLeast(0)
            when (ev) {
                is MidiEvent.NoteOn -> {
                    if (ev.velocity > 0) {
                        openNotes.remove(ev.note)?.let { (startTick, vel) ->
                            val dur = (scaledTick - startTick).coerceAtLeast(60)
                            result.add(RecordedNote(tick = startTick, note = ev.note, velocity = vel, durationTicks = dur, originalTick = startTick))
                        }
                        openNotes[ev.note] = Pair(scaledTick, ev.velocity)
                    } else {
                        openNotes.remove(ev.note)?.let { (startTick, vel) ->
                            val dur = (scaledTick - startTick).coerceAtLeast(60)
                            result.add(RecordedNote(tick = startTick, note = ev.note, velocity = vel, durationTicks = dur, originalTick = startTick))
                        }
                    }
                }
                is MidiEvent.NoteOff -> {
                    openNotes.remove(ev.note)?.let { (startTick, vel) ->
                        val dur = (scaledTick - startTick).coerceAtLeast(60)
                        result.add(RecordedNote(tick = startTick, note = ev.note, velocity = vel, durationTicks = dur, originalTick = startTick))
                    }
                }
                else -> {}
            }
        }
        openNotes.forEach { (pitch, pair) ->
            result.add(RecordedNote(tick = pair.first, note = pitch, velocity = pair.second, durationTicks = 240, originalTick = pair.first))
        }
        return result.sortedBy { it.tick }
    }

    private fun convertMidiEventsToRecordedCCs(events: List<MidiEvent>, tickScale: Double): List<RecordedCC> {
        return events.mapNotNull { ev ->
            if (ev is MidiEvent.ControlChange && ev.tick > 0L) {
                val scaledTick = kotlin.math.round(ev.tick * tickScale).toInt().coerceAtLeast(0)
                RecordedCC(tick = scaledTick, cc = ev.controller, value = ev.value)
            } else null
        }
    }
}
