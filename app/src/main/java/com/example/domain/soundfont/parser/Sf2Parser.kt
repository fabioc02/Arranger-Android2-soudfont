package com.example.domain.soundfont.parser

import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.LoopMode
import com.example.domain.soundfont.model.SampleBuffer
import com.example.domain.soundfont.model.SampleHeader
import com.example.domain.soundfont.model.SoundFontMetadata
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.StereoChannel
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Ultra-fast SoundFont 2 (SF2 v2.04) binary metadata parser and lazy on-demand sample reader.
 * 
 * Features:
 * 1. Zero-RAM indexing: reads only 'pdta' headers (< 50 KB) without loading the 11.5 MB 'smpl' PCM data.
 * 2. Full EMU8000 / Korg Triton stereo zone support (Left/Right sample pairs with stereo linking).
 * 3. Lazy Sample Streaming: seeks directly to sample offsets on demand when a preset is activated.
 */
object Sf2Parser {

    private data class RawGenerator(val oper: Int, val amount: Short)

    private data class RawBag(val genNdx: Int, val modNdx: Int)

    private data class RawPresetHeader(
        val name: String,
        val preset: Int,
        val bank: Int,
        val bagNdx: Int
    )

    private data class RawInstrumentHeader(
        val name: String,
        val bagNdx: Int
    )

    fun parseMetadata(file: File): SoundFontMetadata {
        RandomAccessFile(file, "r").use { raf ->
            val riff = readAscii(raf, 4)
            require(riff == "RIFF") { "Not a RIFF file: $riff" }
            val fileSize = readUInt32(raf)
            val sfbk = readAscii(raf, 4)
            require(sfbk == "sfbk") { "Not a SoundFont bank: $sfbk" }

            var sfName = file.nameWithoutExtension
            var smplOffset = 0L
            var smplLength = 0L

            var rawPresets = emptyList<RawPresetHeader>()
            var pBags = emptyList<RawBag>()
            var pGens = emptyList<RawGenerator>()
            var rawInstruments = emptyList<RawInstrumentHeader>()
            var iBags = emptyList<RawBag>()
            var iGens = emptyList<RawGenerator>()
            var sampleHeaders = emptyList<SampleHeader>()

            // Traverse top-level LIST chunks (respecting RIFF 2-byte word alignment for odd-sized chunks)
            val rafLength = raf.length()
            while (raf.filePointer <= rafLength - 8) {
                val chunkType = readAscii(raf, 4)
                val chunkSize = readUInt32(raf)
                if (chunkType.length < 4 || chunkSize < 0L) break
                val paddedChunkSize = chunkSize + (chunkSize and 1L)
                val chunkEnd = (raf.filePointer + paddedChunkSize).coerceIn(raf.filePointer, rafLength)

                if (chunkType == "LIST") {
                    if (raf.filePointer + 4 > chunkEnd) {
                        raf.seek(chunkEnd)
                        continue
                    }
                    val listType = readAscii(raf, 4)
                    when (listType) {
                        "INFO" -> {
                            // Parse metadata strings like INAM
                            while (raf.filePointer <= chunkEnd - 8) {
                                val subId = readAscii(raf, 4)
                                val subSize = readUInt32(raf)
                                if (subId.length < 4 || subSize < 0L) break
                                val paddedSubSize = subSize + (subSize and 1L)
                                val subEnd = (raf.filePointer + paddedSubSize).coerceIn(raf.filePointer, chunkEnd)
                                if (subId == "INAM" && subSize > 0) {
                                    val readable = minOf(subSize, chunkEnd - raf.filePointer, 256L).toInt()
                                    if (readable > 0) {
                                        val nameBytes = ByteArray(readable)
                                        raf.readFully(nameBytes)
                                        val parsedName = String(nameBytes, Charsets.US_ASCII).trimEnd(0.toChar(), ' ')
                                        if (parsedName.isNotEmpty()) sfName = parsedName
                                    }
                                }
                                raf.seek(subEnd)
                            }
                        }
                        "sdta" -> {
                            // Find 'smpl' sub-chunk (and skip 'sm24' or other sub-chunks with proper word alignment)
                            while (raf.filePointer <= chunkEnd - 8) {
                                val subId = readAscii(raf, 4)
                                val subSize = readUInt32(raf)
                                if (subId.length < 4 || subSize < 0L) break
                                val paddedSubSize = subSize + (subSize and 1L)
                                val subEnd = (raf.filePointer + paddedSubSize).coerceIn(raf.filePointer, chunkEnd)
                                if (subId == "smpl") {
                                    smplOffset = raf.filePointer
                                    smplLength = subSize.coerceAtMost(rafLength - smplOffset)
                                }
                                raf.seek(subEnd)
                            }
                        }
                        "pdta" -> {
                            // Parse hydra chunks: phdr, pbag, pmod, pgen, inst, ibag, imod, igen, shdr
                            while (raf.filePointer <= chunkEnd - 8) {
                                val subId = readAscii(raf, 4)
                                val subSize = readUInt32(raf)
                                if (subId.length < 4 || subSize < 0L) break
                                val paddedSubSize = subSize + (subSize and 1L)
                                val subEnd = (raf.filePointer + paddedSubSize).coerceIn(raf.filePointer, chunkEnd)
                                val actualSubSize = minOf(subSize, chunkEnd - raf.filePointer)
                                if (actualSubSize in 1..64_000_000) {
                                    val bytes = ByteArray(actualSubSize.toInt())
                                    raf.readFully(bytes)
                                    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

                                    when (subId) {
                                        "phdr" -> rawPresets = parsePhdr(buf, actualSubSize.toInt())
                                        "pbag" -> pBags = parseBags(buf, actualSubSize.toInt())
                                        "pgen" -> pGens = parseGens(buf, actualSubSize.toInt())
                                        "inst" -> rawInstruments = parseInst(buf, actualSubSize.toInt())
                                        "ibag" -> iBags = parseBags(buf, actualSubSize.toInt())
                                        "igen" -> iGens = parseGens(buf, actualSubSize.toInt())
                                        "shdr" -> sampleHeaders = parseShdr(buf, actualSubSize.toInt())
                                    }
                                }
                                raf.seek(subEnd)
                            }
                        }
                    }
                }
                raf.seek(chunkEnd)
            }

            // Filter out terminal EOS sample header if present
            val validSampleHeaders = sampleHeaders.filter { sh ->
                !sh.name.equals("EOS", ignoreCase = true) && sh.endOffset > sh.startOffset
            }

            // Build Presets & Instrument Zones (tolerant of Python-generated SF2s with or without EOP/EOI terminal records)
            val sampleMap = sampleHeaders.associateBy { it.id }
            val presets = mutableListOf<SoundFontPreset>()

            val effectivePresetCount = when {
                rawPresets.size > 1 && (
                    rawPresets.last().name.equals("EOP", ignoreCase = true) ||
                        rawPresets.last().bagNdx >= pBags.size
                    ) -> rawPresets.size - 1
                else -> rawPresets.size
            }

            val effectiveInstCount = when {
                rawInstruments.size > 1 && (
                    rawInstruments.last().name.equals("EOI", ignoreCase = true) ||
                        rawInstruments.last().bagNdx >= iBags.size
                    ) -> rawInstruments.size - 1
                else -> rawInstruments.size
            }

            for (pIdx in 0 until effectivePresetCount) {
                val pHead = rawPresets[pIdx]
                val pBagStart = pHead.bagNdx.coerceIn(0, pBags.size)
                val rawNextPBag = if (pIdx + 1 < rawPresets.size) rawPresets[pIdx + 1].bagNdx else pBags.size
                val pBagEnd = if (rawNextPBag >= pBagStart) rawNextPBag.coerceAtMost(pBags.size) else pBags.size

                val presetZones = mutableListOf<InstrumentZone>()
                val globalPresetGens = mutableMapOf<Int, Short>()

                for (bIdx in pBagStart until pBagEnd) {
                    val bag = pBags[bIdx]
                    val genStart = bag.genNdx.coerceIn(0, pGens.size)
                    val rawNextGen = if (bIdx + 1 < pBags.size) pBags[bIdx + 1].genNdx else pGens.size
                    val genEnd = if (rawNextGen >= genStart) rawNextGen.coerceAtMost(pGens.size) else pGens.size

                    val localPresetGens = mutableMapOf<Int, Short>()
                    localPresetGens.putAll(globalPresetGens)

                    var instId: Int? = null
                    for (g in genStart until genEnd) {
                        val gen = pGens[g]
                        if (gen.oper == 41) {
                            instId = gen.amount.toInt() and 0xFFFF
                        } else {
                            localPresetGens[gen.oper] = gen.amount
                        }
                    }

                    // If first preset bag has no instrument (oper 41), it is the Global Preset Zone
                    if (instId == null) {
                        if (bIdx == pBagStart) {
                            globalPresetGens.putAll(localPresetGens)
                        }
                        continue
                    }

                    val presetKeyRange = localPresetGens[43]?.toInt()
                    val presetLoKey = if (presetKeyRange != null) (presetKeyRange and 0xFF) else 0
                    val presetHiKey = if (presetKeyRange != null) ((presetKeyRange shr 8) and 0xFF) else 127

                    val presetVelRange = localPresetGens[44]?.toInt()
                    val presetLoVel = if (presetVelRange != null) (presetVelRange and 0xFF) else 0
                    val presetHiVel = if (presetVelRange != null) ((presetVelRange shr 8) and 0xFF) else 127

                    // Additive preset offsets (SF2 v2.04 spec section 8.5)
                    val presetFilterFcOffset = localPresetGens[8]?.toInt() ?: 0
                    val presetPanOffset = (localPresetGens[17]?.toInt() ?: 0) / 500.0f
                    val presetAttackTcOffset = localPresetGens[34]?.toInt() ?: 0
                    val presetHoldTcOffset = localPresetGens[35]?.toInt() ?: 0
                    val presetDecayTcOffset = localPresetGens[36]?.toInt() ?: 0
                    val presetSustainCbOffset = localPresetGens[37]?.toInt() ?: 0
                    val presetReleaseTcOffset = localPresetGens[38]?.toInt() ?: 0
                    val presetAttenCbOffset = localPresetGens[48]?.toInt() ?: 0
                    val presetCoarseTuneOffset = localPresetGens[51]?.toInt() ?: 0
                    val presetFineTuneOffset = localPresetGens[52]?.toInt() ?: 0

                    if (instId in 0 until effectiveInstCount.coerceAtLeast(rawInstruments.size)) {
                        val inst = rawInstruments[instId]
                        val iBagStart = inst.bagNdx.coerceIn(0, iBags.size)
                        val rawNextIBag = if (instId + 1 < rawInstruments.size) rawInstruments[instId + 1].bagNdx else iBags.size
                        val iBagEnd = if (rawNextIBag >= iBagStart) rawNextIBag.coerceAtMost(iBags.size) else iBags.size

                        val globalInstGens = mutableMapOf<Int, Short>()

                        for (ibIdx in iBagStart until iBagEnd) {
                            val iBag = iBags[ibIdx]
                            val iGenStart = iBag.genNdx.coerceIn(0, iGens.size)
                            val rawNextIGen = if (ibIdx + 1 < iBags.size) iBags[ibIdx + 1].genNdx else iGens.size
                            val iGenEnd = if (rawNextIGen >= iGenStart) rawNextIGen.coerceAtMost(iGens.size) else iGens.size

                            val zoneGens = mutableMapOf<Int, Short>()
                            zoneGens.putAll(globalInstGens)

                            var sampleId: Int? = null
                            for (ig in iGenStart until iGenEnd) {
                                val gen = iGens[ig]
                                if (gen.oper == 53) {
                                    sampleId = gen.amount.toInt() and 0xFFFF
                                } else {
                                    zoneGens[gen.oper] = gen.amount
                                }
                            }

                            // If first instrument bag has no sampleID (oper 53), it is the Global Instrument Zone
                            if (sampleId == null) {
                                if (ibIdx == iBagStart) {
                                    globalInstGens.putAll(zoneGens)
                                }
                                continue
                            }

                            val instKeyRange = zoneGens[43]?.toInt()
                            val rawLoKey = if (instKeyRange != null) (instKeyRange and 0xFF) else 0
                            val rawHiKey = if (instKeyRange != null) ((instKeyRange shr 8) and 0xFF) else 127
                            val zoneLoKey = minOf(rawLoKey, rawHiKey).coerceAtLeast(minOf(presetLoKey, presetHiKey))
                            val zoneHiKey = maxOf(rawLoKey, rawHiKey).coerceAtMost(maxOf(presetLoKey, presetHiKey))
                            if (zoneLoKey > zoneHiKey) continue

                            val instVelRange = zoneGens[44]?.toInt()
                            val rawLoVel = if (instVelRange != null) (instVelRange and 0xFF) else 0
                            val rawHiVel = if (instVelRange != null) ((instVelRange shr 8) and 0xFF) else 127
                            val zoneLoVel = minOf(rawLoVel, rawHiVel).coerceAtLeast(minOf(presetLoVel, presetHiVel))
                            val zoneHiVel = maxOf(rawLoVel, rawHiVel).coerceAtMost(maxOf(presetLoVel, presetHiVel))
                            if (zoneLoVel > zoneHiVel) continue

                            val rootKeyGen = zoneGens[58]?.toInt()
                            val rootKey = if (rootKeyGen != null && (rootKeyGen and 0xFF) in 0..127) (rootKeyGen and 0xFF) else -1

                            // SF2 v2.04 Spec: 51 = coarseTune (semitones), 52 = fineTune (cents)
                            val coarseTune = (zoneGens[51]?.toInt() ?: 0) + presetCoarseTuneOffset
                            val fineTune = (zoneGens[52]?.toInt() ?: 0) + presetFineTuneOffset

                            // SF2 v2.04 Spec: 8 = initialFilterFc (1500..13500 cents), 57 = exclusiveClass (choke group)
                            val filterFcCents = ((zoneGens[8]?.toInt() ?: 13500) + presetFilterFcOffset).coerceIn(1500, 13500)
                            val filterCutoffHz = if (filterFcCents >= 13490) {
                                20000.0f
                            } else {
                                (8.1757989156 * Math.pow(2.0, filterFcCents / 1200.0)).toFloat().coerceIn(80.0f, 20000.0f)
                            }
                            val exclusiveClass = (zoneGens[57]?.toInt() ?: 0).coerceIn(0, 127)

                            // SF2 v2.04 Spec: 17 = pan (-500 to +500, units of 0.1%)
                            val hasExplicitPan = zoneGens.containsKey(17) || localPresetGens.containsKey(17)
                            val rawPan = ((zoneGens[17]?.toInt() ?: 0) / 500.0f) + presetPanOffset
                            val pan = rawPan.coerceIn(-1.0f, 1.0f)

                            // SF2 v2.04 Spec: 54 = sampleModes (0 = no loop, 1 = continuous loop, 3 = loop during release)
                            val modeVal = (zoneGens[54]?.toInt() ?: 0) and 0x03
                            val loopMode = when (modeVal) {
                                1 -> LoopMode.CONTINUOUS_LOOP
                                3 -> LoopMode.LOOP_DURING_RELEASE
                                else -> LoopMode.NO_LOOP
                            }

                            // SF2 v2.04 Spec Volume Envelope:
                            val attackTc = (zoneGens[34]?.toInt() ?: -12000) + presetAttackTcOffset
                            val holdTc = (zoneGens[35]?.toInt() ?: -12000) + presetHoldTcOffset
                            val decayTc = (zoneGens[36]?.toInt() ?: -12000) + presetDecayTcOffset
                            val sustainCb = ((zoneGens[37]?.toInt() ?: 0) + presetSustainCbOffset).coerceIn(0, 1000)
                            val releaseTc = (zoneGens[38]?.toInt() ?: -3000) + presetReleaseTcOffset
                            val attenCb = ((zoneGens[48]?.toInt() ?: 0) + presetAttenCbOffset).coerceIn(0, 1440)

                            val attackSec = timecentsToSec(attackTc).coerceIn(0.001f, 10.0f)
                            val holdSec = if (holdTc > -11000) timecentsToSec(holdTc).coerceIn(0.0f, 10.0f) else 0.0f
                            val rawDecaySec = (holdSec + timecentsToSec(decayTc)).coerceIn(0.01f, 30.0f)
                            val rawSustainLevel = if (sustainCb >= 960) 0.0f else Math.pow(10.0, -sustainCb / 200.0).toFloat().coerceIn(0.0f, 1.0f)
                            val releaseSec = timecentsToSec(releaseTc).coerceIn(0.015f, 20.0f)
                            val attenuationDb = attenCb / 10.0f

                            val sh = sampleMap[sampleId]
                            val hasValidLoopRange = sh != null && (
                                (sh.startLoop >= sh.startOffset && sh.endLoop > sh.startLoop) ||
                                    (sh.startLoop < sh.startOffset && sh.endLoop > sh.startLoop && sh.endLoop <= (sh.endOffset - sh.startOffset))
                                )
                            val effectiveLoopMode = if (hasValidLoopRange) {
                                loopMode
                            } else {
                                LoopMode.NO_LOOP
                            }

                            val isLikelyPiano = sfName.contains("piano", ignoreCase = true) ||
                                pHead.name.contains("piano", ignoreCase = true) ||
                                sh?.name?.contains("piano", ignoreCase = true) == true
                            val decaySec = rawDecaySec
                            val sustainLevel = if (effectiveLoopMode != LoopMode.NO_LOOP && !isLikelyPiano && rawSustainLevel < 0.05f && rawDecaySec < 2.5f) {
                                1.0f
                            } else {
                                rawSustainLevel
                            }

                            val effectivePan = if (!hasExplicitPan && sh != null) {
                                when (sh.stereoChannel) {
                                    StereoChannel.LEFT -> -1.0f
                                    StereoChannel.RIGHT -> 1.0f
                                    StereoChannel.MONO -> 0.0f
                                }
                            } else {
                                pan
                            }

                            val zone = InstrumentZone(
                                lowKey = zoneLoKey,
                                highKey = zoneHiKey,
                                lowVel = zoneLoVel,
                                highVel = zoneHiVel,
                                rootKey = rootKey,
                                fineTuneCents = fineTune,
                                coarseTuneSemitones = coarseTune,
                                pan = effectivePan,
                                sampleId = sampleId,
                                sampleHeader = sh,
                                loopMode = effectiveLoopMode,
                                attackSec = attackSec,
                                decaySec = decaySec,
                                sustainLevel = sustainLevel,
                                releaseSec = releaseSec,
                                attenuationDb = attenuationDb,
                                filterCutoffHz = filterCutoffHz,
                                exclusiveClass = exclusiveClass
                            )
                            presetZones.add(zone)
                        }
                    }
                }

                if (presetZones.isNotEmpty()) {
                    val isStereo = presetZones.any { it.isStereoLeft || it.isStereoRight }
                    presets.add(
                        SoundFontPreset(
                            bank = pHead.bank,
                            program = pHead.preset,
                            name = pHead.name.ifBlank { sfName },
                            zones = presetZones,
                            isStereo = isStereo
                        )
                    )
                }
            }

            // Fallback recovery: if a custom Python SF2 generator wrote unusual pbag/ibag indices leaving presets empty,
            // build zones directly from iBags/iGens or validSampleHeaders so the SoundFont ALWAYS opens and plays!
            if (presets.isEmpty() && validSampleHeaders.isNotEmpty()) {
                val fallbackZones = mutableListOf<InstrumentZone>()
                for (ibIdx in iBags.indices) {
                    val iBag = iBags[ibIdx]
                    val iGenStart = iBag.genNdx.coerceIn(0, iGens.size)
                    val rawNextIGen = if (ibIdx + 1 < iBags.size) iBags[ibIdx + 1].genNdx else iGens.size
                    val iGenEnd = if (rawNextIGen >= iGenStart) rawNextIGen.coerceAtMost(iGens.size) else iGens.size
                    val zoneGens = mutableMapOf<Int, Short>()
                    var sampleId: Int? = null
                    for (ig in iGenStart until iGenEnd) {
                        val gen = iGens[ig]
                        if (gen.oper == 53) sampleId = gen.amount.toInt() and 0xFFFF
                        else zoneGens[gen.oper] = gen.amount
                    }
                    val sh = if (sampleId != null) sampleMap[sampleId] else null
                    if (sh != null && sh.endOffset > sh.startOffset) {
                        val kr = zoneGens[43]?.toInt()
                        val loK = if (kr != null) minOf(kr and 0xFF, (kr shr 8) and 0xFF) else 0
                        val hiK = if (kr != null) maxOf(kr and 0xFF, (kr shr 8) and 0xFF) else 127
                        val rkGen = zoneGens[58]?.toInt()
                        val rk = if (rkGen != null && (rkGen and 0xFF) in 0..127) (rkGen and 0xFF) else sh.originalPitch
                        val pan = if (zoneGens.containsKey(17)) {
                            ((zoneGens[17]?.toInt() ?: 0) / 500.0f).coerceIn(-1f, 1f)
                        } else {
                            when (sh.stereoChannel) {
                                StereoChannel.LEFT -> -1.0f
                                StereoChannel.RIGHT -> 1.0f
                                StereoChannel.MONO -> 0.0f
                            }
                        }
                        val releaseTc = zoneGens[38]?.toInt() ?: -1200
                        val relSec = timecentsToSec(releaseTc).coerceIn(0.05f, 10.0f)
                        val modeVal = (zoneGens[54]?.toInt() ?: 0) and 0x03
                        val lMode = if (modeVal == 1 || modeVal == 3) LoopMode.CONTINUOUS_LOOP else LoopMode.NO_LOOP
                        fallbackZones.add(
                            InstrumentZone(
                                lowKey = loK,
                                highKey = hiK,
                                lowVel = 0,
                                highVel = 127,
                                rootKey = rk,
                                pan = pan,
                                sampleId = sh.id,
                                sampleHeader = sh,
                                loopMode = lMode,
                                attackSec = 0.002f,
                                decaySec = 1.2f,
                                sustainLevel = 0.9f,
                                releaseSec = relSec
                            )
                        )
                    }
                }

                if (fallbackZones.isEmpty()) {
                    // Direct sample header mapping sorted by originalPitch
                    val sorted = validSampleHeaders.sortedBy { it.originalPitch }
                    for (sh in sorted) {
                        val rk = sh.originalPitch.coerceIn(0, 127)
                        val pan = when (sh.stereoChannel) {
                            StereoChannel.LEFT -> -1.0f
                            StereoChannel.RIGHT -> 1.0f
                            StereoChannel.MONO -> 0.0f
                        }
                        fallbackZones.add(
                            InstrumentZone(
                                lowKey = (rk - 2).coerceIn(0, 127),
                                highKey = (rk + 2).coerceIn(0, 127),
                                lowVel = 0,
                                highVel = 127,
                                rootKey = rk,
                                pan = pan,
                                sampleId = sh.id,
                                sampleHeader = sh,
                                loopMode = if (sh.endLoop > sh.startLoop) LoopMode.CONTINUOUS_LOOP else LoopMode.NO_LOOP,
                                attackSec = 0.002f,
                                decaySec = 1.5f,
                                sustainLevel = 0.9f,
                                releaseSec = 1.2f
                            )
                        )
                    }
                }

                if (fallbackZones.isNotEmpty()) {
                    presets.add(
                        SoundFontPreset(
                            bank = 0,
                            program = 0,
                            name = sfName,
                            zones = fallbackZones,
                            isStereo = fallbackZones.any { it.isStereoLeft || it.isStereoRight }
                        )
                    )
                }
            }

            val hasAnyStereo = presets.any { it.isStereo } || validSampleHeaders.any { it.isStereo }

            return SoundFontMetadata(
                name = sfName,
                filePath = file.absolutePath,
                type = SoundFontType.SF2,
                presets = presets,
                totalSamplesCount = validSampleHeaders.size,
                smplChunkOffset = smplOffset,
                smplChunkLength = smplLength,
                isStereo = hasAnyStereo
            )
        }
    }

    /**
     * Prepares 16-bit PCM audio samples for all zones in a preset.
     *
     * CRITICAL ANTI-OOM ARCHITECTURE:
     * When the native C++ Oboe engine ([com.example.domain.audio.NativeAudioBridge.isLoaded]) is active,
     * this method does NOT allocate FloatArrays on the Android JVM Heap! Instead, it records the exact
     * file offset and sample length so C++ [SynthCore::registerSampleFromFile] reads the 16-bit PCM directly
     * into native C++ memory. This allows opening 51.9 MB, 76.5 MB, or 200+ MB SoundFonts with 0 MB of JVM heap usage!
     */
    fun loadSamplesForPreset(
        file: File,
        metadata: SoundFontMetadata,
        preset: SoundFontPreset
    ): Map<Int, SampleBuffer> {
        val cache = mutableMapOf<Int, SampleBuffer>()
        if (metadata.smplChunkOffset <= 0L || !file.exists()) {
            return cache
        }

        val useDirectNativeFileLoader = com.example.domain.audio.NativeAudioBridge.isLoaded

        try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                val chunkBytes = if (useDirectNativeFileLoader) null else ByteArray(65536)
                val chunkBuf = chunkBytes?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }

                for (zone in preset.zones) {
                    val sh = zone.sampleHeader ?: continue
                    val existing = cache[sh.id]
                    if (existing != null) {
                        zone.sampleBuffer = existing
                        continue
                    }

                    try {
                        val numSamples = (sh.endOffset - sh.startOffset).toInt()
                        val fileByteOffset = metadata.smplChunkOffset + sh.startOffset * 2L

                        if (numSamples <= 0 || fileByteOffset < 0 || fileByteOffset >= fileLen) {
                            continue
                        }

                        val maxReadableBytes = (fileLen - fileByteOffset).coerceAtLeast(0)
                        val safeNumSamples = minOf(numSamples.toLong(), maxReadableBytes / 2L, 16_000_000L).toInt()
                        if (safeNumSamples <= 0) {
                            continue
                        }

                        // Support both absolute SF2 loop offsets (>= sh.startOffset) and relative loop offsets (0..numSamples)
                        val loopStartRaw = if (sh.startLoop >= sh.startOffset) {
                            (sh.startLoop - sh.startOffset).toInt()
                        } else {
                            sh.startLoop.toInt()
                        }
                        val loopEndRaw = if (sh.endLoop >= sh.startOffset && sh.endLoop <= sh.endOffset) {
                            (sh.endLoop - sh.startOffset).toInt()
                        } else if (sh.endLoop in 1..safeNumSamples.toLong()) {
                            sh.endLoop.toInt()
                        } else {
                            0
                        }
                        val loopStartIdx = loopStartRaw.coerceIn(0, (safeNumSamples - 1).coerceAtLeast(0))
                        val loopEndIdx = loopEndRaw.coerceIn(loopStartIdx, safeNumSamples)

                        val floatData: FloatArray
                        if (useDirectNativeFileLoader) {
                            // ZERO JVM HEAP ALLOCATION: C++ Oboe loads 16-bit PCM directly from fileByteOffset!
                            floatData = FloatArray(0)
                        } else {
                            raf.seek(fileByteOffset)
                            floatData = FloatArray(safeNumSamples)
                            var samplesRead = 0
                            val cb = chunkBytes!!
                            val buf = chunkBuf!!
                            while (samplesRead < safeNumSamples) {
                                val samplesToRead = minOf(safeNumSamples - samplesRead, cb.size / 2)
                                val bytesToRead = samplesToRead * 2
                                raf.readFully(cb, 0, bytesToRead)
                                buf.position(0)
                                buf.limit(bytesToRead)
                                for (i in 0 until samplesToRead) {
                                    floatData[samplesRead + i] = buf.short / 32768.0f
                                }
                                samplesRead += samplesToRead
                            }
                        }

                        val loadedBuffer = SampleBuffer(
                            id = sh.id,
                            name = sh.name,
                            data = floatData,
                            sampleRate = if (sh.sampleRate in 4000..192000) sh.sampleRate else 48000,
                            rootKey = if (sh.originalPitch in 0..127) sh.originalPitch else 60,
                            tuningCents = sh.pitchCorrection,
                            isLooped = loopEndIdx > loopStartIdx && zone.loopMode != LoopMode.NO_LOOP,
                            loopStart = loopStartIdx,
                            loopEnd = loopEndIdx,
                            stereoChannel = sh.stereoChannel,
                            filePath = file.absolutePath,
                            fileByteOffset = fileByteOffset,
                            sampleCount = safeNumSamples
                        )
                        cache[sh.id] = loadedBuffer
                        zone.sampleBuffer = loadedBuffer
                    } catch (t: Throwable) {
                        android.util.Log.e("Sf2Parser", "Error loading sample id ${sh.id} in ${file.name}: ${t.message}")
                    }
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e("Sf2Parser", "Error reading SF2 file ${file.absolutePath}: ${t.message}")
        }
        return cache
    }

    private fun parsePhdr(buf: ByteBuffer, size: Int): List<RawPresetHeader> {
        val count = size / 38
        val list = mutableListOf<RawPresetHeader>()
        for (i in 0 until count) {
            val nameBytes = ByteArray(20)
            buf.get(nameBytes)
            val name = String(nameBytes, Charsets.US_ASCII).trimEnd(0.toChar(), ' ')
            val preset = buf.short.toInt() and 0xFFFF
            val bank = buf.short.toInt() and 0xFFFF
            val bagNdx = buf.short.toInt() and 0xFFFF
            buf.int // library
            buf.int // genre
            buf.int // morphology
            list.add(RawPresetHeader(name, preset, bank, bagNdx))
        }
        return list
    }

    private fun parseInst(buf: ByteBuffer, size: Int): List<RawInstrumentHeader> {
        val count = size / 22
        val list = mutableListOf<RawInstrumentHeader>()
        for (i in 0 until count) {
            val nameBytes = ByteArray(20)
            buf.get(nameBytes)
            val name = String(nameBytes, Charsets.US_ASCII).trimEnd(0.toChar(), ' ')
            val bagNdx = buf.short.toInt() and 0xFFFF
            list.add(RawInstrumentHeader(name, bagNdx))
        }
        return list
    }

    private fun parseBags(buf: ByteBuffer, size: Int): List<RawBag> {
        val count = size / 4
        val list = mutableListOf<RawBag>()
        for (i in 0 until count) {
            val genNdx = buf.short.toInt() and 0xFFFF
            val modNdx = buf.short.toInt() and 0xFFFF
            list.add(RawBag(genNdx, modNdx))
        }
        return list
    }

    private fun parseGens(buf: ByteBuffer, size: Int): List<RawGenerator> {
        val count = size / 4
        val list = mutableListOf<RawGenerator>()
        for (i in 0 until count) {
            val oper = buf.short.toInt() and 0xFFFF
            val amount = buf.short
            list.add(RawGenerator(oper, amount))
        }
        return list
    }

    private fun parseShdr(buf: ByteBuffer, size: Int): List<SampleHeader> {
        val count = size / 46
        val list = mutableListOf<SampleHeader>()
        for (i in 0 until count) {
            val nameBytes = ByteArray(20)
            buf.get(nameBytes)
            val name = String(nameBytes, Charsets.US_ASCII).trimEnd(0.toChar(), ' ')
            val start = readUInt32(buf)
            val end = readUInt32(buf)
            val startLoop = readUInt32(buf)
            val endLoop = readUInt32(buf)
            val sampleRate = readUInt32(buf).toInt()
            val originalPitch = buf.get().toInt() and 0xFF
            val pitchCorrection = buf.get().toInt() // signed cents (-99..99)
            val sampleLink = buf.short.toInt() and 0xFFFF
            val sampleType = buf.short.toInt() and 0xFFFF

            list.add(
                SampleHeader(
                    id = i,
                    name = name,
                    startOffset = start,
                    endOffset = end,
                    startLoop = startLoop,
                    endLoop = endLoop,
                    sampleRate = sampleRate,
                    originalPitch = originalPitch,
                    pitchCorrection = pitchCorrection,
                    sampleLink = sampleLink,
                    sampleType = sampleType
                )
            )
        }
        return list
    }

    private fun timecentsToSec(timecents: Int): Float {
        if (timecents <= -32768) return 0.001f
        return Math.pow(2.0, timecents / 1200.0).toFloat().coerceIn(0.0001f, 30.0f)
    }

    private fun readAscii(raf: RandomAccessFile, length: Int): String {
        val bytes = ByteArray(length)
        val n = raf.read(bytes)
        if (n < length) return ""
        return String(bytes, Charsets.US_ASCII)
    }

    private fun readUInt32(raf: RandomAccessFile): Long {
        val b0 = raf.read()
        val b1 = raf.read()
        val b2 = raf.read()
        val b3 = raf.read()
        if ((b0 or b1 or b2 or b3) < 0) return -1L
        return ((b3.toLong() and 0xFF) shl 24) or
            ((b2.toLong() and 0xFF) shl 16) or
            ((b1.toLong() and 0xFF) shl 8) or
            (b0.toLong() and 0xFF)
    }

    private fun readUInt32(buf: ByteBuffer): Long {
        return buf.int.toLong() and 0xFFFFFFFFL
    }
}
