package com.example.domain.audio

/**
 * JNI bridge to the high-performance C++ / Oboe sound engine.
 * Provides ultra-low latency real-time synthesis and sample playback.
 * Fully safe on both Android runtime and host JVM unit tests.
 */
object NativeAudioBridge {
    private const val TAG = "NativeAudioBridge"

    private val isAndroidRuntime: Boolean = try {
        System.getProperty("java.vm.name")?.contains("Dalvik", ignoreCase = true) == true
    } catch (_: Throwable) {
        false
    }

    var isLoaded: Boolean = false
        private set

    private fun logI(msg: String) {
        if (isAndroidRuntime) {
            try { android.util.Log.i(TAG, msg) } catch (_: Throwable) { println("[$TAG] $msg") }
        } else {
            println("[$TAG] $msg")
        }
    }

    private fun logW(msg: String) {
        if (isAndroidRuntime) {
            try { android.util.Log.w(TAG, msg) } catch (_: Throwable) { System.err.println("[$TAG] $msg") }
        } else {
            System.err.println("[$TAG] $msg")
        }
    }

    private fun logE(msg: String) {
        if (isAndroidRuntime) {
            try { android.util.Log.e(TAG, msg) } catch (_: Throwable) { System.err.println("[$TAG] $msg") }
        } else {
            System.err.println("[$TAG] $msg")
        }
    }

    init {
        if (isAndroidRuntime) {
            try {
                System.loadLibrary("arranger_native_audio")
                isLoaded = true
                logI("Native audio engine loaded successfully (libarranger_native_audio.so)")
            } catch (e: UnsatisfiedLinkError) {
                logW("Native audio library not available: ${e.message}. Using high-performance Kotlin fallback.")
                isLoaded = false
            } catch (e: Throwable) {
                logW("Native audio library load failed: ${e.message}. Using high-performance Kotlin fallback.")
                isLoaded = false
            }
        } else {
            isLoaded = false
        }
    }

    fun init(sampleRate: Int = 48000, framesPerBurst: Int = 192): Boolean {
        if (!isLoaded) return false
        return try {
            nativeInit(sampleRate, framesPerBurst)
        } catch (e: Throwable) {
            logE("nativeInit failed: ${e.message}")
            false
        }
    }

    fun start(): Boolean {
        if (!isLoaded) return false
        return try {
            nativeStart()
        } catch (e: Throwable) {
            logE("nativeStart failed: ${e.message}")
            false
        }
    }

    fun stop() {
        if (!isLoaded) return
        try {
            nativeStop()
        } catch (e: Throwable) {
            logE("nativeStop failed: ${e.message}")
        }
    }

    fun setMaxPolyphony(polyphony: Int) {
        if (!isLoaded) return
        try {
            nativeSetMaxPolyphony(polyphony)
        } catch (e: Throwable) {
            logE("nativeSetMaxPolyphony failed: ${e.message}")
        }
    }

    fun noteOn(channel: Int, note: Int, velocity: Int) {
        if (!isLoaded) return
        try {
            nativeNoteOn(channel, note, velocity)
        } catch (e: Throwable) {
            logE("nativeNoteOn failed: ${e.message}")
        }
    }

    fun noteOff(channel: Int, note: Int) {
        if (!isLoaded) return
        try {
            nativeNoteOff(channel, note)
        } catch (e: Throwable) {
            logE("nativeNoteOff failed: ${e.message}")
        }
    }

    fun controlChange(channel: Int, controller: Int, value: Int) {
        if (!isLoaded) return
        try {
            nativeControlChange(channel, controller, value)
        } catch (e: Throwable) {
            logE("nativeControlChange failed: ${e.message}")
        }
    }

    fun pitchBend(channel: Int, value: Int) {
        if (!isLoaded) return
        try {
            nativePitchBend(channel, value)
        } catch (e: Throwable) {
            logE("nativePitchBend failed: ${e.message}")
        }
    }

    fun programChange(channel: Int, program: Int) {
        if (!isLoaded) return
        try {
            nativeProgramChange(channel, program)
        } catch (e: Throwable) {
            logE("nativeProgramChange failed: ${e.message}")
        }
    }

    fun allNotesOff(channel: Int = -1) {
        if (!isLoaded) return
        try {
            nativeAllNotesOff(channel)
        } catch (e: Throwable) {
            logE("nativeAllNotesOff failed: ${e.message}")
        }
    }

    fun registerSample(
        sampleId: Int,
        pcmData: FloatArray,
        stereoType: Int,
        sampleRate: Int,
        rootKey: Int,
        tuningCents: Int,
        loopStart: Int,
        loopEnd: Int,
        isLooped: Boolean
    ) {
        if (!isLoaded) return
        try {
            nativeRegisterSample(sampleId, pcmData, stereoType, sampleRate, rootKey, tuningCents, loopStart, loopEnd, isLooped)
        } catch (e: Throwable) {
            logE("nativeRegisterSample failed: ${e.message}")
        }
    }

    fun clearChannelZones(channel: Int) {
        if (!isLoaded) return
        try {
            nativeClearChannelZones(channel)
        } catch (e: Throwable) {
            logE("nativeClearChannelZones failed: ${e.message}")
        }
    }

    fun beginChannelZones(channel: Int) {
        if (!isLoaded) return
        try {
            nativeBeginChannelZones(channel)
        } catch (e: Throwable) {
            logE("nativeBeginChannelZones failed: ${e.message}")
        }
    }

    fun commitChannelZones(channel: Int, isDrum: Boolean) {
        if (!isLoaded) return
        try {
            nativeCommitChannelZones(channel, isDrum)
        } catch (e: Throwable) {
            logE("nativeCommitChannelZones failed: ${e.message}")
        }
    }

    fun addChannelZone(
        channel: Int,
        lowKey: Int,
        highKey: Int,
        lowVel: Int,
        highVel: Int,
        rootKey: Int,
        fineTune: Int,
        coarseTune: Int,
        pan: Float,
        sampleId: Int,
        loopMode: Int,
        attackSec: Float,
        decaySec: Float,
        sustainLevel: Float,
        releaseSec: Float,
        isDrum: Boolean,
        attenuationDb: Float = 0.0f,
        filterCutoffHz: Float = 20000.0f,
        exclusiveClass: Int = 0
    ) {
        if (!isLoaded) return
        try {
            nativeAddChannelZone(
                channel, lowKey, highKey, lowVel, highVel,
                rootKey, fineTune, coarseTune, pan,
                sampleId, loopMode,
                attackSec, decaySec, sustainLevel, releaseSec,
                isDrum,
                attenuationDb, filterCutoffHz, exclusiveClass
            )
        } catch (e: Throwable) {
            logE("nativeAddChannelZone failed: ${e.message}")
        }
    }

    fun clearAllSamples() {
        if (!isLoaded) return
        try {
            nativeClearAllSamples()
        } catch (e: Throwable) {
            logE("nativeClearAllSamples failed: ${e.message}")
        }
    }

    fun pruneUnusedSamples() {
        if (!isLoaded) return
        try {
            nativePruneUnusedSamples()
        } catch (e: Throwable) {
            logE("nativePruneUnusedSamples failed: ${e.message}")
        }
    }

    fun setDrumKeyTuning(
        note: Int,
        pitchCoarse: Int,
        pitchFine: Int,
        level: Int,
        pan: Int,
        reverb: Int = 0,
        chorus: Int = 0
    ) {
        if (!isLoaded) return
        try {
            nativeSetDrumKeyTuning(note, pitchCoarse, pitchFine, level, pan, reverb, chorus)
        } catch (e: Throwable) {
            logE("nativeSetDrumKeyTuning failed: ${e.message}")
        }
    }

    fun resetDrumTuning() {
        if (!isLoaded) return
        try {
            nativeResetDrumTuning()
        } catch (e: Throwable) {
            logE("nativeResetDrumTuning failed: ${e.message}")
        }
    }

    fun setDrumRoundRobinEnabled(enabled: Boolean) {
        if (!isLoaded) return
        try {
            nativeSetDrumRoundRobinEnabled(enabled)
        } catch (e: Throwable) {
            logE("nativeSetDrumRoundRobinEnabled failed: ${e.message}")
        }
    }

    fun setChannelRoundRobinEnabled(channel: Int, enabled: Boolean) {
        if (!isLoaded) return
        try {
            nativeSetChannelRoundRobinEnabled(channel, enabled)
        } catch (e: Throwable) {
            logE("nativeSetChannelRoundRobinEnabled failed: ${e.message}")
        }
    }

    fun setChannelDrumMode(channel: Int, isDrum: Boolean) {
        if (!isLoaded) return
        try {
            nativeSetChannelDrumMode(channel, isDrum)
        } catch (e: Throwable) {
            logE("nativeSetChannelDrumMode failed: ${e.message}")
        }
    }

    fun resetDrumRoundRobin() {
        if (!isLoaded) return
        try {
            nativeResetDrumRoundRobin()
        } catch (e: Throwable) {
            logE("nativeResetDrumRoundRobin failed: ${e.message}")
        }
    }

    fun setChannelSynthParams(
        channel: Int,
        customEnabled: Boolean,
        attackSec: Float,
        holdSec: Float,
        decaySec: Float,
        sustainLevel: Float,
        releaseSec: Float,
        cutoffHz: Float,
        resonance: Float,
        filterType: Int,
        velToFilter: Float,
        filterEnvAmount: Float,
        vibratoDepthCents: Float,
        vibratoRateHz: Float,
        vibratoDelaySec: Float,
        coarseTuneSemis: Int,
        fineTuneCents: Int,
        velSensitivity: Float,
        stereoWidth: Float,
        driveGain: Float
    ) {
        if (!isLoaded) return
        try {
            nativeSetChannelSynthParams(
                channel, customEnabled,
                attackSec, holdSec, decaySec, sustainLevel, releaseSec,
                cutoffHz, resonance, filterType, velToFilter, filterEnvAmount,
                vibratoDepthCents, vibratoRateHz, vibratoDelaySec,
                coarseTuneSemis, fineTuneCents, velSensitivity, stereoWidth, driveGain
            )
        } catch (e: Throwable) {
            logE("nativeSetChannelSynthParams failed: ${e.message}")
        }
    }

    fun resetChannelSynthParams(channel: Int = -1) {
        if (!isLoaded) return
        try {
            nativeResetChannelSynthParams(channel)
        } catch (e: Throwable) {
            logE("nativeResetChannelSynthParams failed: ${e.message}")
        }
    }

    fun setMasterReverbParams(roomSize: Float, damping: Float, wetScale: Float) {
        if (!isLoaded) return
        try {
            nativeSetMasterReverbParams(roomSize, damping, wetScale)
        } catch (e: Throwable) {
            logE("nativeSetMasterReverbParams failed: ${e.message}")
        }
    }

    fun setMasterChorusParams(rateHz: Float, depthMs: Float, feedback: Float, wetScale: Float) {
        if (!isLoaded) return
        try {
            nativeSetMasterChorusParams(rateHz, depthMs, feedback, wetScale)
        } catch (e: Throwable) {
            logE("nativeSetMasterChorusParams failed: ${e.message}")
        }
    }

    fun getActiveVoiceCount(): Int {
        if (!isLoaded) return 0
        return try {
            nativeGetActiveVoices()
        } catch (e: Throwable) {
            0
        }
    }

    fun registerSampleFromFile(
        sampleId: Int,
        filePath: String,
        byteOffset: Long,
        lengthSamples: Int,
        stereoType: Int,
        sampleRate: Int,
        rootKey: Int,
        tuningCents: Int,
        loopStart: Int,
        loopEnd: Int,
        isLooped: Boolean
    ): Boolean {
        if (!isLoaded) return false
        return try {
            nativeRegisterSampleFromFile(
                sampleId, filePath, byteOffset, lengthSamples,
                stereoType, sampleRate, rootKey, tuningCents,
                loopStart, loopEnd, isLooped
            )
        } catch (e: Throwable) {
            logE("nativeRegisterSampleFromFile failed: ${e.message}")
            false
        }
    }

    fun loadNordFileToChannel(channel: Int, filePath: String): Boolean {
        if (!isLoaded) return false
        return try {
            nativeLoadNordFileToChannel(channel, filePath)
        } catch (e: Throwable) {
            logE("nativeLoadNordFileToChannel failed: ${e.message}")
            false
        }
    }

    fun loadNordPiano(slot: Int, filePath: String): Boolean {
        if (!isLoaded) return false
        return try {
            nativeLoadNordPiano(slot, filePath)
        } catch (e: Throwable) {
            logE("nativeLoadNordPiano failed: ${e.message}")
            false
        }
    }

    fun loadNordSample(layer: Int, filePath: String): Boolean {
        if (!isLoaded) return false
        return try {
            nativeLoadNordSample(layer, filePath)
        } catch (e: Throwable) {
            logE("nativeLoadNordSample failed: ${e.message}")
            false
        }
    }

    fun loadNordProgram(filePath: String, soundFoldersPath: String = ""): Boolean {
        if (!isLoaded) return false
        return try {
            nativeLoadNordProgram(filePath, soundFoldersPath)
        } catch (e: Throwable) {
            logE("nativeLoadNordProgram failed: ${e.message}")
            false
        }
    }

    fun setParam(paramId: String, value: Float) {
        jvmNordParams[paramId] = value
        if (!isLoaded) return
        try {
            nativeSetNordParam(paramId, value)
        } catch (e: Throwable) {
            logE("nativeSetNordParam failed: ${e.message}")
        }
    }

    fun getParam(paramId: String): Float {
        if (!isLoaded) return jvmNordParams[paramId] ?: 0f
        return try {
            nativeGetNordParam(paramId)
        } catch (e: Throwable) {
            jvmNordParams[paramId] ?: 0f
        }
    }

    private val jvmNordParams = java.util.concurrent.ConcurrentHashMap<String, Float>()

    fun inspectNordFile(filePath: String): String {
        if (isLoaded) {
            try {
                return nativeInspectNordFile(filePath)
            } catch (e: Throwable) {
                logE("nativeInspectNordFile failed: ${e.message}")
            }
        }
        return inspectNordFileJvmFallback(filePath)
    }

    fun saveNordProgram(filePath: String, programName: String, categoryName: String = "Grand"): Boolean {
        if (isLoaded) {
            try {
                return nativeSaveNordProgram(filePath, programName, categoryName)
            } catch (e: Throwable) {
                logE("nativeSaveNordProgram failed: ${e.message}")
            }
        }
        return try {
            val f = java.io.File(filePath)
            f.parentFile?.mkdirs()
            val sb = StringBuilder()
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            sb.append("<NP format=\"NS4P\" version=\"4\" name=\"${programName.replace("\"", "")}\" cat=\"${categoryName.replace("\"", "")}\">\n")
            for ((k, v) in jvmNordParams) {
                sb.append("  <PARAM id=\"$k\" value=\"$v\"/>\n")
            }
            sb.append("</NP>\n")
            f.writeText(sb.toString())
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun readBE16(b: ByteArray, off: Int): Int {
        if (off + 2 > b.size) return 0
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun readBE32(b: ByteArray, off: Int): Long {
        if (off + 4 > b.size) return 0L
        return ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }

    private fun inspectNordFileJvmFallback(filePath: String): String {
        val file = java.io.File(filePath)
        if (!file.exists() || !file.isFile) return "{\"valid\":false,\"error\":\"Arquivo nao encontrado\"}"
        if (file.name.endsWith(".ns4p", ignoreCase = true)) {
            val xml = try { file.readText() } catch (_: Throwable) { "" }
            val name = Regex("name=\"([^\"]+)\"").find(xml)?.groupValues?.getOrNull(1) ?: file.nameWithoutExtension
            val cat = Regex("cat=\"([^\"]+)\"").find(xml)?.groupValues?.getOrNull(1) ?: "Stage Program"
            return "{\"valid\":true,\"format\":\"NS4P\",\"outerMagic\":\"XML\",\"innerMagic\":\"NP\",\"version\":4,\"instrumentName\":\"$name\",\"category\":\"$cat\",\"sampleRate\":35002,\"channels\":2,\"strokeCount\":0,\"zoneCount\":0,\"totalFrames\":0,\"hasLoop\":false,\"zones\":[]}"
        }
        val bytes = try { file.readBytes() } catch (_: Throwable) { return "{\"valid\":false}" }
        if (bytes.size < 0x44) return "{\"valid\":false}"
        val magic = String(bytes, 0, 4, Charsets.ISO_8859_1)
        if (magic != "CBIN") return "{\"valid\":false}"

        var name = file.nameWithoutExtension
        val innerMagic = String(bytes, 0x2C, 4, Charsets.ISO_8859_1)
        if (0x2C + 0x18 + 32 <= bytes.size) {
            val start = 0x2C + 0x18
            var end = start
            while (end < bytes.size && end < start + 36 && bytes[end] != 0.toByte()) end++
            val extracted = String(bytes, start, end - start, Charsets.ISO_8859_1).replace("#", " - ").trim()
            if (extracted.length >= 2) name = extracted
        }

        if (innerMagic == "CNSP" || String(bytes, 0x08, 4, Charsets.ISO_8859_1) == "npno") {
            return "{\"valid\":true,\"format\":\"NPNO\",\"outerMagic\":\"CBIN\",\"innerMagic\":\"CNSP\",\"version\":1,\"instrumentName\":\"$name\",\"category\":\"Nord Piano\",\"sampleRate\":35002,\"channels\":2,\"strokeCount\":16,\"zoneCount\":16,\"totalFrames\":0,\"hasLoop\":false,\"zones\":[]}"
        }

        val isV2 = String(bytes, 0x3A, 3, Charsets.ISO_8859_1) == "hdr" && bytes[0x3D] != ' '.code.toByte()
        var offset = if (isV2) 0x3A else 0x3C
        var version = if (isV2) 2 else 4
        var strokeCount = 0
        var totalFrames = 0L
        var anyLoop = false
        var sampleRate = 35002
        var channels = 2
        val zonesJson = mutableListOf<String>()

        while (offset + (if (isV2) 9 else 12) <= bytes.size) {
            val tag = if (isV2) String(bytes, offset, 3, Charsets.ISO_8859_1) else String(bytes, offset, 4, Charsets.ISO_8859_1)
            val chunkVersionOrId: Int
            val chunkSize: Int
            val payloadOff = if (isV2) offset + 9 else offset + 12
            if (isV2) {
                chunkVersionOrId = readBE16(bytes, offset + 3)
                var len = readBE32(bytes, offset + 5).toInt()
                if (len <= 0 || payloadOff + len > bytes.size) {
                    val altLen = readBE32(bytes, offset + 3).toInt()
                    if (altLen > 0 && payloadOff + altLen <= bytes.size) len = altLen
                }
                chunkSize = len
            } else {
                val word4 = readBE32(bytes, offset + 4).toInt()
                val word8 = readBE32(bytes, offset + 8).toInt()
                if (word8 > 0 && payloadOff + word8 <= bytes.size) {
                    chunkVersionOrId = if (word4 > 0xFFFF) (word4 ushr 16) else word4
                    chunkSize = word8
                } else {
                    chunkVersionOrId = 0x15
                    chunkSize = word4
                }
            }
            if (chunkSize <= 0 || payloadOff + chunkSize > bytes.size) break

            if (tag.startsWith("hdr")) {
                if (!isV2) version = if (chunkVersionOrId >= 0x15 || chunkSize >= 0x524) 4 else 3
            } else if (tag.startsWith("map")) {
                if (!isV2 && (chunkVersionOrId in 1..0x14 || chunkSize < 0x526) && version == 4) version = 3
                val tableOff = if (version == 4) 0x526 else if (version == 3) 0x307 else 0x29
                val step = if (version >= 3) 16 else 11
                var pos = payloadOff + tableOff
                var zIdx = 0
                while (pos + step <= payloadOff + chunkSize) {
                    var keyLow: Int
                    var keyHigh: Int
                    var rootKey: Int
                    var fineTune: Int
                    var gainDb = 0.0f
                    var pitchTrack = true
                    var stkId: Int

                    if (version >= 3) {
                        val b0 = bytes[pos].toInt() and 0xFF
                        val b1 = bytes[pos + 1].toInt() and 0xFF
                        val b2 = bytes[pos + 2].toInt() and 0xFF
                        val b3 = bytes[pos + 3].toInt() and 0xFF
                        val b4 = bytes[pos + 4].toInt() and 0xFF
                        // Detect whether record uses official (+0x00 keyA, +0x01 keyB, +0x02 rootKey) or legacy (+0x02 keyLow, +0x03 keyHigh, +0x04 rootKey)
                        val useOfficial = (b0 in 1..127 && b1 in 1..127 && b2 in 1..127 && b3 == 0 && b4 == 0) ||
                            (b0 == 0 && b1 == 0 && (b2 > b3 || b4 == 0))
                        if (useOfficial && !(b0 == 0 && b1 == 0 && b2 in 1..127 && b3 in b2..127 && b4 in 1..127)) {
                            keyLow = minOf(b0, b1)
                            keyHigh = maxOf(b0, b1)
                            rootKey = b2
                            val flags = bytes[pos + 5].toInt() and 0xFF
                            pitchTrack = (flags and 0x04) == 0
                            stkId = readBE32(bytes, pos + 8).toInt()
                            fineTune = bytes[pos + 0x0E].toInt()
                            gainDb = bytes[pos + 0x0F].toInt().toFloat()
                        } else {
                            keyLow = b2
                            keyHigh = b3
                            rootKey = b4
                            fineTune = bytes[pos + 5].toInt()
                            gainDb = bytes[pos + 7].toInt() / 10.0f
                            pitchTrack = (bytes[pos + 8].toInt() and 0xFF) != 0
                            stkId = readBE16(bytes, pos + 0x0E)
                        }
                    } else {
                        keyLow = bytes[pos + 1].toInt() and 0xFF
                        keyHigh = bytes[pos + 2].toInt() and 0xFF
                        rootKey = bytes[pos + 3].toInt() and 0xFF
                        fineTune = bytes[pos + 4].toInt()
                        stkId = readBE16(bytes, pos + 0x09)
                    }

                    if (keyLow in 0..127 && keyHigh in keyLow..127 && !(keyLow == 0 && keyHigh == 0 && rootKey == 0)) {
                        zonesJson.add("{\"index\":$zIdx,\"keyLow\":$keyLow,\"keyHigh\":$keyHigh,\"rootKey\":$rootKey,\"fineTuneCents\":$fineTune,\"gainDb\":$gainDb,\"pitchTrack\":$pitchTrack,\"strokeId\":$stkId,\"frames\":0,\"sampleRate\":$sampleRate,\"channels\":$channels,\"hasLoop\":false,\"loopStart\":0,\"loopEnd\":0}")
                        zIdx++
                    }
                    pos += step
                }
            } else if (tag.startsWith("stk")) {
                strokeCount++
                if (!isV2 && chunkSize >= 0x28) {
                    val srAt06 = readBE16(bytes, payloadOff + 0x06)
                    val srAt26 = readBE16(bytes, payloadOff + 0x26)
                    val chFlag08 = bytes[payloadOff + 0x08].toInt() and 0xFF
                    val chFlag1A = bytes[payloadOff + 0x1A].toInt() and 0xFF
                    if (srAt06 in 8000..96000 && chFlag08 in 0..2) {
                        sampleRate = srAt06
                        channels = if (chFlag08 == 2) 2 else 1
                    } else if (srAt26 in 8000..96000) {
                        sampleRate = srAt26
                        if (chFlag1A == 1 || chFlag1A == 2) channels = chFlag1A
                    }
                    val totalSmp = readBE32(bytes, payloadOff + 0x06)
                    val frames = if (srAt06 in 8000..96000 && chFlag08 in 0..2) {
                        ((chunkSize - 0x28).coerceAtLeast(0) / channels).toLong()
                    } else {
                        if (totalSmp > 0) totalSmp / channels else 0L
                    }
                    totalFrames += frames
                    val ls = readBE32(bytes, payloadOff + 0x0A)
                    val le = readBE32(bytes, payloadOff + 0x12)
                    if (le > ls && le <= frames) anyLoop = true
                } else {
                    val totalSmp = readBE32(bytes, payloadOff + 0x06)
                    val ch = bytes[payloadOff + 0x16].toInt() and 0xFF
                    if (ch == 1 || ch == 2) channels = ch
                    val frames = if (totalSmp > 0) totalSmp / channels else 0L
                    totalFrames += frames
                }
            }
            offset = payloadOff + chunkSize
        }

        val fmt = "NSMP$version"
        return "{\"valid\":true,\"format\":\"$fmt\",\"outerMagic\":\"CBIN\",\"innerMagic\":\"NSMP\",\"version\":$version,\"instrumentName\":\"$name\",\"category\":\"Sample Synth\",\"sampleRate\":$sampleRate,\"channels\":$channels,\"strokeCount\":$strokeCount,\"zoneCount\":${zonesJson.size},\"totalFrames\":$totalFrames,\"hasLoop\":$anyLoop,\"zones\":[${zonesJson.joinToString(",")}]}"
    }

    fun isRunning(): Boolean {
        if (!isLoaded) return false
        return try {
            nativeIsRunning()
        } catch (e: Throwable) {
            false
        }
    }

    fun isExclusiveMode(): Boolean {
        if (!isLoaded) return false
        return try {
            nativeIsExclusiveMode()
        } catch (_: Throwable) {
            false
        }
    }

    fun getXRunCount(): Int {
        if (!isLoaded) return 0
        return try {
            nativeGetXRunCount()
        } catch (_: Throwable) {
            0
        }
    }

    fun getDroppedCommands(): Long {
        if (!isLoaded) return 0L
        return try {
            nativeGetDroppedCommands()
        } catch (_: Throwable) {
            0L
        }
    }

    fun getChordIntervals(chordType: Int, chordMode: Boolean): IntArray {
        val r = 0
        var third = 4
        var fifth = 7
        var seventh = if (chordMode) 7 else 0
        when (chordType) {
            0 -> { third = 4; fifth = 7; seventh = if (chordMode) 7 else 0 } // CHORD_MAJ
            1 -> { third = 4; fifth = 7; seventh = 9 }  // CHORD_6
            2, 5, 3 -> { third = 4; fifth = 7; seventh = 11 } // CHORD_MAJ7, CHORD_MAJ7_9, CHORD_MAJ7_SHARP11
            4 -> { third = 4; fifth = 7; seventh = 2 }  // CHORD_ADD9
            6 -> { third = 4; fifth = 9; seventh = 2 }  // CHORD_6_9
            7 -> { third = 4; fifth = 8; seventh = 0 }  // CHORD_AUG
            8 -> { third = 3; fifth = 7; seventh = if (chordMode) 7 else 0 } // CHORD_MIN
            9 -> { third = 3; fifth = 7; seventh = 9 }  // CHORD_MIN6
            10, 13, 14 -> { third = 3; fifth = 7; seventh = 10 } // CHORD_MIN7, CHORD_MIN7_9, CHORD_MIN7_11
            11 -> { third = 3; fifth = 6; seventh = 10 } // CHORD_MIN7B5
            12 -> { third = 3; fifth = 7; seventh = 2 }  // CHORD_MADD9
            15, 16 -> { third = 3; fifth = 7; seventh = 11 } // CHORD_MMAJ7, CHORD_MMAJ7_9
            17 -> { third = 3; fifth = 6; seventh = 0 }  // CHORD_DIM
            18 -> { third = 3; fifth = 6; seventh = 9 }  // CHORD_DIM7
            19, 22, 24, 23, 25, 26, 27 -> { third = 4; fifth = 7; seventh = 10 } // CHORD_7 & variants
            20 -> { third = 5; fifth = 7; seventh = 10 } // CHORD_7SUS4
            21 -> { third = 4; fifth = 6; seventh = 10 } // CHORD_7B5
            28 -> { third = 4; fifth = 8; seventh = 11 } // CHORD_MAJ7AUG
            29 -> { third = 4; fifth = 8; seventh = 10 } // CHORD_7AUG
            30 -> { third = 0; fifth = 0; seventh = 0 }  // CHORD_1_8
            31 -> { third = 7; fifth = 7; seventh = 0 }  // CHORD_1_5
            32 -> { third = 5; fifth = 7; seventh = 0 }  // CHORD_SUS4
            33 -> { third = 2; fifth = 7; seventh = 0 }  // CHORD_SUS2
            else -> { third = 4; fifth = 7; seventh = 0 }
        }
        return intArrayOf(r, third, fifth, seventh)
    }

    fun remapXgDrumToGm(note: Int): Int {
        if (isLoaded) {
            try {
                return nativeRemapXgDrumToGm(note)
            } catch (_: Throwable) {}
        }
        return when (note) {
            13 -> 64 // Surdo Mute -> Low Conga
            14 -> 48 // Surdo Open -> Hi Mid Tom
            15 -> 62
            16 -> 39 // Whip Slap -> Hand Clap
            17, 18 -> 69 // Scratch -> Cabasa
            19, 20 -> 62 // Finger Snap -> Mute Hi Conga
            21 -> 37 // Metronome Click -> Side Stick
            22, 23, 24 -> 75 // Claves
            25 -> 69 // Brush Tap -> Cabasa
            26 -> 46 // Brush Swirl -> Open Hi-Hat
            27 -> 42 // Brush Slap -> Closed Hi-Hat
            28, 29 -> 46 // Snare Roll -> Open Hi-Hat
            30 -> 37 // Castanet -> Side Stick
            31 -> 38 // Snare Soft -> Acoustic Snare
            32 -> 37 // Sticks -> Side Stick
            33 -> 35 // Bass Drum Soft -> Acoustic Bass Drum
            34 -> 40 // Open Rim Shot -> Electric Snare
            82 -> 70 // Shaker -> Maracas
            83 -> 54 // Jingle Bell -> Tambourine
            84 -> 58 // Bell Tree -> Vibraslap
            else -> note
        }
    }

    fun applyMinorIntroScale(relPitch: Int, nttType: Int, playedChord: Int): Int {
        val isMinorTarget = playedChord in 8..18
        if (!isMinorTarget) return relPitch
        if (relPitch == 4) return 3 // E -> Eb
        if (nttType == 6 || nttType == 7) { // Harmonic Minor
            if (relPitch == 9) return 8 // A -> Ab
        } else if (nttType == 8 || nttType == 9) { // Natural Minor
            if (relPitch == 9) return 8 // A -> Ab
            if (relPitch == 11) return 10 // B -> Bb
        }
        return relPitch
    }

    private val OMB11_CHORD_SLOTS: Array<IntArray> = arrayOf(
        intArrayOf(0, 4, 7, -1, -1),  // 0: Major
        intArrayOf(0, 4, 7, 9, -1),   // 1: 6
        intArrayOf(0, 4, 7, 11, -1),  // 2: Maj7
        intArrayOf(0, 4, 6, 11, -1),  // 3: Maj7(#11)
        intArrayOf(0, 4, 7, -1, 2),   // 4: add(9)
        intArrayOf(0, 4, 7, 11, 2),   // 5: Maj7(9)
        intArrayOf(0, 4, 7, 9, 2),    // 6: 6(9)
        intArrayOf(0, 4, 8, -1, -1),  // 7: aug
        intArrayOf(0, 3, 7, -1, -1),  // 8: m
        intArrayOf(0, 3, 7, 9, -1),   // 9: m6
        intArrayOf(0, 3, 7, 10, -1),  // 10: m7
        intArrayOf(0, 3, 6, 10, -1),  // 11: m7b5
        intArrayOf(0, 3, 7, -1, 2),   // 12: madd(9)
        intArrayOf(0, 3, 7, 10, 2),   // 13: m7(9)
        intArrayOf(0, 3, 7, 10, 5),   // 14: m7(11)
        intArrayOf(0, 3, 7, 11, -1),  // 15: mMaj7
        intArrayOf(0, 3, 7, 11, 2),   // 16: mMaj7(9)
        intArrayOf(0, 3, 6, -1, -1),  // 17: dim
        intArrayOf(0, 3, 6, 9, -1),   // 18: dim7
        intArrayOf(0, 4, 7, 10, -1),  // 19: 7
        intArrayOf(0, 5, 7, 10, -1),  // 20: 7sus4
        intArrayOf(0, 4, 6, 10, -1),  // 21: 7b5
        intArrayOf(0, 4, 7, 10, 2),   // 22: 7(9)
        intArrayOf(0, 4, 6, 10, -1),  // 23: 7(#11)
        intArrayOf(0, 4, 7, 10, 9),   // 24: 7(13)
        intArrayOf(0, 4, 7, 10, 1),   // 25: 7(b9)
        intArrayOf(0, 4, 7, 10, 8),   // 26: 7(b13)
        intArrayOf(0, 4, 7, 10, 3),   // 27: 7(#9)
        intArrayOf(0, 4, 8, 11, 8),   // 28: Maj7aug
        intArrayOf(0, 4, 8, 10, -1),  // 29: 7aug
        intArrayOf(0, 0, 0, -1, -1),  // 30: 1+8
        intArrayOf(0, 7, 7, -1, -1),  // 31: 1+5
        intArrayOf(0, 5, 7, -1, -1),  // 32: sus4
        intArrayOf(0, 2, 7, -1, -1)   // 33: 1+2+5 (sus2)
    )

    fun transposeStyleNote(
        srcMidiNote: Int,
        srcChannel: Int,
        dstChannel: Int,
        srcRoot: Int,
        srcChord: Int,
        ntr: Int,
        ntt: Int,
        bassOn: Boolean,
        highKey: Int,
        noteLow: Int,
        noteHigh: Int,
        rtr: Int,
        playedRoot: Int,
        playedChord: Int,
        bassPedalRoot: Int = -1
    ): Int {
        if (isLoaded) {
            try {
                return nativeTransposeStyleNote(
                    srcMidiNote, srcChannel, dstChannel, srcRoot, srcChord,
                    ntr, ntt, bassOn, highKey, noteLow, noteHigh, rtr,
                    playedRoot, playedChord, bassPedalRoot
                )
            } catch (_: Throwable) {}
        }
        if (dstChannel == 9 || dstChannel == 8 || ntt == 0) {
            return if (dstChannel == 9 || dstChannel == 8) remapXgDrumToGm(srcMidiNote) else srcMidiNote
        }

        val effectiveNtr = if (ntr == 2) 0 else ntr
        val effectiveNtt = if (ntr == 2) 2 else ntt
        val safeChordId = if (playedChord in 0..33) playedChord else 2
        val noSlashBassShift = !bassOn || bassPedalRoot < 0 || bassPedalRoot == playedRoot
        if (effectiveNtr == 0 && playedRoot == srcRoot && safeChordId == srcChord && noSlashBassShift) {
            val low = minOf(noteLow, noteHigh)
            val high = maxOf(noteLow, noteHigh)
            return srcMidiNote.coerceIn(low, high).coerceIn(0, 127)
        }

        val slots = OMB11_CHORD_SLOTS[safeChordId]
        val s0 = slots[0]
        val s1 = if (slots[1] >= 0) slots[1] else 4
        val s2 = if (slots[2] >= 0) slots[2] else 7
        val s3 = slots[3]
        val s4 = slots[4]

        val rawDeg = ((srcMidiNote - srcRoot) % 12 + 12) % 12
        val octaveBase = srcMidiNote - rawDeg

        val safeSrcChordId = if (srcChord in 0..33) srcChord else 2
        val deg = if (safeSrcChordId != 2) {
            val srcSlots = OMB11_CHORD_SLOTS[safeSrcChordId]
            when {
                rawDeg == 0 -> 0
                srcSlots[1] >= 0 && rawDeg == srcSlots[1] -> 4
                srcSlots[2] >= 0 && rawDeg == srcSlots[2] -> 7
                srcSlots[3] >= 0 && rawDeg == srcSlots[3] -> 11
                srcSlots[4] >= 0 && rawDeg == srcSlots[4] -> 2
                else -> rawDeg
            }
        } else {
            rawDeg
        }

        val mappedDeg: Int = when {
            effectiveNtt == 2 -> {
                val triadFourth = if (safeChordId == 0 || safeChordId == 8) s2 else s0
                when (deg) {
                    0 -> s0
                    1, 2 -> if (s4 >= 0) s4 else s0
                    3, 4 -> s1
                    5 -> if (s1 == 5 || s4 == 5) 5 else s1
                    6, 7, 8 -> if (s4 == 8) 8 else s2
                    else -> if (s3 >= 0) s3 else triadFourth
                }
            }
            effectiveNtt == 1 || effectiveNtt >= 4 -> {
                val isMinor = (s1 == 3) || (safeChordId in 8..18)
                val isHarmonicMinor = (effectiveNtt == 5 || effectiveNtt == 6 || effectiveNtt == 7)
                val isMelodicOrNaturalMinor = (effectiveNtt == 4 || effectiveNtt == 8 || effectiveNtt == 9)
                when (deg) {
                    0 -> 0
                    1 -> if (s4 == 1) 1 else 1
                    2 -> if (s4 >= 0) s4 else 2
                    3 -> if (s1 == 3) 3 else 3
                    4 -> s1
                    5 -> 5
                    6 -> if (s2 == 6) 6 else 6
                    7 -> s2
                    8 -> if (s2 == 8) 8 else 8
                    9 -> if ((isHarmonicMinor || effectiveNtt == 8 || effectiveNtt == 9) && isMinor) 8 else if (s3 == 9) 9 else 9
                    10 -> if (s3 >= 0) s3 else 10
                    11 -> when {
                        s3 >= 0 -> s3
                        isMelodicOrNaturalMinor && isMinor -> 10
                        else -> if (isMinor) 10 else 11
                    }
                    else -> deg
                }
            }
            effectiveNtt == 3 -> {
                when (deg) {
                    0 -> 0
                    1 -> if (s4 == 1) 1 else 1
                    2 -> if (s4 >= 0) s4 else 2
                    3, 4 -> s1
                    5 -> 5
                    6 -> if (s2 == 6) 6 else 6
                    7 -> s2
                    8 -> if (s2 == 8) 8 else 8
                    9 -> if (s3 == 9) 9 else if (s1 == 3) 8 else 9
                    10, 11 -> if (s3 >= 0) s3 else s2
                    else -> deg
                }
            }
            else -> deg
        }

        var outNote = octaveBase + mappedDeg
        if (effectiveNtr == 1) {
            if (effectiveNtt == 2) {
                val relPcs = ArrayList<Int>(5)
                fun addRelPc(interval: Int) {
                    if (interval < 0) return
                    val pc = (playedRoot + interval) % 12
                    val rel = ((pc - srcRoot) % 12 + 12) % 12
                    if (!relPcs.contains(rel)) relPcs.add(rel)
                }
                addRelPc(s0)
                addRelPc(s1)
                addRelPc(s2)
                addRelPc(s3)
                addRelPc(s4)
                relPcs.sort()
                if (relPcs.isNotEmpty()) {
                    val vIdx = when (deg) {
                        in 0..2 -> 0
                        in 3..5 -> 1
                        in 6..8 -> 2
                        else -> 3
                    }
                    val k = relPcs.size
                    val targetRel = relPcs[vIdx % k] + 12 * (vIdx / k)
                    outNote = octaveBase + targetRel
                }
            } else {
                val absPitchClass = (playedRoot + mappedDeg) % 12
                val currentPitchClass = ((outNote % 12) + 12) % 12
                var diff = absPitchClass - currentPitchClass
                if (diff > 6) diff -= 12
                if (diff < -6) diff += 12
                outNote += diff
            }
        } else {
            var effectiveRoot = playedRoot
            if (bassOn && bassPedalRoot >= 0 && bassPedalRoot != playedRoot) {
                if (deg == 0 || effectiveNtt != 3) {
                    effectiveRoot = bassPedalRoot
                }
            }
            var deltaRoot = (effectiveRoot - srcRoot + 12) % 12
            if (effectiveRoot > highKey) {
                deltaRoot -= 12
            }
            outNote += deltaRoot
        }

        val low = minOf(noteLow, noteHigh)
        val high = maxOf(noteLow, noteHigh)
        if (high - low >= 11) {
            while (outNote > high && outNote >= 12) outNote -= 12
            while (outNote < low && outNote <= 115) outNote += 12
        } else {
            outNote = outNote.coerceIn(low, high)
        }
        return outNote.coerceIn(0, 127)
    }

    fun generateRightHandHarmony(
        melodyNote: Int,
        playedRoot: Int,
        playedChord: Int,
        enableCloseHarmony: Boolean,
        enableWideHarmony: Boolean,
        enableThirdHarmony: Boolean = false
    ): IntArray {
        if (!enableCloseHarmony && !enableWideHarmony && !enableThirdHarmony) return IntArray(0)
        if (isLoaded) {
            try {
                val arr = nativeGenerateRightHandHarmony(
                    melodyNote, playedRoot, playedChord,
                    enableCloseHarmony, enableWideHarmony, enableThirdHarmony
                )
                if (arr != null) return arr
            } catch (_: Throwable) {}
        }
        val deg = getChordIntervals(playedChord, true)
        val candidates = ArrayList<Int>(4)
        val minNote = maxOf(0, melodyNote - 24)
        for (n in (melodyNote - 1) downTo minNote) {
            var rel = (n - playedRoot) % 12
            if (rel < 0) rel += 12
            if (rel == deg[0] || rel == deg[1] || rel == deg[2] || rel == deg[3]) {
                if (melodyNote - n >= 2) {
                    candidates.add(n)
                }
            }
        }
        val out = ArrayList<Int>(3)
        if (enableCloseHarmony && candidates.size >= 1) out.add(candidates[0])
        if (enableWideHarmony && candidates.size >= 2) out.add(candidates[1])
        if (enableThirdHarmony && candidates.size >= 3) out.add(candidates[2])
        return out.toIntArray()
    }

    fun computeFillInJumpTick(currentSectionTick: Int, ticksPerMeasure: Int, fillInTotalTicks: Int): Int {
        if (isLoaded) {
            try {
                return nativeComputeFillInJumpTick(currentSectionTick, ticksPerMeasure, fillInTotalTicks)
            } catch (_: Throwable) {}
        }
        if (ticksPerMeasure <= 0 || fillInTotalTicks <= 0) return 0
        val offsetInsideCurrentBar = currentSectionTick % ticksPerMeasure
        val lastBarStart = maxOf(0, fillInTotalTicks - ticksPerMeasure)
        return minOf(fillInTotalTicks - 1, lastBarStart + offsetInsideCurrentBar)
    }

    @Volatile
    private var velocityRngState: Int = 0x12345678

    fun scaleVariationVelocity(rawVel: Int, variationIndex0to3: Int): Int {
        if (isLoaded) {
            try {
                return nativeScaleVariationVelocity(rawVel, variationIndex0to3)
            } catch (_: Throwable) {}
        }
        val varOffsets = intArrayOf(-5, 0, 5, 10)
        val idx = variationIndex0to3.coerceIn(0, 3)
        velocityRngState = velocityRngState * 1664525 + 1013904223
        val humanize = ((velocityRngState ushr 24) % 7) - 3
        return (rawVel + varOffsets[idx] + humanize).coerceIn(1, 127)
    }

    /**
     * Transpõe uma nota do estilo em tempo real através do motor de arranjo selecionado:
     *   - engineType = 1: YAMAHA SFF1/SFF2 (chama transposeStyleNote original intocado)
     *   - engineType = 2: KORG Pa-Series (.STI / .STY / CV1..CV6 / Parallel NTT / Wrap-Around / BassToLowest / Close Voicing)
     *   - engineType = 3: KETRON SD / Audya (.KPAT / NTT12 38-Chord / Riff & Groove / Live Guitar / BassToLowest)
     *   - engineType = 4: ROLAND G8 / EV / STL (MAJ/MIN/7TH / Roland Adaptive Voicing & Bass Inversion)
     */
    fun transposeMultiEngineNote(
        engineType: Int,
        srcMidiNote: Int,
        srcChannel: Int,
        dstChannel: Int,
        srcRoot: Int,
        srcChord: Int,
        ntr: Int,
        ntt: Int,
        bassOn: Boolean,
        highKey: Int,
        noteLow: Int,
        noteHigh: Int,
        playedRoot: Int,
        playedChord: Int,
        bassPedalRoot: Int = -1,
        korgWrapAroundKey: Int = 7,
        bassToLowest: Boolean = true,
        nttMode: Int = 0,
        closeVoicingEnabled: Boolean = true,
        octaveBassEnabled: Boolean = false,
        fullCv6Enabled: Boolean = true
    ): Int {
        if (engineType == 1) {
            return transposeStyleNote(
                srcMidiNote, srcChannel, dstChannel, srcRoot, srcChord,
                ntr, ntt, bassOn, highKey, noteLow, noteHigh, 0,
                playedRoot, playedChord, bassPedalRoot
            )
        }
        if (isLoaded) {
            try {
                return nativeTransposeMultiEngineNote(
                    engineType,
                    srcMidiNote, srcChannel, dstChannel,
                    srcRoot, srcChord, ntr, ntt, bassOn,
                    highKey, noteLow, noteHigh,
                    playedRoot, playedChord, bassPedalRoot,
                    korgWrapAroundKey, bassToLowest,
                    nttMode, closeVoicingEnabled, octaveBassEnabled,
                    fullCv6Enabled
                )
            } catch (_: Throwable) {}
        }

        // High-precision JVM fallback matching C++ MultiArrangerEngines.h for all 4 engines
        if (srcMidiNote !in 0..127) return -1
        if (dstChannel == 8 || dstChannel == 9) return srcMidiNote
        if (ntr == 1 && ntt == 0) return srcMidiNote

        val normSrcRoot = ((srcRoot % 12) + 12) % 12
        val normPlayedRoot = ((playedRoot % 12) + 12) % 12
        val normBassPedal = if (bassPedalRoot >= 0) (((bassPedalRoot % 12) + 12) % 12) else normPlayedRoot
        val isBassTrack = (dstChannel == 10 || bassOn || ntt == 3)

        val safeChordId = playedChord.coerceIn(0, 33)
        val family = when (safeChordId) {
            in 8..18 -> 1 // MIN
            in 19..27, 29 -> 2 // 7TH
            else -> 0 // MAJ
        }
        val isOnePlusEight = (safeChordId == 30)
        val isOnePlusFive = (safeChordId == 31)
        val isSus4 = (safeChordId == 20 || safeChordId == 32)
        val isSus2 = (safeChordId == 33)
        val thirdSemis = when (safeChordId) {
            in 8..18 -> 3
            20, 32 -> 5
            33 -> 2
            30 -> 0
            31 -> 7
            else -> 4
        }
        val fifthSemis = when (safeChordId) {
            11, 17, 18, 21 -> 6
            7, 28, 29 -> 8
            30 -> 0
            else -> 7
        }
        val isTriadOnly = safeChordId in intArrayOf(0, 7, 8, 17, 30, 31, 32, 33)
        val seventhSemis = when (safeChordId) {
            0, 7, 8, 17, 30, 31, 32, 33 -> 12
            1, 6, 9, 18 -> 9
            2, 3, 5, 15, 16, 28 -> 11
            4, 12 -> 2
            else -> 10
        }

        val noteFromSrcRoot = srcMidiNote - normSrcRoot
        val relPc = ((noteFromSrcRoot % 12) + 12) % 12
        val relOctave = if (noteFromSrcRoot >= 0) (noteFromSrcRoot / 12) else ((noteFromSrcRoot - 11) / 12)

        fun buildTargetPcs(includeColorTones: Boolean): IntArray {
            val out = ArrayList<Int>(6)
            fun push(interval: Int) {
                if (interval < 0 || out.size >= 6) return
                val pc = ((normPlayedRoot + interval) % 12 + 12) % 12
                if (!out.contains(pc)) out.add(pc)
            }
            push(0)
            if (isOnePlusEight) return out.toIntArray()
            if (isOnePlusFive) {
                push(7)
                return out.toIntArray()
            }
            push(thirdSemis)
            push(fifthSemis)
            if (!isTriadOnly && seventhSemis <= 11) {
                if (includeColorTones || family == 2 ||
                    safeChordId in intArrayOf(10, 11, 18)
                ) {
                    push(seventhSemis)
                }
            }
            if (includeColorTones) {
                when (safeChordId) {
                    4, 5, 6, 12, 13, 16, 22 -> push(2)
                    25 -> push(1)
                    27 -> push(3)
                    14 -> push(5)
                    3, 23 -> push(6)
                    26 -> push(8)
                    24 -> push(9)
                }
            }
            return out.toIntArray()
        }

        fun applyWindowedBijectiveVoicing(windowBase: Int, targetPcs: IntArray): Int {
            if (targetPcs.isEmpty()) return srcMidiNote
            val basePc = ((windowBase % 12) + 12) % 12
            val windowNotes = IntArray(targetPcs.size) { i ->
                windowBase + (((targetPcs[i] - basePc) + 12) % 12)
            }
            windowNotes.sort()
            val voiceSlot = when {
                relPc <= 2 -> 0
                relPc <= 5 -> 1
                relPc <= 8 -> 2
                else -> 3
            }
            return windowNotes[voiceSlot % windowNotes.size] + 12 * (voiceSlot / windowNotes.size)
        }

        fun clampRange(raw: Int, low: Int = noteLow, high: Int = noteHigh): Int {
            val lowLim = low.coerceIn(0, 127)
            val highLim = maxOf(lowLim, high).coerceIn(0, 127)
            var v = raw
            while (v < lowLim && v + 12 <= 127) v += 12
            while (v > highLim && v - 12 >= 0) v -= 12
            return v.coerceIn(0, 127)
        }

        return when (engineType) {
            // ================================================================
            // MOTOR 2: KORG Pa-SERIES
            // ================================================================
            2 -> {
                fun foldKorgBass(note: Int, anchorRoot: Int): Int {
                    val lowLim = if (octaveBassEnabled) 24 else if (noteLow <= 28) 28 else noteLow.coerceIn(24, 36)
                    val highLim = (if (noteHigh > 36) noteHigh else 55).coerceIn(48, 72)
                    val maxAnchorRoot = minOf(highLim - 12, 43)

                    var octaveShift = 0
                    while (anchorRoot + octaveShift < lowLim) octaveShift += 12
                    while (anchorRoot + octaveShift > maxAnchorRoot && (anchorRoot + octaveShift - 12) >= lowLim) octaveShift -= 12

                    var foldedRoot = anchorRoot + octaveShift
                    if (octaveBassEnabled && foldedRoot >= 36 && (foldedRoot - 12) >= 24) {
                        octaveShift -= 12
                        foldedRoot -= 12
                    }

                    var out = note + octaveShift
                    while (out < 21 && (out + 12) <= 127) out += 12
                    while (out > highLim && (out - 12) >= foldedRoot) out -= 12
                    return out.coerceIn(0, 127)
                }

                if (isBassTrack) {
                    val effectiveWrapKey = if (korgWrapAroundKey in 0..11) korgWrapAroundKey else highKey.coerceIn(0, 11)
                    if (bassToLowest && normBassPedal != normPlayedRoot && relPc == 0) {
                        var slashDelta = (normBassPedal - normSrcRoot + 12) % 12
                        if (normBassPedal > effectiveWrapKey) slashDelta -= 12
                        val outBass = srcMidiNote + slashDelta
                        return foldKorgBass(outBass, outBass)
                    }

                    val adaptedPc = when (relPc) {
                        0 -> 0
                        3, 4 -> if (isOnePlusEight) 0 else if (isOnePlusFive) 7 else thirdSemis
                        6, 7, 8 -> if (relPc == 7 || fifthSemis != 7) fifthSemis else relPc
                        10, 11 -> if (isTriadOnly) (if (relPc == 11) 12 else 10) else if (seventhSemis <= 11) seventhSemis else relPc
                        9 -> if (family == 1 && safeChordId != 9 && safeChordId != 18) 8 else 9
                        else -> relPc
                    }
                    var rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12
                    if (normPlayedRoot > effectiveWrapKey) rootDelta -= 12
                    val anchorRoot = normSrcRoot + rootDelta + (relOctave * 12)
                    return foldKorgBass(anchorRoot + adaptedPc, anchorRoot)
                }

                val effectiveNttType = if (nttMode >= 0) nttMode else 0

                if (effectiveNttType == 3) {
                    val openPc = when {
                        isOnePlusEight -> 0
                        relPc in 0..2 -> 0
                        relPc in 5..9 -> fifthSemis
                        relPc == 3 || relPc == 4 -> if (fullCv6Enabled && (isSus4 || isSus2)) thirdSemis else 0
                        else -> fifthSemis
                    }
                    val outNote = if (closeVoicingEnabled && dstChannel in 11..13) {
                        val openPcs = intArrayOf(normPlayedRoot, (normPlayedRoot + fifthSemis) % 12)
                        val srcPc = ((srcMidiNote % 12) + 12) % 12
                        var bestDelta = 12
                        for (pc in openPcs) {
                            var d = pc - srcPc
                            if (d > 6) d -= 12
                            if (d < -6) d += 12
                            if (kotlin.math.abs(d) < kotlin.math.abs(bestDelta)) bestDelta = d
                        }
                        srcMidiNote + bestDelta
                    } else {
                        val wrapKey = if (korgWrapAroundKey in 0..11) korgWrapAroundKey else highKey.coerceIn(0, 11)
                        var rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12
                        if (normPlayedRoot > wrapKey) rootDelta -= 12
                        normSrcRoot + rootDelta + (relOctave * 12) + openPc
                    }
                    return clampRange(outNote)
                }

                val useCloseVoicing =
                    (effectiveNttType == 2) ||
                        (effectiveNttType == 0 && closeVoicingEnabled && (ntr == 1 || dstChannel in 11..13))

                val outNote = if (useCloseVoicing) {
                    val targetPcs = buildTargetPcs(fullCv6Enabled)
                    val windowBase = normSrcRoot + (relOctave * 12)
                    applyWindowedBijectiveVoicing(windowBase, targetPcs)
                } else {
                    val adaptedPc = when {
                        isOnePlusEight -> 0
                        isOnePlusFive -> if (relPc in 5..9) 7 else 0
                        relPc == 0 -> 0
                        relPc == 3 || relPc == 4 -> thirdSemis
                        relPc == 7 -> fifthSemis
                        relPc == 6 && fifthSemis == 6 -> 6
                        relPc == 8 && fifthSemis == 8 -> 8
                        relPc == 10 || relPc == 11 -> if (isTriadOnly) (if (relPc == 11) 12 else 10) else if (seventhSemis <= 11) seventhSemis else relPc
                        relPc == 9 && family == 1 && safeChordId != 9 && safeChordId != 18 -> 8
                        relPc == 2 && fullCv6Enabled && safeChordId == 25 -> 1
                        relPc == 2 && fullCv6Enabled && safeChordId == 27 -> 3
                        else -> relPc
                    }
                    val wrapKey = if (korgWrapAroundKey in 0..11) korgWrapAroundKey else highKey.coerceIn(0, 11)
                    var rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12
                    if (normPlayedRoot > wrapKey) rootDelta -= 12
                    normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc
                }
                clampRange(outNote)
            }

            // ================================================================
            // MOTOR 3: KETRON SD / AUDYA (nttMode == 2 -> Riff ON, 1 -> Chord)
            // ================================================================
            3 -> {
                val ketronRiffMode = (nttMode == 2)
                val ketronBreakKey = minOf(highKey.coerceIn(0, 11), 5)

                if (isBassTrack) {
                    val effectiveTargetRoot = if (bassToLowest && relPc == 0) normBassPedal else normPlayedRoot
                    val adaptedPc = when (relPc) {
                        0 -> 0
                        3, 4 -> if (isOnePlusEight) 0 else if (isOnePlusFive) 7 else thirdSemis
                        7 -> fifthSemis
                        9 -> if (family == 1 && safeChordId != 9 && safeChordId != 18) 8 else 9
                        10, 11 -> if (isTriadOnly) (if (family == 1) 10 else 0) else if (seventhSemis <= 11) seventhSemis else relPc
                        else -> relPc
                    }
                    var rootDelta = (effectiveTargetRoot - normSrcRoot + 12) % 12
                    if (effectiveTargetRoot > ketronBreakKey) rootDelta -= 12
                    var outBass = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc
                    val lowLim = minOf(noteLow, 28).coerceIn(24, 30)
                    val highLim = minOf(noteHigh, 52).coerceIn(45, 55)
                    while (outBass < lowLim && outBass + 12 <= 127) outBass += 12
                    while (outBass > highLim && outBass - 12 >= lowLim) outBass -= 12
                    return outBass.coerceIn(0, 127)
                }

                if (!ketronRiffMode) {
                    val targetPcs = buildTargetPcs(false)
                    val windowBase = normSrcRoot + (relOctave * 12) - 7
                    val outNote = applyWindowedBijectiveVoicing(windowBase, targetPcs)
                    return clampRange(outNote, noteLow, minOf(noteHigh, 74))
                }

                val adaptedPc = when {
                    isOnePlusEight -> 0
                    isOnePlusFive -> if (relPc in 5..9) 7 else 0
                    relPc == 0 -> 0
                    relPc == 1 -> if (safeChordId == 25) 1 else 2
                    relPc == 2 -> if (safeChordId == 25) 1 else if (safeChordId == 27) 3 else 2
                    relPc == 3 || relPc == 4 -> thirdSemis
                    relPc == 5 -> if (safeChordId == 3 || safeChordId == 23) 6 else 5
                    relPc == 6 -> if (fifthSemis == 6 || safeChordId == 3 || safeChordId == 23) 6 else 7
                    relPc == 7 -> fifthSemis
                    relPc == 8 -> if (fifthSemis == 8 || safeChordId == 26 || family == 1) 8 else 7
                    relPc == 9 -> if ((family == 1 && safeChordId != 9 && safeChordId != 18) || safeChordId == 26) 8 else 9
                    relPc == 10 -> if (!isTriadOnly && seventhSemis <= 11) seventhSemis else 10
                    relPc == 11 -> if (!isTriadOnly && seventhSemis <= 11) seventhSemis else if (family == 1 || family == 2) 10 else 11
                    else -> relPc
                }
                var rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12
                if (normPlayedRoot > ketronBreakKey) rootDelta -= 12
                clampRange(normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc)
            }

            // ================================================================
            // MOTOR 4: ROLAND G8 / EV / STL (C4-Centered Intelligent Voicing)
            // ================================================================
            4 -> {
                val rolandBreakKey = 6
                if (isBassTrack) {
                    val effectiveRoot = if (bassToLowest && relPc == 0) normBassPedal else normPlayedRoot
                    val adaptedPc = when (relPc) {
                        0 -> 0
                        3, 4 -> if (isOnePlusEight) 0 else if (isOnePlusFive) 7 else thirdSemis
                        7 -> fifthSemis
                        10, 11 -> if (isTriadOnly) 0 else if (seventhSemis <= 11) seventhSemis else 0
                        else -> relPc
                    }
                    var rootDelta = (effectiveRoot - normSrcRoot + 12) % 12
                    if (effectiveRoot > rolandBreakKey) rootDelta -= 12
                    var outBass = normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc
                    val lowLim = minOf(noteLow, 28).coerceIn(24, 30)
                    val highLim = minOf(noteHigh, 50).coerceIn(44, 52)
                    while (outBass < lowLim && outBass + 12 <= 127) outBass += 12
                    while (outBass > highLim && outBass - 12 >= lowLim) outBass -= 12
                    return outBass.coerceIn(0, 127)
                }

                if (closeVoicingEnabled && (ntr == 1 || dstChannel in 11..13)) {
                    val targetPcs = buildTargetPcs(false)
                    val windowBase = 57 // A3 .. Ab4 (centered around C4=60)
                    val windowNotes = IntArray(targetPcs.size) { i ->
                        windowBase + (((targetPcs[i] - (windowBase % 12)) + 12) % 12)
                    }
                    windowNotes.sort()

                    val voiceSlot = when {
                        relPc <= 2 -> 0
                        relPc <= 5 -> 1
                        relPc <= 8 -> 2
                        else -> 3
                    }
                    var outNote = if (windowNotes.isNotEmpty()) {
                        windowNotes[voiceSlot % windowNotes.size] + 12 * (voiceSlot / windowNotes.size)
                    } else {
                        srcMidiNote
                    }
                    if (srcMidiNote >= 72) outNote += 12
                    else if (srcMidiNote < 48) outNote -= 12
                    return clampRange(outNote)
                }

                val adaptedPc = when {
                    isOnePlusEight -> 0
                    isOnePlusFive -> if (relPc in 5..9) 7 else 0
                    relPc == 0 -> 0
                    relPc == 3 || relPc == 4 -> thirdSemis
                    relPc == 7 -> fifthSemis
                    relPc == 10 || relPc == 11 -> if (isTriadOnly) (if (family == 1) 10 else 7) else if (seventhSemis <= 11) seventhSemis else relPc
                    relPc == 9 && family == 1 && safeChordId != 9 && safeChordId != 18 -> 8
                    else -> relPc
                }
                var rootDelta = (normPlayedRoot - normSrcRoot + 12) % 12
                if (normPlayedRoot > rolandBreakKey) rootDelta -= 12
                clampRange(normSrcRoot + rootDelta + (relOctave * 12) + adaptedPc)
            }

            else -> transposeStyleNote(
                srcMidiNote, srcChannel, dstChannel, srcRoot, srcChord,
                ntr, ntt, bassOn, highKey, noteLow, noteHigh, 0,
                playedRoot, playedChord, bassPedalRoot
            )
        }
    }

    /**
     * Classificador Harmônico Oficial Korg CV1..CV6 / Ketron / Roland (0x04000665):
     *   0 = CV1 (MAJ)
     *   1 = CV2 (MIN)
     *   2 = CV3 (7TH)
     *   3 = CV4 (DIM / m7b5 - quando enableFullCv6 = true)
     *   4 = CV5 (MAJ7 / 6 - quando enableFullCv6 = true)
     *   5 = CV6 (SUS4 / AUG - quando enableFullCv6 = true)
     */
    fun classifyChordVariation(playedChordId: Int, enableFullCv6: Boolean = false): Int {
        if (isLoaded) {
            try {
                return nativeClassifyChordVariation(playedChordId, enableFullCv6)
            } catch (_: Throwable) {}
        }
        if (enableFullCv6) {
            when (playedChordId) {
                11, 17, 18 -> return 3 // CV4 (Dim / m7b5)
                1, 2, 3, 5, 6, 28 -> return 4 // CV5 (Maj7 / 6)
                7, 20, 32, 33 -> return 5 // CV6 (Sus4 / Aug)
            }
        }
        return when (playedChordId) {
            in 8..18 -> 1 // MIN (CV2)
            in 19..27, 29 -> 2 // 7TH (CV3)
            else -> 0 // MAJ (CV1)
        }
    }

    fun quantizeTick1920(rawTick: Int, gridTicks: Int, totalTicks: Int): Int {
        if (isLoaded) {
            try {
                return nativeQuantizeTick1920(rawTick, gridTicks, totalTicks)
            } catch (_: Throwable) {}
        }
        if (totalTicks <= 0) return 0
        val safeRaw = ((rawTick % totalTicks) + totalTicks) % totalTicks
        if (gridTicks <= 1) return safeRaw
        var quantized = ((safeRaw + (gridTicks / 2)) / gridTicks) * gridTicks
        if (quantized >= totalTicks) quantized = 0
        return quantized.coerceIn(0, totalTicks - 1)
    }

    fun computeRecordedDurationTicks(
        rawOnTick: Int,
        rawOffTick: Int,
        originalLoopTick: Int,
        currentLoopTick: Int,
        totalTicks: Int,
        timestampOnNs: Long,
        timestampOffNs: Long,
        bpm: Float,
        isDrumTrack: Boolean
    ): Int {
        if (isLoaded) {
            try {
                return nativeComputeRecordedDurationTicks(
                    rawOnTick, rawOffTick,
                    originalLoopTick, currentLoopTick,
                    totalTicks, timestampOnNs, timestampOffNs,
                    bpm, isDrumTrack
                )
            } catch (_: Throwable) {}
        }
        val safeTotal = maxOf(1, totalTicks)
        val minGateTicks = if (isDrumTrack) 120 else 45
        val clockDelta = if (rawOffTick >= rawOnTick && rawOnTick >= 0) (rawOffTick - rawOnTick) else 0
        val safeBpm = bpm.coerceIn(20f, 300f)
        val nanosPerTick = (60_000_000_000.0 / safeBpm.toDouble()) / 1920.0
        val elapsedNs = maxOf(0L, timestampOffNs - timestampOnNs)
        val timeDelta = if (nanosPerTick > 1.0) kotlin.math.round(elapsedNs.toDouble() / nanosPerTick).toInt() else 0
        val loopDelta = if (currentLoopTick >= originalLoopTick) {
            currentLoopTick - originalLoopTick
        } else {
            maxOf(0, safeTotal - originalLoopTick + currentLoopTick)
        }
        var best = when {
            clockDelta > 0 && timeDelta > 0 -> minOf(clockDelta, timeDelta)
            clockDelta > 0 -> clockDelta
            timeDelta > 0 -> timeDelta
            else -> loopDelta
        }
        return maxOf(best, minGateTicks).coerceIn(minGateTicks, safeTotal)
    }

    // JNI Native Declarations
    private external fun nativeInit(sampleRate: Int, framesPerBurst: Int): Boolean
    private external fun nativeStart(): Boolean
    private external fun nativeStop()
    private external fun nativeSetMaxPolyphony(polyphony: Int)
    private external fun nativeNoteOn(channel: Int, note: Int, velocity: Int)
    private external fun nativeNoteOff(channel: Int, note: Int)
    private external fun nativeControlChange(channel: Int, controller: Int, value: Int)
    private external fun nativePitchBend(channel: Int, value: Int)
    private external fun nativeProgramChange(channel: Int, program: Int)
    private external fun nativeAllNotesOff(channel: Int)
    private external fun nativeRegisterSample(
        sampleId: Int,
        pcmData: FloatArray,
        stereoType: Int,
        sampleRate: Int,
        rootKey: Int,
        tuningCents: Int,
        loopStart: Int,
        loopEnd: Int,
        isLooped: Boolean
    )
    private external fun nativeRegisterSampleFromFile(
        sampleId: Int,
        filePath: String,
        byteOffset: Long,
        lengthSamples: Int,
        stereoType: Int,
        sampleRate: Int,
        rootKey: Int,
        tuningCents: Int,
        loopStart: Int,
        loopEnd: Int,
        isLooped: Boolean
    ): Boolean
    private external fun nativeLoadNordFileToChannel(channel: Int, filePath: String): Boolean
    private external fun nativeLoadNordPiano(slot: Int, filePath: String): Boolean
    private external fun nativeLoadNordSample(layer: Int, filePath: String): Boolean
    private external fun nativeLoadNordProgram(filePath: String, soundFoldersPath: String): Boolean
    private external fun nativeSetNordParam(paramId: String, value: Float)
    private external fun nativeGetNordParam(paramId: String): Float
    private external fun nativeInspectNordFile(filePath: String): String
    private external fun nativeSaveNordProgram(filePath: String, programName: String, categoryName: String): Boolean
    private external fun nativeClearChannelZones(channel: Int)
    private external fun nativeBeginChannelZones(channel: Int)
    private external fun nativeCommitChannelZones(channel: Int, isDrum: Boolean)
    private external fun nativeAddChannelZone(
        channel: Int,
        lowKey: Int,
        highKey: Int,
        lowVel: Int,
        highVel: Int,
        rootKey: Int,
        fineTune: Int,
        coarseTune: Int,
        pan: Float,
        sampleId: Int,
        loopMode: Int,
        attackSec: Float,
        decaySec: Float,
        sustainLevel: Float,
        releaseSec: Float,
        isDrum: Boolean,
        attenuationDb: Float,
        filterCutoffHz: Float,
        exclusiveClass: Int
    )
    private external fun nativeClearAllSamples()
    private external fun nativePruneUnusedSamples()
    private external fun nativeSetDrumKeyTuning(
        note: Int,
        pitchCoarse: Int,
        pitchFine: Int,
        level: Int,
        pan: Int,
        reverb: Int,
        chorus: Int
    )
    private external fun nativeResetDrumTuning()
    private external fun nativeSetDrumRoundRobinEnabled(enabled: Boolean)
    private external fun nativeSetChannelRoundRobinEnabled(channel: Int, enabled: Boolean)
    private external fun nativeSetChannelDrumMode(channel: Int, isDrum: Boolean)
    private external fun nativeResetDrumRoundRobin()
    private external fun nativeSetChannelSynthParams(
        channel: Int,
        customEnabled: Boolean,
        attackSec: Float,
        holdSec: Float,
        decaySec: Float,
        sustainLevel: Float,
        releaseSec: Float,
        cutoffHz: Float,
        resonance: Float,
        filterType: Int,
        velToFilter: Float,
        filterEnvAmount: Float,
        vibratoDepthCents: Float,
        vibratoRateHz: Float,
        vibratoDelaySec: Float,
        coarseTuneSemis: Int,
        fineTuneCents: Int,
        velSensitivity: Float,
        stereoWidth: Float,
        driveGain: Float
    )
    private external fun nativeResetChannelSynthParams(channel: Int)
    private external fun nativeSetMasterReverbParams(roomSize: Float, damping: Float, wetScale: Float)
    private external fun nativeSetMasterChorusParams(rateHz: Float, depthMs: Float, feedback: Float, wetScale: Float)
    private external fun nativeGetActiveVoices(): Int
    private external fun nativeIsRunning(): Boolean
    private external fun nativeIsExclusiveMode(): Boolean
    private external fun nativeGetXRunCount(): Int
    private external fun nativeGetDroppedCommands(): Long
    private external fun nativeTransposeStyleNote(
        srcMidiNote: Int,
        srcChannel: Int,
        dstChannel: Int,
        srcRoot: Int,
        srcChord: Int,
        ntr: Int,
        ntt: Int,
        bassOn: Boolean,
        highKey: Int,
        noteLow: Int,
        noteHigh: Int,
        rtr: Int,
        playedRoot: Int,
        playedChord: Int,
        bassPedalRoot: Int
    ): Int
    private external fun nativeTransposeMultiEngineNote(
        engineType: Int,
        srcMidiNote: Int,
        srcChannel: Int,
        dstChannel: Int,
        srcRoot: Int,
        srcChord: Int,
        ntr: Int,
        ntt: Int,
        bassOn: Boolean,
        highKey: Int,
        noteLow: Int,
        noteHigh: Int,
        playedRoot: Int,
        playedChord: Int,
        bassPedalRoot: Int,
        korgWrapAroundKey: Int,
        bassToLowest: Boolean,
        nttMode: Int,
        closeVoicingEnabled: Boolean,
        octaveBassEnabled: Boolean,
        fullCv6Enabled: Boolean
    ): Int
    private external fun nativeClassifyChordVariation(
        playedChordId: Int,
        enableFullCv6: Boolean
    ): Int
    private external fun nativeQuantizeTick1920(
        rawTick: Int,
        gridTicks: Int,
        totalTicks: Int
    ): Int
    private external fun nativeComputeRecordedDurationTicks(
        rawOnTick: Int,
        rawOffTick: Int,
        originalLoopTick: Int,
        currentLoopTick: Int,
        totalTicks: Int,
        timestampOnNs: Long,
        timestampOffNs: Long,
        bpm: Float,
        isDrumTrack: Boolean
    ): Int
    private external fun nativeRemapXgDrumToGm(note: Int): Int
    private external fun nativeGenerateRightHandHarmony(
        melodyNote: Int,
        playedRoot: Int,
        playedChord: Int,
        enableCloseHarmony: Boolean,
        enableWideHarmony: Boolean,
        enableThirdHarmony: Boolean
    ): IntArray?
    private external fun nativeComputeFillInJumpTick(
        currentSectionTick: Int,
        ticksPerMeasure: Int,
        fillInTotalTicks: Int
    ): Int
    private external fun nativeScaleVariationVelocity(
        rawVel: Int,
        variationIndex0to3: Int
    ): Int
}

