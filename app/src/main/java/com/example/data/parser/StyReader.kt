package com.example.data.parser

import com.example.domain.models.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

class StyReader {
    private val headerParser = HeaderParser()
    private val trackParser = MidiTrackParser()
    private val chunkReader = ChunkReader()

    fun read(data: ByteArray, fileName: String): StyFile {
        val startTime = System.currentTimeMillis()
        val startMem = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        
        val cleanData = sanitizeData(data)
        val buffer = ByteBuffer.wrap(cleanData).order(ByteOrder.BIG_ENDIAN)
        val fileSize = cleanData.size.toLong()
        var totalEvents = 0
        var maxTick = 0L
        var errors = 0
        
        return try {
            ParserLogger.logInfo("Starting parsing for $fileName (Size: $fileSize bytes)")
            
            val header = headerParser.parse(buffer)
            ParserLogger.logInfo("Header parsed: Format ${header.format}, Tracks ${header.tracks}, Division ${header.division}")
            
            val markerParser = MarkerParser()
            val trackEventsList = mutableMapOf<Int, List<MidiEvent>>()
            
            for (i in 0 until header.tracks) {
                try {
                    val events = trackParser.parseTrackEvents(buffer, i, markerParser)
                    totalEvents += events.size
                    trackEventsList[i] = events
                    val endTick = events.lastOrNull()?.tick ?: 0L
                    if (endTick > maxTick) maxTick = endTick
                } catch (e: Exception) {
                    ParserLogger.logError("Error parsing track $i", e)
                    errors++
                }
            }
            
            var casmOffset = -1L
            var casmSize = 0L
            var otsOffset = -1L
            var otsSize = 0L
            var formatVersion = StyFormatVersion.Unknown
            
            val currentPos = buffer.position()
            val chunks = try {
                chunkReader.findChunks(buffer, currentPos)
            } catch (e: Exception) {
                ParserLogger.logError("Error finding chunks", e)
                errors++
                emptyList()
            }
            
            for (chunk in chunks) {
                if (chunk.name == "CASM") {
                    casmOffset = chunk.offset
                    casmSize = chunk.size
                    formatVersion = StyFormatVersion.SFF1 
                } else if (chunk.name == "OTSc") {
                    otsOffset = chunk.offset
                    otsSize = chunk.size
                }
            }

            if (casmOffset < 0) {
                val casmIdx = indexOf(cleanData, "CASM".toByteArray(Charsets.US_ASCII))
                if (casmIdx >= 0 && casmIdx + 8 <= cleanData.size) {
                    casmOffset = casmIdx.toLong()
                    casmSize = getInt(cleanData, casmIdx + 4).toLong()
                    formatVersion = StyFormatVersion.SFF1
                }
            }
            if (otsOffset < 0) {
                val otsIdx = indexOf(cleanData, "OTSc".toByteArray(Charsets.US_ASCII))
                if (otsIdx >= 0 && otsIdx + 8 <= cleanData.size) {
                    otsOffset = otsIdx.toLong()
                    otsSize = getInt(cleanData, otsIdx + 4).toLong()
                }
            }
            
            val fileDivision = if (header.division > 0) header.division else 480
            val ppqScale = 1920.0 / fileDivision
            fun scaleTick(t: Long): Long = if (fileDivision == 1920) t else Math.round(t * ppqScale).toLong()

            // Build sections structure
            val sectionsMap = mutableMapOf<StyleSection, SectionData>()
            var markers = markerParser.markersTimeline
            
            // Fallback para arquivos MIDI/STY sem marcadores
            if (markers.isEmpty()) {
                markers = listOf(Pair(0L, "Main A")).toMutableList()
            }
            
            for (i in markers.indices) {
                val current = markers[i]
                val nextTick = if (i + 1 < markers.size) markers[i + 1].first else maxTick
                val sectionEnum = StyleSection.fromMarker(current.second)
                
                val isLastMarker = (i + 1 == markers.size)
                val tracksMap = mutableMapOf<Int, StyleTrack>()
                for (t in 0 until header.tracks) {
                    val allEvents = trackEventsList[t] ?: emptyList()
                    val sectionEvents = allEvents.filter {
                        if (isLastMarker) (it.tick in current.first..nextTick) else (it.tick in current.first until nextTick)
                    }
                    
                    // Ajusta o tick relativo para que todas as seções comecem do tick 0 e escala para 1920 PPQ
                    val relativeEvents = sectionEvents.map { ev ->
                        val relTick = scaleTick(ev.tick - current.first)
                        when(ev) {
                            is MidiEvent.NoteOn -> ev.copy(tick = relTick)
                            is MidiEvent.NoteOff -> ev.copy(tick = relTick)
                            is MidiEvent.ControlChange -> ev.copy(tick = relTick)
                            is MidiEvent.ProgramChange -> ev.copy(tick = relTick)
                            is MidiEvent.PitchBend -> ev.copy(tick = relTick)
                            is MidiEvent.SysEx -> ev.copy(tick = relTick)
                            is MidiEvent.Meta -> ev.copy(tick = relTick)
                        }
                    }
                    
                    tracksMap[t] = StyleTrack(
                        eventCount = relativeEvents.size,
                        events = relativeEvents
                    )
                }
                
                val scaledStart = scaleTick(current.first)
                var scaledEnd = scaleTick(nextTick)
                if (isLastMarker && sectionEnum != StyleSection.SInt && scaledEnd > scaledStart) {
                    val tsParts = markerParser.timeSignature.split("/")
                    val tsNum = tsParts.getOrNull(0)?.toIntOrNull()?.coerceIn(1, 16) ?: 4
                    val tsDen = tsParts.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 16) ?: 4
                    val barTicks = (tsNum * ((1920 * 4) / tsDen)).toLong().coerceAtLeast(1920L)
                    val rawLen = scaledEnd - scaledStart
                    val rem = rawLen % barTicks
                    if (rem != 0L) {
                        // Se o arquivo terminou no último NoteOff antes do fim do compasso (sem evento END),
                        // alinha para cima até o fechamento exato do compasso para evitar travada/encurtamento no loop.
                        scaledEnd = scaledStart + rawLen + (barTicks - rem)
                    }
                }
                
                sectionsMap[sectionEnum] = SectionData(
                    name = current.second,
                    tracks = tracksMap,
                    startTick = scaledStart,
                    endTick = scaledEnd,
                    exists = true
                )
            }
            
            val casmParser = CasmParser()
            val casmInfo = if (casmOffset >= 0) {
                enrichCasmWithMuteMasks(casmParser.parse(buffer, casmOffset, casmSize))
            } else {
                val dummyRules = (0..15).map { ch -> 
                    com.example.domain.models.CasmChannel(
                        sourceChannel = ch, 
                        destChannel = ch, 
                        ntr = if (ch == 8 || ch == 9) com.example.domain.models.NTR.BYPASS else com.example.domain.models.NTR.ROOT_FIXED,
                        ntt = if (ch == 8 || ch == 9) com.example.domain.models.NTT.BYPASS else if (ch == 10) com.example.domain.models.NTT.BASS else com.example.domain.models.NTT.CHORD
                    )
                }
                StyleCasm(
                    valid = true,
                    sections = markers.map { m -> com.example.domain.models.CasmSection(name = m.second, channels = dummyRules) }
                )
            }
            
            // Se o CASM foi lido mas está vazio (por erro ou corrupção), injeta um dummy
            val finalCasm = if (casmInfo.sections.isEmpty()) {
                val dummyRules = (0..15).map { ch -> 
                    com.example.domain.models.CasmChannel(
                        sourceChannel = ch, 
                        destChannel = ch, 
                        ntr = if (ch == 8 || ch == 9) com.example.domain.models.NTR.BYPASS else com.example.domain.models.NTR.ROOT_FIXED,
                        ntt = if (ch == 8 || ch == 9) com.example.domain.models.NTT.BYPASS else if (ch == 10) com.example.domain.models.NTT.BASS else com.example.domain.models.NTT.CHORD
                    )
                }
                casmInfo.copy(sections = markers.map { m -> com.example.domain.models.CasmSection(name = m.second, channels = dummyRules) })
            } else {
                casmInfo
            }

            
            val endTime = System.currentTimeMillis()
            val endMem = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
            val memUsedKb = ((endMem - startMem) / 1024).coerceAtLeast(0)
            
            val metrics = ParserMetrics(
                readTimeMs = endTime - startTime,
                memoryUsedKb = memUsedKb,
                totalEvents = totalEvents,
                tracksCount = header.tracks,
                markersCount = markers.size,
                chunksCount = chunks.size,
                errorsCount = errors + casmInfo.metrics.errorsCount
            )
            
            ParserLogger.logInfo("Finished parsing successfully in ${metrics.readTimeMs}ms")
            
            StyFile(
                valid = true,
                name = fileName,
                fileSize = fileSize,
                formatVersion = formatVersion,                
                defaultBpm = markerParser.tempoBpm,
                timeSignature = markerParser.timeSignature,
                ppq = 1920,
                tracksCount = header.tracks,
                casmOffset = casmOffset,
                casmSize = casmSize,
                otsOffset = otsOffset,
                otsSize = otsSize,
                markers = markerParser.markers,
                markersTimeline = markers,
                sections = sectionsMap,
                casm = finalCasm,
                metrics = metrics,
                rawData = data
            )
        } catch (e: Exception) {
            ParserLogger.logError("Failed to parse STY file", e)
            val endTime = System.currentTimeMillis()
            StyFile(
                valid = false,
                name = fileName,
                fileSize = fileSize,
                metrics = ParserMetrics(readTimeMs = endTime - startTime, errorsCount = errors + 1),
                rawData = data,
                errorMessage = e.message ?: "Unknown parsing error"
            )
        }
    }

    private fun sanitizeData(raw: ByteArray): ByteArray {
        var hasCorruption = false
        for (i in 0 until raw.size - 2) {
            if ((raw[i].toInt() and 0xFF) == 0xEF && 
                (raw[i + 1].toInt() and 0xFF) == 0xBF && 
                (raw[i + 2].toInt() and 0xFF) == 0xBD) {
                hasCorruption = true
                break
            }
        }
        if (!hasCorruption) return raw
        
        val result = mutableListOf<Byte>()
        var i = 0
        while (i < raw.size) {
            if (i + 2 < raw.size && 
                (raw[i].toInt() and 0xFF) == 0xEF && 
                (raw[i + 1].toInt() and 0xFF) == 0xBF && 
                (raw[i + 2].toInt() and 0xFF) == 0xBD) {
                result.add(0xFF.toByte())
                i += 3
            } else {
                result.add(raw[i])
                i++
            }
        }
        return result.toByteArray()
    }

    private fun indexOf(data: ByteArray, target: ByteArray): Int {
        if (target.isEmpty() || data.size < target.size) return -1
        for (i in 0..data.size - target.size) {
            var found = true
            for (j in target.indices) {
                if (data[i + j] != target[j]) {
                    found = false
                    break
                }
            }
            if (found) return i
        }
        return -1
    }

    private fun getInt(data: ByteArray, offset: Int): Int {
        if (offset + 3 >= data.size) return 0
        return ((data[offset].toInt() and 0xFF) shl 24) or
               ((data[offset + 1].toInt() and 0xFF) shl 16) or
               ((data[offset + 2].toInt() and 0xFF) shl 8) or
               (data[offset + 3].toInt() and 0xFF)
    }

    /**
     * Extracts 12-bit noteMuteMask (bytes 11..12), 34-bit chordMuteMask (bytes 13..17),
     * sourceChordRoot (byte 18), sourceChordType (byte 19), and SFF2 Ctab2/Ctb2 3-range rules
     * (middleLowNote at byte 20, middleHighNote at byte 21, Low [22..27], Mid [28..33], High [34..39] + Cntt)
     * from RawCtb2Dump hex payloads without modifying CasmParser.kt.
     */
    private fun enrichCasmWithMuteMasks(casm: StyleCasm): StyleCasm {
        val rawCsegList = casm.rawDump?.csegList ?: return casm
        if (rawCsegList.isEmpty() || casm.sections.isEmpty()) return casm

        val rootNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

        // Regra de Fallback para NTT > 5 da jmseq.dll (0x100592E9..0x10059323)
        fun resolveOmb11Ntt(rawNttByte: Int, destChannel: Int): Pair<Boolean, com.example.domain.models.NTT> {
            val bassOn = (rawNttByte and 0x80) != 0
            val nttVal = rawNttByte and 0x7F
            val effectiveNttId = if (nttVal > 5) {
                when (destChannel) {
                    8, 9 -> 0 // Bypass (Canais 9 e 10 - Bateria/Percussao)
                    10 -> 3   // Bass (Canal 11 - Baixo)
                    else -> 2 // Chord (Canais 12 a 16 - Acordes/Pad/Phrase)
                }
            } else {
                nttVal
            }
            return Pair(bassOn, com.example.domain.models.NTT.fromId(effectiveNttId))
        }

        fun resolveOmb11Ntr(rawNtrByte: Int, destChannel: Int): com.example.domain.models.NTR {
            if (destChannel == 8 || destChannel == 9) return com.example.domain.models.NTR.BYPASS
            val raw = rawNtrByte and 0xFF
            val clampedNtr = if (raw > 2) 0 else raw
            return com.example.domain.models.NTR.fromId(clampedNtr)
        }

        fun parseZoneRule(
            bytes: List<Int>,
            offset: Int,
            destChannel: Int,
            fallbackBassOn: Boolean,
            cnttOverride: Pair<Boolean, com.example.domain.models.NTT>?
        ): com.example.domain.models.Ctab2ZoneRule {
            val ntr = resolveOmb11Ntr(bytes[offset], destChannel)
            val rawNtt = bytes[offset + 1] and 0xFF
            val highKey = (bytes[offset + 2] and 0xFF).coerceIn(0, 11)
            val lowLim = (bytes[offset + 3] and 0xFF).coerceIn(0, 127)
            val highLim = (bytes[offset + 4] and 0xFF).coerceIn(0, 127)
            val rtrId = bytes[offset + 5] and 0xFF
            val (bassOnFromNtt, resolvedNtt) = resolveOmb11Ntt(rawNtt, destChannel)
            val bassOnFinal = bassOnFromNtt || fallbackBassOn || (cnttOverride?.first == true)
            val nttFinal = cnttOverride?.second ?: resolvedNtt
            return com.example.domain.models.Ctab2ZoneRule(
                ntr = ntr,
                ntt = nttFinal,
                highKey = highKey,
                noteLowLimit = minOf(lowLim, highLim),
                noteHighLimit = maxOf(lowLim, highLim),
                retriggerRule = com.example.domain.models.RTR.fromId(rtrId),
                isBassOn = bassOnFinal
            )
        }

        fun extractCnttFromTail(bytes: List<Int>, startIdx: Int, destChannel: Int): Pair<Boolean, com.example.domain.models.NTT>? {
            var pos = startIdx
            while (pos + 8 <= bytes.size) {
                val c0 = (bytes[pos] and 0xFF).toChar()
                val c1 = (bytes[pos + 1] and 0xFF).toChar()
                val c2 = (bytes[pos + 2] and 0xFF).toChar()
                val c3 = (bytes[pos + 3] and 0xFF).toChar()
                val len = ((bytes[pos + 4] and 0xFF) shl 24) or
                    ((bytes[pos + 5] and 0xFF) shl 16) or
                    ((bytes[pos + 6] and 0xFF) shl 8) or
                    (bytes[pos + 7] and 0xFF)
                if (len < 0 || pos + 8 + len > bytes.size) break
                if (c0 == 'C' && c1 == 'n' && c2 == 't' && c3 == 't' && len >= 1) {
                    val rawByte = if (len >= 2 && pos + 9 < bytes.size) (bytes[pos + 9] and 0xFF) else (bytes[pos + 8] and 0xFF)
                    return resolveOmb11Ntt(rawByte, destChannel)
                }
                pos += 8 + len
            }
            return null
        }

        // Map identity of each CasmSection.channels list to its corresponding RawCsegDump
        val distinctChannelLists = ArrayList<List<CasmChannel>>()
        for (sec in casm.sections) {
            if (distinctChannelLists.none { it === sec.channels }) {
                distinctChannelLists.add(sec.channels)
            }
        }

        val enrichedListByIdentity = java.util.IdentityHashMap<List<CasmChannel>, List<CasmChannel>>()
        for (idx in distinctChannelLists.indices) {
            val origChannels = distinctChannelLists[idx]
            val rawCtb2s = rawCsegList.getOrNull(idx)?.ctb2List
            if (rawCtb2s == null) {
                enrichedListByIdentity[origChannels] = origChannels
                continue
            }
            val updated = origChannels.mapIndexed { chIdx, ch ->
                val rawDump = rawCtb2s.getOrNull(chIdx)
                if (rawDump != null && rawDump.rawBytesHex.isNotBlank()) {
                    val bytes = rawDump.rawBytesHex.split(" ")
                        .filter { it.isNotBlank() }
                        .mapNotNull { it.toIntOrNull(16) }
                    if (bytes.size >= 18) {
                        val rawNoteMask = ((bytes[11] and 0xFF) shl 8) or (bytes[12] and 0xFF)
                        val rawChordMask = ((bytes[13].toLong() and 0xFFL) shl 32) or
                            ((bytes[14].toLong() and 0xFFL) shl 24) or
                            ((bytes[15].toLong() and 0xFFL) shl 16) or
                            ((bytes[16].toLong() and 0xFFL) shl 8) or
                            (bytes[17].toLong() and 0xFFL)
                        val noteMask = if (rawNoteMask == 0) 0x0FFF else (rawNoteMask and 0x0FFF)
                        val chordMask = if (rawChordMask == 0L) 0x3FFFFFFFFL else (rawChordMask and 0x3FFFFFFFFL)
                        val srcRootIdx = if (bytes.size > 18) (bytes[18] and 0xFF) else -1
                        val srcTypeIdx = if (bytes.size > 19) (bytes[19] and 0xFF) else -1
                        val resolvedRoot = if (srcRootIdx in 0..11) rootNames[srcRootIdx] else ch.sourceChordRoot
                        val resolvedType = if (srcTypeIdx in 0..33) {
                            com.example.domain.models.ChordType.fromYamahaId(srcTypeIdx).displayName
                        } else {
                            ch.sourceChordType
                        }

                        // Caso 1: Bloco Ctb2 completo de 40+ bytes (Low [22..27], Mid [28..33], High [34..39])
                        if (bytes.size >= 40) {
                            val midLow = (bytes[20] and 0xFF).coerceIn(0, 127)
                            val midHigh = (bytes[21] and 0xFF).coerceIn(midLow, 127)
                            val cnttOverride = extractCnttFromTail(bytes, 40, ch.destChannel)
                            val isBassDest = (ch.destChannel == 10)
                            val lowRule = parseZoneRule(bytes, 22, ch.destChannel, isBassDest, cnttOverride)
                            val midRule = parseZoneRule(bytes, 28, ch.destChannel, isBassDest, cnttOverride)
                            val highRule = parseZoneRule(bytes, 34, ch.destChannel, isBassDest, cnttOverride)
                            ch.copy(
                                sourceChordRoot = resolvedRoot,
                                sourceChordType = resolvedType,
                                ntr = midRule.ntr,
                                ntt = midRule.ntt,
                                highKey = midRule.highKey,
                                noteLowLimit = midRule.noteLowLimit,
                                noteHighLimit = midRule.noteHighLimit,
                                retriggerRule = midRule.retriggerRule,
                                isBassOn = midRule.isBassOn || ch.isBassOn,
                                noteMuteMask = noteMask,
                                chordMuteMask = chordMask,
                                middleLowNote = midLow,
                                middleHighNote = midHigh,
                                lowZoneRule = lowRule,
                                midZoneRule = midRule,
                                highZoneRule = highRule
                            )
                        } else if (bytes.size >= 28) {
                            // Caso 2: Layout Ctb2 compacto de 28 bytes (0x1C):
                            // Suporta tanto 0x14=NTR, 0x15..0x16=midLow/midHigh (jmseq.dll 0x10058F92)
                            // quanto 0x14..0x15=midLow/midHigh, 0x16=NTR (SFF2 1-zone).
                            val isOmbCompactOrder = (bytes[22] and 0xFF) > 4
                            val ntrByte = if (isOmbCompactOrder) bytes[20] else bytes[22]
                            val midLow = (if (isOmbCompactOrder) bytes[21] else bytes[20]).and(0xFF).coerceIn(0, 127)
                            val midHigh = (if (isOmbCompactOrder) bytes[22] else bytes[21]).and(0xFF).coerceIn(midLow, 127)
                            val ntrResolved = resolveOmb11Ntr(ntrByte, ch.destChannel)
                            val (bassOnFromNtt, nttResolved) = resolveOmb11Ntt(bytes[23] and 0xFF, ch.destChannel)
                            val highKey = (bytes[24] and 0xFF).coerceIn(0, 11)
                            val lowLim = (bytes[25] and 0xFF).coerceIn(0, 127)
                            val highLim = (bytes[26] and 0xFF).coerceIn(0, 127)
                            val rtrResolved = com.example.domain.models.RTR.fromId(bytes[27] and 0xFF)
                            val cnttOverride = extractCnttFromTail(bytes, 28, ch.destChannel)
                            ch.copy(
                                sourceChordRoot = resolvedRoot,
                                sourceChordType = resolvedType,
                                ntr = ntrResolved,
                                ntt = cnttOverride?.second ?: nttResolved,
                                highKey = highKey,
                                noteLowLimit = minOf(lowLim, highLim),
                                noteHighLimit = maxOf(lowLim, highLim),
                                retriggerRule = rtrResolved,
                                isBassOn = cnttOverride?.first ?: (bassOnFromNtt || ch.isBassOn || ch.destChannel == 10),
                                noteMuteMask = noteMask,
                                chordMuteMask = chordMask,
                                middleLowNote = midLow,
                                middleHighNote = midHigh
                            )
                        } else {
                            // Caso 3: Layout Ctab clássico SFF1 (26 bytes: 0x14=NTR, 0x15=NTT, 0x16=highKey, 0x17=low, 0x18=high, 0x19=RTR)
                            val cnttOverride = if (bytes.size > 26) extractCnttFromTail(bytes, 26, ch.destChannel) else null
                            val ntrResolved = if (bytes.size > 20) resolveOmb11Ntr(bytes[20], ch.destChannel) else ch.ntr
                            val (bassOnFromNtt, nttResolved) = if (bytes.size > 21) {
                                resolveOmb11Ntt(bytes[21] and 0xFF, ch.destChannel)
                            } else {
                                Pair(ch.isBassOn, ch.ntt)
                            }
                            ch.copy(
                                sourceChordRoot = resolvedRoot,
                                sourceChordType = resolvedType,
                                ntr = ntrResolved,
                                ntt = cnttOverride?.second ?: nttResolved,
                                isBassOn = cnttOverride?.first ?: (bassOnFromNtt || ch.isBassOn),
                                noteMuteMask = noteMask,
                                chordMuteMask = chordMask
                            )
                        }
                    } else {
                        ch
                    }
                } else {
                    ch
                }
            }
            enrichedListByIdentity[origChannels] = updated
        }

        val enrichedSections = casm.sections.map { sec ->
            val updatedChannels = enrichedListByIdentity[sec.channels] ?: sec.channels
            sec.copy(channels = updatedChannels)
        }
        return casm.copy(sections = enrichedSections)
    }
}
