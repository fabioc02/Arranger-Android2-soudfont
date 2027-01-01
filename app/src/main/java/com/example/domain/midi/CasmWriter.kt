package com.example.domain.midi

import com.example.domain.models.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

object CasmWriter {

    fun writeStyle(
        sections: Map<com.example.StyleSection, List<com.example.RhythmTrack>>,
        ppq: Int,
        tempoBpm: Double = 120.0
    ): ByteArray {
        val out = ByteArrayOutputStream()

        // MThd
        out.write("MThd".toByteArray())
        out.write(byteArrayOf(0, 0, 0, 6)) // length
        out.write(byteArrayOf(0, 0)) // type 0
        out.write(byteArrayOf(0, 1)) // 1 track
        out.write(byteArrayOf((ppq shr 8).toByte(), (ppq and 0xFF).toByte())) // division

        val trackData = ByteArrayOutputStream()

        // Tempo meta event at tick 0
        writeVarInt(trackData, 0)
        trackData.write(0xFF)
        trackData.write(0x51)
        trackData.write(0x03)
        val microsecondsPerBeat = (60_000_000 / tempoBpm).toInt()
        trackData.write((microsecondsPerBeat shr 16) and 0xFF)
        trackData.write((microsecondsPerBeat shr 8) and 0xFF)
        trackData.write(microsecondsPerBeat and 0xFF)

        // Global Time Signature from Main A (or 4/4 default)
        val globalTimeSigNum = (com.example.MidiRhythmState.sectionTimeSigNumerator[com.example.StyleSection.MAIN_A] ?: 4).coerceIn(1, 16)
        val globalTimeSigDen = (com.example.MidiRhythmState.sectionTimeSigDenominator[com.example.StyleSection.MAIN_A] ?: 4).coerceIn(1, 16)
        val globalDdPower = when (globalTimeSigDen) {
            2 -> 1
            4 -> 2
            8 -> 3
            16 -> 4
            else -> 2
        }
        writeVarInt(trackData, 0)
        trackData.write(0xFF)
        trackData.write(0x58)
        trackData.write(0x04)
        trackData.write(globalTimeSigNum) // numerator
        trackData.write(globalDdPower) // denominator
        trackData.write(0x18) 
        trackData.write(0x08) 

        // Proper Yamaha SInt marker at tick 0: holds all global setup (XG Part Mode, Bank/PC, Mix CCs, Drum NRPN/SysEx, SoundFont profile)
        // so Main A and all musical sections stay 100% clean on loop wrap with ZERO setup event bursts!
        val sintBytes = "SInt".toByteArray(Charsets.US_ASCII)
        writeVarInt(trackData, 0)
        trackData.write(0xFF)
        trackData.write(0x06)
        writeVarInt(trackData, sintBytes.size)
        trackData.write(sintBytes)

        // Initial setup for all unique tracks across all sections (prioritizing Main A and tracks with recorded notes)
        val mainATracks = sections[com.example.StyleSection.MAIN_A] ?: emptyList()
        val allTracks = (mainATracks + sections.values.flatten())
            .groupBy { it.channel }
            .map { (_, list) -> list.firstOrNull { it.notes.isNotEmpty() } ?: list.first() }
        val globalTrackByChannel = allTracks.associateBy { it.channel }
        
        allTracks.forEach { track ->
            val outCh = track.channel - 1
            
            // XG Part Mode (0x02 = DRUMS1 for Ch 10, 0x03 = DRUMS2 for Ch 9, 0x00 = NORMAL)
            val setupNum = if (track.isDrumTrack) {
                if (outCh == 8) 0x03.toByte() else 0x02.toByte()
            } else {
                0x00.toByte()
            }
            writeSysEx(trackData, 0, byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, 0x08, outCh.toByte(), 0x07, setupNum, 0xF7.toByte()))
            
            // Bank Select MSB, LSB, PC
            writeCC(trackData, 0, outCh, 0, track.bankMsb)
            writeCC(trackData, 0, outCh, 32, track.bankLsb)
            writePC(trackData, 0, outCh, track.program)

            // Volume, Pan, Reverb, Chorus, Variation/DSP
            writeCC(trackData, 0, outCh, 7, track.volume)
            writeCC(trackData, 0, outCh, 10, track.pan)
            writeCC(trackData, 0, outCh, 91, track.reverb)
            writeCC(trackData, 0, outCh, 93, track.chorus)
            writeCC(trackData, 0, outCh, 94, track.dsp)

            // Drum Params (NRPN & SysEx) AFTER Program Change (PSR-S750 Data List p. 90)
            if (track.isDrumTrack) {
                val setupNumber = if (outCh == 8) 1 else 0
                val setupByte = (0x30 + setupNumber).toByte()
                
                track.drumParams.forEach { (key, params) ->
                    val sendNRPN = { msb: Int, value: Int ->
                        writeCC(trackData, 0, outCh, 99, msb)
                        writeCC(trackData, 0, outCh, 98, key and 0x7F)
                        writeCC(trackData, 0, outCh, 6, value and 0x7F)
                    }
                    sendNRPN(24, params.pitchCoarse)
                    sendNRPN(25, params.pitchFine)
                    sendNRPN(26, params.level)
                    sendNRPN(28, params.pan)
                    sendNRPN(29, params.reverb)
                    sendNRPN(30, params.chorus)
                    
                    val sendSysExParam = { paramId: Int, value: Int ->
                        writeSysEx(trackData, 0, byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, setupByte, (key and 0x7F).toByte(), paramId.toByte(), (value and 0x7F).toByte(), 0xF7.toByte()))
                    }
                    sendSysExParam(0, params.pitchCoarse)
                    sendSysExParam(1, params.pitchFine)
                    sendSysExParam(2, params.level)
                    sendSysExParam(4, params.pan)
                    sendSysExParam(5, params.reverb)
                    sendSysExParam(6, params.chorus)
                }
            }
        }

        // Yamaha Styles use Markers to denote sections
        class Ev(val tick: Long, val type: Int, val ch: Int, val d1: Int, val d2: Int, val metaType: Int = -1, val metaData: ByteArray? = null, val seqOrder: Int = 0)
        val allEvents = mutableListOf<Ev>()
        // Start first musical section after SInt (1 beat offset = ppq) so StyReader separates SInt cleanly from Main A/Intro A!
        var currentTick = ppq.toLong().coerceAtLeast(1L)
        var orderCounter = 0

        // Embed complete SoundFont, Drum Setup & Synth profile inside SInt at tick 0 so the .STY file self-restores all instruments after app restarts
        try {
            val embeddedProfileStr = com.example.domain.preset.UserPresetBankManager.encodeEmbeddedStyleProfile(tempoBpm.toFloat())
            allEvents.add(Ev(0L, -1, -1, -1, -1, 0x01, embeddedProfileStr.toByteArray(Charsets.UTF_8), orderCounter++))
        } catch (_: Throwable) {
        }

        val nonEmptySections = sections.filter { (_, trkList) ->
            trkList.any { it.notes.isNotEmpty() }
        }.ifEmpty {
            mapOf(com.example.StyleSection.MAIN_A to (sections[com.example.StyleSection.MAIN_A] ?: emptyList()))
        }

        val sortedSections = nonEmptySections.entries.sortedBy { it.key.ordinal }
        
        sortedSections.forEach { (section, tracks) ->
            // Proper Yamaha section names: Main A, Main B, Fill In AA, Intro A, Ending A
            val yamahaName = when (section) {
                com.example.StyleSection.MAIN_A -> "Main A"
                com.example.StyleSection.MAIN_B -> "Main B"
                com.example.StyleSection.MAIN_C -> "Main C"
                com.example.StyleSection.MAIN_D -> "Main D"
                com.example.StyleSection.FILL_A -> "Fill In AA"
                com.example.StyleSection.FILL_B -> "Fill In BB"
                com.example.StyleSection.FILL_C -> "Fill In CC"
                com.example.StyleSection.FILL_D -> "Fill In DD"
                com.example.StyleSection.BREAK -> "Fill In BA"
                com.example.StyleSection.INTRO_A -> "Intro A"
                com.example.StyleSection.INTRO_B -> "Intro B"
                com.example.StyleSection.INTRO_C -> "Intro C"
                com.example.StyleSection.ENDING_A -> "Ending A"
                com.example.StyleSection.ENDING_B -> "Ending B"
                com.example.StyleSection.ENDING_C -> "Ending C"
            }
            val markerBytes = yamahaName.toByteArray()
            allEvents.add(Ev(currentTick, -1, -1, -1, -1, 0x06, markerBytes, orderCounter++))
            
            // Per-section Time Signature & Measures
            val secTimeSigNum = (com.example.MidiRhythmState.sectionTimeSigNumerator[section] ?: 4).coerceIn(1, 16)
            val secTimeSigDen = (com.example.MidiRhythmState.sectionTimeSigDenominator[section] ?: 4).coerceIn(1, 16)
            val ddPower = when (secTimeSigDen) {
                2 -> 1
                4 -> 2
                8 -> 3
                16 -> 4
                else -> 2
            }
            val timeSigBytes = byteArrayOf(secTimeSigNum.toByte(), ddPower.toByte(), 0x18, 0x08)
            allEvents.add(Ev(currentTick, -1, -1, -1, -1, 0x58, timeSigBytes, orderCounter++))

            val defaultMeas = com.example.MidiRhythmState.defaultMeasuresForSection(section)
            val configuredMeasures = (com.example.MidiRhythmState.sectionMeasures[section] ?: defaultMeas).coerceAtLeast(1)
            val measureTicks = (secTimeSigNum * ((ppq * 4) / secTimeSigDen)).toLong().coerceAtLeast(ppq.toLong())
            val sectionTicks = configuredMeasures * measureTicks
            val sectionEndTick = currentTick + sectionTicks
            // Loop Boundary Clamp (OMB10 Stylemaker): nenhuma nota pode passar de loopLengthTicks - 2
            val maxAllowedOffTick = (sectionEndTick - 2L).coerceAtLeast(currentTick + 1L)
            
            tracks.forEach { track ->
                val outCh = (track.channel - 1).coerceIn(0, 15)
                // Só escreve Bank/PC/CCs no início da seção se o instrumento ou mixagem dessa seção
                // realmente diferir do cabeçalho SInt, evitando centenas de eventos redundantes no loop wrap!
                val baseTrack = globalTrackByChannel[track.channel]
                if (baseTrack == null ||
                    track.bankMsb != baseTrack.bankMsb ||
                    track.bankLsb != baseTrack.bankLsb ||
                    track.program != baseTrack.program
                ) {
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 0, track.bankMsb.coerceIn(0, 127), seqOrder = orderCounter++))
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 32, track.bankLsb.coerceIn(0, 127), seqOrder = orderCounter++))
                    allEvents.add(Ev(currentTick, 0xC0, outCh, track.program.coerceIn(0, 127), -1, seqOrder = orderCounter++))
                }
                if (baseTrack == null || track.volume != baseTrack.volume) {
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 7, track.volume.coerceIn(0, 127), seqOrder = orderCounter++))
                }
                if (baseTrack == null || track.pan != baseTrack.pan) {
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 10, track.pan.coerceIn(0, 127), seqOrder = orderCounter++))
                }
                if (baseTrack == null || track.reverb != baseTrack.reverb) {
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 91, track.reverb.coerceIn(0, 127), seqOrder = orderCounter++))
                }
                if (baseTrack == null || track.chorus != baseTrack.chorus) {
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 93, track.chorus.coerceIn(0, 127), seqOrder = orderCounter++))
                }
                if (baseTrack == null || track.dsp != baseTrack.dsp) {
                    allEvents.add(Ev(currentTick, 0xB0, outCh, 94, track.dsp.coerceIn(0, 127), seqOrder = orderCounter++))
                }

                val keysWithHitOverrides = if (track.isDrumTrack) {
                    track.notes.filter { it.panOverride in 0..127 || it.pitchOffset != 0 }.map { it.note }.toSet()
                } else {
                    emptySet()
                }

                val validSortedNotes = track.notes
                    .filter { it.tick in 0 until (sectionTicks - 2L).coerceAtLeast(1L) }
                    .sortedWith(compareBy<com.example.RecordedNote> { it.tick }.thenByDescending { it.durationTicks })
                val deduplicatedNotes = ArrayList<com.example.RecordedNote>(validSortedNotes.size)
                for (n in validSortedNotes) {
                    val lastSame = deduplicatedNotes.lastOrNull { it.note == n.note && it.tick == n.tick }
                    if (lastSame == null) {
                        deduplicatedNotes.add(n)
                    }
                }

                for (idx in deduplicatedNotes.indices) {
                    val note = deduplicatedNotes[idx]
                    val absOn = currentTick + note.tick
                    var nextSamePitchOn = maxAllowedOffTick
                    for (nextIdx in (idx + 1) until deduplicatedNotes.size) {
                        val nextNote = deduplicatedNotes[nextIdx]
                        if (nextNote.note == note.note && nextNote.tick > note.tick) {
                            nextSamePitchOn = (currentTick + nextNote.tick - 1L).coerceAtLeast(absOn + 1L)
                            break
                        }
                    }
                    val absOff = (absOn + note.durationTicks.coerceAtLeast(1))
                        .coerceAtMost(nextSamePitchOn)
                        .coerceAtMost(maxAllowedOffTick)
                        .coerceAtLeast(absOn + 1L)
                    // Se a peça tiver Pan L/R ou Pitch individual em qualquer batida do loop, escreve os NRPNs exatos antes de cada batida dessa peça!
                    if (track.isDrumTrack && (note.panOverride in 0..127 || note.pitchOffset != 0 || note.note in keysWithHitOverrides)) {
                        val baseParams = track.drumParams[note.note]
                        val effPan = if (note.panOverride in 0..127) note.panOverride else (baseParams?.pan ?: 64)
                        val effCoarse = ((baseParams?.pitchCoarse ?: 64) + note.pitchOffset).coerceIn(0, 127)
                        allEvents.add(Ev(absOn, 0xB0, outCh, 99, 28, seqOrder = orderCounter++))
                        allEvents.add(Ev(absOn, 0xB0, outCh, 98, note.note.coerceIn(0, 127), seqOrder = orderCounter++))
                        allEvents.add(Ev(absOn, 0xB0, outCh, 6, effPan.coerceIn(0, 127), seqOrder = orderCounter++))
                        allEvents.add(Ev(absOn, 0xB0, outCh, 99, 24, seqOrder = orderCounter++))
                        allEvents.add(Ev(absOn, 0xB0, outCh, 98, note.note.coerceIn(0, 127), seqOrder = orderCounter++))
                        allEvents.add(Ev(absOn, 0xB0, outCh, 6, effCoarse.coerceIn(0, 127), seqOrder = orderCounter++))
                    }
                    allEvents.add(Ev(absOn, 0x90, outCh, note.note.coerceIn(0, 127), note.velocity.coerceIn(1, 127), seqOrder = orderCounter++))
                    allEvents.add(Ev(absOff, 0x80, outCh, note.note.coerceIn(0, 127), 0, seqOrder = orderCounter++))
                }
                track.ccEvents.forEach { cc ->
                    if (cc.tick in 0 until sectionTicks && cc.cc in 0..127) {
                        val absTick = currentTick + cc.tick
                        allEvents.add(Ev(absTick, 0xB0, outCh, cc.cc, cc.value.coerceIn(0, 127), seqOrder = orderCounter++))
                    }
                }
            }
            
            currentTick += sectionTicks
        }

        // Write a Meta Text boundary event at the exact end of the final section so StyReader preserves full measure length
        allEvents.add(Ev(currentTick, -1, -1, -1, -1, 0x01, "END".toByteArray(), orderCounter++))

        // Ordena por tick, depois garante: Meta (0) -> NoteOff (1) -> BankSelect/PC (2) -> Outros CCs/NRPNs (3) -> NoteOn (4), preservando seqOrder!
        allEvents.sortWith(
            compareBy(
                { it.tick },
                {
                    when {
                        it.metaType != -1 -> 0
                        it.type == 0x80 -> 1
                        it.type == 0xB0 && (it.d1 == 0 || it.d1 == 32) -> 2
                        it.type == 0xC0 -> 3
                        it.type == 0xB0 -> 4
                        else -> 5
                    }
                },
                { it.seqOrder }
            )
        )

        var lastEvTick = 0L
        allEvents.forEach { ev ->
            val delta = (ev.tick - lastEvTick).toInt().coerceAtLeast(0)
            writeVarInt(trackData, delta)
            if (ev.metaType != -1) {
                trackData.write(0xFF)
                trackData.write(ev.metaType)
                writeVarInt(trackData, ev.metaData!!.size)
                trackData.write(ev.metaData)
            } else if (ev.type == 0xC0) {
                trackData.write(0xC0 or ev.ch)
                trackData.write(ev.d1 and 0x7F)
            } else {
                trackData.write(ev.type or ev.ch)
                trackData.write(ev.d1 and 0x7F)
                trackData.write(ev.d2 and 0x7F)
            }
            lastEvTick = ev.tick
        }

        // End of track meta event
        writeVarInt(trackData, 0)
        trackData.write(0xFF)
        trackData.write(0x2F)
        trackData.write(0x00)

        val trackBytes = trackData.toByteArray()
        out.write("MTrk".toByteArray())
        out.write(ByteBuffer.allocate(4).putInt(trackBytes.size).array())
        out.write(trackBytes)
        
        // NOW WRITE THE CASM CHUNK!
        val casmBytes = generateCasmChunk(nonEmptySections)
        out.write(casmBytes)

        return out.toByteArray()
    }
    
    private fun sectionToYamahaName(section: com.example.StyleSection): String = when (section) {
        com.example.StyleSection.MAIN_A -> "Main A"
        com.example.StyleSection.MAIN_B -> "Main B"
        com.example.StyleSection.MAIN_C -> "Main C"
        com.example.StyleSection.MAIN_D -> "Main D"
        com.example.StyleSection.FILL_A -> "Fill In AA"
        com.example.StyleSection.FILL_B -> "Fill In BB"
        com.example.StyleSection.FILL_C -> "Fill In CC"
        com.example.StyleSection.FILL_D -> "Fill In DD"
        com.example.StyleSection.BREAK -> "Fill In BA"
        com.example.StyleSection.INTRO_A -> "Intro A"
        com.example.StyleSection.INTRO_B -> "Intro B"
        com.example.StyleSection.INTRO_C -> "Intro C"
        com.example.StyleSection.ENDING_A -> "Ending A"
        com.example.StyleSection.ENDING_B -> "Ending B"
        com.example.StyleSection.ENDING_C -> "Ending C"
    }

    private fun generateCasmChunk(sections: Map<com.example.StyleSection, List<com.example.RhythmTrack>>): ByteArray {
        val casmOut = ByteArrayOutputStream()
        casmOut.write("CASM".toByteArray())
        val allCsegsOut = ByteArrayOutputStream()

        // Separa em até 2 CSEGs como no Stylemaker do One Man Band 10:
        // 1. Main A..D, Fill In AA..DD e Fill In BA (Break) (Phrase 1/2 usa NTT = MELODY = 1)
        // 2. Intro A..C e Ending A..C (Phrase 1/2 usa NTT = MELODIC_MINOR = 4)
        val mainAndFillEntries = sections.entries.filter {
            it.key.name.startsWith("MAIN_") || it.key.name.startsWith("FILL_") || it.key == com.example.StyleSection.BREAK
        }
        val introAndEndingEntries = sections.entries.filter {
            it.key.name.startsWith("INTRO_") || it.key.name.startsWith("ENDING_")
        }

        val groups = mutableListOf<Pair<Boolean, List<Map.Entry<com.example.StyleSection, List<com.example.RhythmTrack>>>>>()
        if (mainAndFillEntries.isNotEmpty()) groups.add(Pair(false, mainAndFillEntries))
        if (introAndEndingEntries.isNotEmpty()) groups.add(Pair(true, introAndEndingEntries))
        if (groups.isEmpty()) groups.add(Pair(false, sections.entries.toList()))

        for ((isIntroOrEndingGroup, groupEntries) in groups) {
            val csegDataOut = ByteArrayOutputStream()

            // Sdec (Section declarations)
            csegDataOut.write("Sdec".toByteArray())
            val sdecNames = groupEntries.joinToString(",") { sectionToYamahaName(it.key) }
            val sdecBytes = sdecNames.toByteArray(Charsets.US_ASCII)
            csegDataOut.write(ByteBuffer.allocate(4).putInt(sdecBytes.size).array())
            csegDataOut.write(sdecBytes)

            val allGroupTracks = groupEntries.flatMap { it.value }
            val representativeTracks = allGroupTracks
                .groupBy { it.channel }
                .map { (_, list) -> list.firstOrNull { it.notes.isNotEmpty() } ?: list.first() }
            representativeTracks.forEach { track ->
                csegDataOut.write("Ctab".toByteArray())
                val ctabData = ByteArrayOutputStream()

                val outCh = (track.channel - 1).coerceIn(0, 15)
                ctabData.write(outCh) // Offset 0: Source Channel

                // Offset 1..8: Part Name (8 bytes, ASCII space-padded)
                val partNameFormatted = when (outCh) {
                    8 -> "SubRhy  "
                    9 -> "Rhythm  "
                    10 -> "Bass    "
                    11 -> "Chord1  "
                    12 -> "Chord2  "
                    13 -> "Pad     "
                    14 -> "Phrase1 "
                    15 -> "Phrase2 "
                    else -> track.name.padEnd(8, ' ').take(8)
                }
                val partNameBytes = partNameFormatted.padEnd(8, ' ').toByteArray(Charsets.US_ASCII).take(8).toByteArray()
                ctabData.write(partNameBytes)

                ctabData.write(outCh) // Offset 9: Dest Channel
                ctabData.write(0)     // Offset 10: Editable (0 = editable)

                // Offset 11..12: Note Mute (2 bytes: 0x0FFF = all 12 roots C..B enabled)
                ctabData.write(0x0F)
                ctabData.write(0xFF)

                // Offset 13..17: Chord Mute (5 bytes: 0x03FFFFFFFF = all 34 Yamaha chord types enabled)
                ctabData.write(0x03)
                repeat(4) { ctabData.write(0xFF) }

                // Offset 18: Source Chord Root (0 = C padrão universal CASM)
                val rootKey = track.sourceRoot?.rootKey ?: 0
                ctabData.write(rootKey.coerceIn(0, 11))

                // Offset 19: Source Chord Type (2 = Maj7 padrão universal CASM / One Man Band 10)
                val chordType = track.sourceRoot?.type?.yamahaId ?: 2
                ctabData.write(chordType.coerceIn(0, 33))

                // Templates de CASM/Ctab por Canal (Stylemaker OMB10/11 - usa limites inteligentes [minNote-5, maxNote+7] das notas gravadas):
                track.recalculateSmartLimitsFromRecordedNotes()
                var ntr = track.ntr.coerceIn(0, 1)
                var ntt = track.ntt.coerceIn(0, 10)
                var highKey = track.highKey.coerceIn(0, 11)
                var noteLowLimit = track.effectiveNoteLowLimit()
                var noteHighLimit = track.effectiveNoteHighLimit()
                var rtr = 1 // Pitch Shift

                if (track.isDrumTrack || outCh == 8 || outCh == 9) {
                    // Canal 9 e 10 (Sub Rhythm / Main Drums): NTR=ROOT_FIXED(1), NTT=BYPASS(0), HighKey=0, Range=0..127, RTR=STOP(0)
                    ntr = 0x01
                    ntt = 0x00
                    highKey = 0
                    noteLowLimit = 0
                    noteHighLimit = 127
                    rtr = 0
                } else if (outCh == 10 || track.name.contains("Bass", ignoreCase = true)) {
                    // Canal 11 (Bass): NTR=ROOT_TRANS(0), NTT=BASS(3) + BassOn(0x80 -> 0x83), HighKey=G(7), Range=smart [minNote-5, maxNote+7] (ou 28..55 se vazia), RTR=PITCH_SHIFT_TO_ROOT(2)
                    ntr = 0x00
                    val baseBassNtt = if (ntt in 1..9) ntt else 3
                    ntt = baseBassNtt or 0x80
                    if (track.notes.isEmpty()) {
                        noteLowLimit = 28
                        noteHighLimit = 55
                    }
                    rtr = 2 // Pitch Shift to Root
                } else if (outCh == 11 || outCh == 12) {
                    // Canal 12 e 13 (Chord 1 / Chord 2): garante NTR=ROOT_TRANS(0) e NTT ativo (nunca BYPASS=0!)
                    ntr = 0x00
                    if (ntt == 0) ntt = if (outCh == 12) 1 else 2
                    if (track.notes.isEmpty()) {
                        noteLowLimit = 40
                        noteHighLimit = 72
                    }
                    rtr = 1
                } else if (outCh == 13 || track.name.contains("Pad", ignoreCase = true)) {
                    // Canal 14 (Pad): garante NTR=ROOT_TRANS(0) e NTT ativo (nunca BYPASS=0!)
                    ntr = 0x00
                    if (ntt == 0) ntt = 2
                    if (track.notes.isEmpty()) {
                        noteLowLimit = 45
                        noteHighLimit = 76
                    }
                    rtr = 1
                } else {
                    // Canal 15 e 16 (Phrase 1 / Phrase 2): garante NTR=ROOT_TRANS(0) e NTT ativo (nunca BYPASS=0!)
                    ntr = 0x00
                    if (ntt == 0) ntt = 1
                    if (isIntroOrEndingGroup && ntt == 1) {
                        ntt = 0x04
                    }
                    if (track.notes.isEmpty()) {
                        noteLowLimit = 48
                        noteHighLimit = 84
                    }
                    rtr = 3
                }

                ctabData.write(ntr)           // Offset 20: NTR
                ctabData.write(ntt)           // Offset 21: NTT
                ctabData.write(highKey)       // Offset 22: High Key
                ctabData.write(noteLowLimit)  // Offset 23: Note Limit Low (0 por padrão)
                ctabData.write(noteHighLimit) // Offset 24: Note Limit High (127 por padrão)
                ctabData.write(rtr)           // Offset 25: RTR (Retrigger Rule)
                ctabData.write(0)             // Offset 26: Reserved / End marker (0x00)

                val ctabBytes = ctabData.toByteArray()
                csegDataOut.write(ByteBuffer.allocate(4).putInt(ctabBytes.size).array())
                csegDataOut.write(ctabBytes)
            }

            val csegDataBytes = csegDataOut.toByteArray()
            allCsegsOut.write("CSEG".toByteArray())
            allCsegsOut.write(ByteBuffer.allocate(4).putInt(csegDataBytes.size).array())
            allCsegsOut.write(csegDataBytes)
        }

        val casmDataBytes = allCsegsOut.toByteArray()
        casmOut.write(ByteBuffer.allocate(4).putInt(casmDataBytes.size).array())
        casmOut.write(casmDataBytes)

        return casmOut.toByteArray()
    }

    private fun writeVarInt(out: ByteArrayOutputStream, value: Int) {
        var buffer = value and 0x7F
        var v = value shr 7
        while (v > 0) {
            buffer = (buffer shl 8) or 0x80 or (v and 0x7F)
            v = v shr 7
        }
        while (true) {
            out.write(buffer and 0xFF)
            if ((buffer and 0x80) != 0) {
                buffer = buffer ushr 8
            } else {
                break
            }
        }
    }
    
    private fun writeCC(out: ByteArrayOutputStream, delta: Int, ch: Int, cc: Int, value: Int) {
        writeVarInt(out, delta)
        out.write(0xB0 or ch)
        out.write(cc)
        out.write(value)
    }
    
    private fun writePC(out: ByteArrayOutputStream, delta: Int, ch: Int, pc: Int) {
        writeVarInt(out, delta)
        out.write(0xC0 or ch)
        out.write(pc)
    }
    
    private fun writeSysEx(out: ByteArrayOutputStream, delta: Int, data: ByteArray) {
        writeVarInt(out, delta)
        out.write(0xF0)
        writeVarInt(out, data.size - 1) 
        out.write(data, 1, data.size - 1)
    }
}
