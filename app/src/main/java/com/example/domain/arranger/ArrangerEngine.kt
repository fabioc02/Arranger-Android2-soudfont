package com.example.domain.arranger

import com.example.domain.casm.CasmPlaybackEngine
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.CasmChannel
import com.example.domain.models.Chord
import com.example.domain.models.MidiEvent
import com.example.domain.models.RTR
import com.example.domain.models.StyleSection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * ARRANGER ENGINE (Yamaha SFF1 / One Man Band 10)
 * - Filtra sub-tracks via NoteMute (12 bits) e ChordMute (34 bits)
 * - Roteia SourceChannel -> DestChannel conforme Ctab
 * - Aplica Retrigger Rule (RTR) em mudanças de acorde no meio do compasso
 * - Aplica Style Loudness Correction (Main A=-5, Main B=0, Main C=+5, Main D=+10)
 * - Aplica tradução oficial XG -> GM (XgDrumSetToGm.sty) nos canais de bateria
 */
class ArrangerEngine(
    val state: ArrangerCoreState,
    val ppq: Int = 1920
) {
    private val clock = ArrangerClock(state, ppq, ::onTick)
    val chordDetector = ChordDetectorCore(state)
    val casmEngine = CasmPlaybackEngine(state)
    var voiceManager: VoiceManager? = null

    private val commandQueue = ConcurrentLinkedQueue<ArrangerCommand>()

    init {
        com.example.MidiState.stopMainArrangerEngine = { stop() }
    }

    data class ActiveStyleNote(
        val srcChannel: Int,
        var dstChannel: Int,
        val sectionName: String,
        val originalMidiNote: Int,
        var soundingMidiNote: Int,
        val velocity: Int,
        var rule: CasmChannel,
        val customNoteOffTick: Long = -1L,
        var baseTransposedNote: Int = soundingMidiNote
    )

    private class IndexedTrack(
        val ticks: LongArray,
        val eventsByTick: Array<Array<MidiEvent>>
    ) {
        private var lastIdx = 0

        fun getEventsAt(tick: Long): Array<MidiEvent>? {
            val len = ticks.size
            if (len == 0) return null
            val idx = lastIdx
            if (idx < len) {
                val t = ticks[idx]
                if (t == tick) {
                    lastIdx = idx + 1
                    return eventsByTick[idx]
                }
                if (t > tick && (idx == 0 || ticks[idx - 1] < tick)) {
                    return null
                }
            }
            var lo = 0
            var hi = len - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val mv = ticks[mid]
                if (mv < tick) {
                    lo = mid + 1
                } else if (mv > tick) {
                    hi = mid - 1
                } else {
                    lastIdx = mid + 1
                    return eventsByTick[mid]
                }
            }
            lastIdx = lo
            return null
        }

        fun findNextNoteOffTick(afterTick: Long, channel: Int, note: Int): Long {
            val len = ticks.size
            if (len == 0) return -1L
            var lo = 0
            var hi = len
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (ticks[mid] <= afterTick) lo = mid + 1 else hi = mid
            }
            for (i in lo until len) {
                val evs = eventsByTick[i]
                for (j in evs.indices) {
                    val ev = evs[j]
                    if ((ev is MidiEvent.NoteOff && ev.channel == channel && ev.note == note) ||
                        (ev is MidiEvent.NoteOn && ev.channel == channel && ev.note == note && ev.velocity == 0)
                    ) {
                        return ticks[i]
                    }
                }
            }
            return -1L
        }
    }

    private class IndexedSection(
        val name: String,
        val tracks: Array<IndexedTrack>
    )

    @Volatile
    private var indexedStyleRef: com.example.domain.models.StyFile? = null

    @Volatile
    private var indexedSections: Map<StyleSection, IndexedSection> = emptyMap()

    private fun buildIndexedStyle(styFile: com.example.domain.models.StyFile): Map<StyleSection, IndexedSection> {
        val result = java.util.EnumMap<StyleSection, IndexedSection>(StyleSection::class.java)
        for ((secEnum, secData) in styFile.sections) {
            val trackList = ArrayList<IndexedTrack>(secData.tracks.size)
            for ((_, track) in secData.tracks) {
                if (track.events.isEmpty()) continue
                val grouped = java.util.TreeMap<Long, ArrayList<MidiEvent>>()
                for (i in 0 until track.events.size) {
                    val ev = track.events[i]
                    var bucket = grouped[ev.tick]
                    if (bucket == null) {
                        bucket = ArrayList(4)
                        grouped[ev.tick] = bucket
                    }
                    bucket.add(ev)
                }
                val tickArr = LongArray(grouped.size)
                val evArr = arrayOfNulls<Array<MidiEvent>>(grouped.size)
                var idx = 0
                for ((t, list) in grouped) {
                    tickArr[idx] = t
                    evArr[idx] = list.toTypedArray()
                    idx++
                }
                @Suppress("UNCHECKED_CAST")
                trackList.add(IndexedTrack(tickArr, evArr as Array<Array<MidiEvent>>))
            }
            result[secEnum] = IndexedSection(secData.name, trackList.toTypedArray())
        }
        return result
    }

    private fun ensureIndexedStyle(styFile: com.example.domain.models.StyFile): Map<StyleSection, IndexedSection> {
        if (indexedStyleRef === styFile) return indexedSections
        val built = buildIndexedStyle(styFile)
        indexedSections = built
        indexedStyleRef = styFile
        return built
    }

    // Key: packed Int ((srcChannel shl 8) or originalMidiNote) — zero Pair boxing!
    private val activeStyleNotes = HashMap<Int, ActiveStyleNote>(64)
    private val lastSoundingPitchByKey = IntArray(4096) { -1 }
    private val lastDstChannelByKey = IntArray(4096) { -1 }
    private var hasCustomNoteOffs: Boolean = false

    private fun packNoteKey(srcChannel: Int, note: Int): Int = ((srcChannel and 0xFF) shl 8) or (note and 0xFF)

    @Synchronized
    private fun clearActiveStyleNotes() {
        activeStyleNotes.clear()
        lastSoundingPitchByKey.fill(-1)
        lastDstChannelByKey.fill(-1)
        hasCustomNoteOffs = false
    }

    @Volatile
    private var lastEvaluatedChord: Chord? = null

    @Volatile
    private var lastEvaluatedBass: Int = -1

    @Volatile
    private var lastActiveMainSection: StyleSection = StyleSection.MainA

    @Volatile
    private var barloopLockedBarStartTick: Int = 0

    // Rastreia quais canais de destino (0..15) selecionaram Bank Select MSB == 8 (Yamaha MegaVoice)
    private val isMegaVoiceChannel = BooleanArray(16)

    // Estado do Humanizador de 5 Eixos (SmfEditHumanize jmseq.dll 0x10034DE0..0x100356D0)
    private val humanizeRandom = java.util.Random()
    private val channelOriginalProgram = IntArray(16) { -1 }
    private val channelTempBassActive = BooleanArray(16)
    private val channelPendingMsb = IntArray(16) { if (it == 8 || it == 9) 127 else 0 }
    private val channelPendingLsb = IntArray(16) { 0 }
    private val lastDrumKitSignature = arrayOfNulls<String>(16)
    private val lastSentCcValue = Array(16) { IntArray(128) { -1 } }
    @Volatile
    private var styleDrumSetupApplied: Boolean = false
    private val nrpnMsbByCh = IntArray(16) { -1 }
    private val nrpnLsbByCh = IntArray(16) { -1 }
    private val runtimeDrumCoarse = IntArray(128) { 64 }
    private val runtimeDrumFine = IntArray(128) { 64 }
    private val runtimeDrumLevel = IntArray(128) { 127 }
    private val runtimeDrumPan = IntArray(128) { 64 }
    private val runtimeDrumReverb = IntArray(128) { 0 }
    private val runtimeDrumChorus = IntArray(128) { 0 }

    private fun resetSetupDedupCache() {
        for (ch in 0..15) {
            lastSentCcValue[ch].fill(-1)
        }
        styleDrumSetupApplied = false
    }

    private fun sendControlChangeDedup(dstCh: Int, controller: Int, value: Int, targetTimeNs: Long) {
        val ch = dstCh.coerceIn(0, 15)
        val cc = controller.coerceIn(0, 127)
        val v = value.coerceIn(0, 127)
        if (lastSentCcValue[ch][cc] == v) return
        lastSentCcValue[ch][cc] = v
        MidiDispatcher.sendControlChange(ch, cc, v, targetTimeNs)
    }

    private fun isStaticLoopSetupCc(controller: Int): Boolean {
        return when (controller) {
            0, 6, 7, 10, 32, 64, 66, 72, 91, 93, 94, 98, 99 -> true
            else -> false
        }
    }

    private fun isDrumSetupSysEx(data: ByteArray): Boolean {
        if (data.size >= 9 &&
            (data[0].toInt() and 0xFF) == 0xF0 &&
            (data[1].toInt() and 0xFF) == 0x43 &&
            (data[3].toInt() and 0xFF) == 0x4C &&
            ((data[4].toInt() and 0xFF) == 0x30 || (data[4].toInt() and 0xFF) == 0x31)
        ) {
            return true
        }
        return false
    }

    internal fun alignSectionLengthToBar(rawLengthTicks: Long, barTicks: Int, section: StyleSection): Long {
        if (rawLengthTicks <= 0L || barTicks <= 0) return rawLengthTicks
        val b = barTicks.toLong()
        val rem = rawLengthTicks % b
        if (rem == 0L) return rawLengthTicks
        val isMusicalLoopOrFill = section.name.startsWith("Main") ||
            section.name.startsWith("FillIn") ||
            section == StyleSection.Break
        if (!isMusicalLoopOrFill) return rawLengthTicks
        if (rawLengthTicks < b) return b
        val tol = (b / 4L).coerceAtLeast(1L)
        return when {
            (b - rem) <= tol -> rawLengthTicks + (b - rem)
            rem <= tol -> (rawLengthTicks - rem).coerceAtLeast(b)
            else -> rawLengthTicks
        }
    }

    private fun applyLiveDrumParamsToChannel(dstCh: Int, targetTimeNs: Long) {
        if (dstCh != 8 && dstCh != 9) return
        val paramsMap = com.example.MidiState.liveDrumParams
        if (paramsMap.isEmpty()) return
        val setupByte: Byte = if (dstCh == 8) 0x31.toByte() else 0x30.toByte()
        paramsMap.forEach { (noteKey, params) ->
            if (noteKey in 0..127) {
                runtimeDrumCoarse[noteKey] = params.pitchCoarse
                runtimeDrumFine[noteKey] = params.pitchFine
                runtimeDrumLevel[noteKey] = params.level
                runtimeDrumPan[noteKey] = params.pan
                runtimeDrumReverb[noteKey] = params.reverb
                runtimeDrumChorus[noteKey] = params.chorus
            }
            com.example.domain.audio.NativeAudioBridge.setDrumKeyTuning(
                note = noteKey,
                pitchCoarse = params.pitchCoarse,
                pitchFine = params.pitchFine,
                level = params.level,
                pan = params.pan,
                reverb = params.reverb,
                chorus = params.chorus
            )
            fun sendNRPN(nrpnMsb: Int, paramVal: Int) {
                MidiDispatcher.sendControlChange(dstCh, 99, nrpnMsb, targetTimeNs)
                MidiDispatcher.sendControlChange(dstCh, 98, noteKey and 0x7F, targetTimeNs)
                MidiDispatcher.sendControlChange(dstCh, 6, paramVal and 0x7F, targetTimeNs)
            }
            sendNRPN(24, params.pitchCoarse)
            sendNRPN(25, params.pitchFine)
            sendNRPN(26, params.level)
            sendNRPN(28, params.pan)
            sendNRPN(29, params.reverb)
            sendNRPN(30, params.chorus)
            val sysexHeader = byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, setupByte, (noteKey and 0x7F).toByte())
            MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(0, (params.pitchCoarse and 0x7F).toByte(), 0xF7.toByte()))
            MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(1, (params.pitchFine and 0x7F).toByte(), 0xF7.toByte()))
            MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(2, (params.level and 0x7F).toByte(), 0xF7.toByte()))
            MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(4, (params.pan and 0x7F).toByte(), 0xF7.toByte()))
            MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(5, (params.reverb and 0x7F).toByte(), 0xF7.toByte()))
            MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(6, (params.chorus and 0x7F).toByte(), 0xF7.toByte()))
        }
    }

    private fun trackDrumNrpnForNative(dstCh: Int, controller: Int, value: Int) {
        if (dstCh != 8 && dstCh != 9) return
        when (controller) {
            99 -> nrpnMsbByCh[dstCh] = value and 0x7F
            98 -> nrpnLsbByCh[dstCh] = value and 0x7F
            6 -> {
                val msb = nrpnMsbByCh[dstCh]
                val key = nrpnLsbByCh[dstCh]
                if (msb in 24..30 && key in 0..127) {
                    val v = value and 0x7F
                    when (msb) {
                        24 -> runtimeDrumCoarse[key] = v
                        25 -> runtimeDrumFine[key] = v
                        26 -> runtimeDrumLevel[key] = v
                        28 -> runtimeDrumPan[key] = v
                        29 -> runtimeDrumReverb[key] = v
                        30 -> runtimeDrumChorus[key] = v
                    }
                    com.example.domain.audio.NativeAudioBridge.setDrumKeyTuning(
                        note = key,
                        pitchCoarse = runtimeDrumCoarse[key],
                        pitchFine = runtimeDrumFine[key],
                        level = runtimeDrumLevel[key],
                        pan = runtimeDrumPan[key],
                        reverb = runtimeDrumReverb[key],
                        chorus = runtimeDrumChorus[key]
                    )
                }
            }
        }
    }

    // Troca de Estilo Quantizada no Fim do Compasso sem Engasgos (jmseq.dll 0x1002D850 & 0x1000270E)
    @Volatile
    private var pendingStyleSwitch: com.example.domain.models.StyFile? = null

    // Ganho de Normalização de Volume por Canal (Style Loudness Correction: Off / Average / Fixed)
    private val styleChannelLoudnessGain = FloatArray(16) { 1.0f }
    private val styleChannelBaseCC7 = IntArray(16) { 100 }

    init {
        chordDetector.onChordChanged = { _, _ ->
            // A avaliação de Retrigger (onChordChangedMidMeasure) ocorre de forma 100% determinística
            // no próximo tick do ArrangerClockThread (onTick < 0.26ms), evitando condição de corrida
            // multi-thread em activeStyleNotes quando o músico dedilha notas rápidas na mão esquerda!
        }
        chordDetector.onThreeAdjacentNotesTrigger = { lowestPc ->
            when (com.example.MidiState.threeAdjacentTriggerMode) {
                com.example.ThreeAdjacentNotesMode.FILL_AND_ENDING -> {
                    if (lowestPc in 0..4) {
                        triggerFillForCurrentVariation()
                    } else {
                        triggerEndingForCurrentVariation()
                    }
                }
                com.example.ThreeAdjacentNotesMode.ALL_FILL -> {
                    triggerFillForCurrentVariation()
                }
                com.example.ThreeAdjacentNotesMode.ALL_BREAK -> {
                    sendCommand(ArrangerCommand.ChangeSection(StyleSection.Break))
                }
                com.example.ThreeAdjacentNotesMode.OFF -> {}
            }
        }
        chordDetector.onLeftHandFirstKeyDown = onLeftHandFirstKeyDown@{ velocity, isIsolatedLeftZone ->
            if (com.example.MidiState.confirmRestartProtected) {
                if (isIsolatedLeftZone) {
                    com.example.MidiState.confirmRestartProtected = false
                } else {
                    return@onLeftHandFirstKeyDown
                }
            }
            if (com.example.MidiState.touchSensitiveVariations) {
                val targetMain = when (velocity.coerceIn(1, 127)) {
                    in 1..45 -> StyleSection.MainA
                    in 46..75 -> StyleSection.MainB
                    in 76..105 -> StyleSection.MainC
                    else -> StyleSection.MainD
                }
                if (targetMain != lastActiveMainSection) {
                    sendCommand(ArrangerCommand.ChangeSection(targetMain))
                }
            }
            if (!state.isPlaying.get() && (com.example.MidiState.syncStartArmed || com.example.MidiState.syncStopEnabled)) {
                com.example.MidiState.syncStartArmed = false
                start()
            }
        }
        chordDetector.onAllLeftKeysReleased = {
            if (com.example.MidiState.syncStopEnabled && state.isPlaying.get() && !state.leftHoldEnabled.get()) {
                stop()
                com.example.MidiState.syncStartArmed = true
            }
        }
    }

    private fun triggerFillForCurrentVariation() {
        val cur = state.currentSection.get()
        val baseMain = if (cur.name.startsWith("Main")) cur else lastActiveMainSection
        val fillSec = when (baseMain) {
            StyleSection.MainA -> StyleSection.FillInAA
            StyleSection.MainB -> StyleSection.FillInBB
            StyleSection.MainC -> StyleSection.FillInCC
            StyleSection.MainD -> StyleSection.FillInDD
            else -> StyleSection.FillInAA
        }
        sendCommand(ArrangerCommand.ChangeSection(fillSec))
    }

    private fun triggerEndingForCurrentVariation() {
        val cur = state.currentSection.get()
        val baseMain = if (cur.name.startsWith("Main")) cur else lastActiveMainSection
        val endingSec = when (baseMain) {
            StyleSection.MainA -> StyleSection.EndingA
            StyleSection.MainB -> StyleSection.EndingB
            StyleSection.MainC -> StyleSection.EndingC
            StyleSection.MainD -> StyleSection.EndingD
            else -> StyleSection.EndingA
        }
        sendCommand(ArrangerCommand.ChangeSection(endingSec))
    }

    /**
     * Filtra mensagens SysEx de GM Reset (F0 7E 7F 09 01 F7) ou XG System On (F0 43 10 4C 00 00 7E 00 F7)
     * embutidas em estilos para nunca zerar os timbres do músico (Ch 1..4) nem cortar caudas de Reverb.
     */
    private fun isSystemResetSysEx(data: ByteArray): Boolean {
        if (data.size >= 6 &&
            (data[0].toInt() and 0xFF) == 0xF0 &&
            (data[1].toInt() and 0xFF) == 0x7E &&
            (data[3].toInt() and 0xFF) == 0x09
        ) {
            return true
        }
        if (data.size >= 9 &&
            (data[0].toInt() and 0xFF) == 0xF0 &&
            (data[1].toInt() and 0xFF) == 0x43 &&
            (data[3].toInt() and 0xFF) == 0x4C &&
            (data[4].toInt() and 0xFF) == 0x00 &&
            (data[5].toInt() and 0xFF) == 0x00 &&
            (data[6].toInt() and 0xFF) == 0x7E
        ) {
            return true
        }
        return false
    }

    /**
     * Tabela Exata de Controller Defaults na Troca de Estilo (`jmseq.dll` `0x1002D850`):
     * Reseta individualmente apenas os canais de acompanhamento Ch 9..16 (índices 8..15)
     * sem enviar GM Reset (F0 7E 7F 09 01 F7), preservando intactos os canais Ch 1..4 da mão direita/esquerda.
     */
    private fun isChannelUsingSoundFont(dstCh: Int): Boolean {
        if (com.example.MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
            return false
        }
        val veSf = com.example.domain.models.VoiceEngine.channels.getOrNull(dstCh)
            ?.takeIf { it.isEnabled && it.isSoundFontMode }?.soundFontVoice
        val trkSf = com.example.MidiRhythmState.tracks.firstOrNull { it.channel - 1 == dstCh }?.soundFontVoice
        return voiceManager?.isChannelSoundFont(dstCh) == true ||
            com.example.MidiState.soundFontSynth.isChannelSoundFont(dstCh) ||
            veSf != null ||
            trkSf != null
    }

    private fun resolveChannelSoundFont(dstCh: Int): com.example.domain.soundfont.model.SoundFontVoice? {
        val veSf = com.example.domain.models.VoiceEngine.channels.getOrNull(dstCh)
            ?.takeIf { it.isEnabled && it.isSoundFontMode }?.soundFontVoice
        val trkSf = com.example.MidiRhythmState.tracks.firstOrNull { it.channel - 1 == dstCh }?.soundFontVoice
        return com.example.MidiState.soundFontSynth.getChannelVoice(dstCh)
            ?: voiceManager?.channelSoundFontRemap?.get(dstCh)
            ?: veSf
            ?: trkSf
    }

    private fun sendOmb11ControllerDefaults(targetTimeNs: Long = System.nanoTime()) {
        for (ch in 8..15) {
            val isSfOverride = isChannelUsingSoundFont(ch)
            val override = voiceManager?.channelRemap?.get(ch)
            if (!isSfOverride && override == null) {
                val defaultMsb = if (ch == 8 || ch == 9) 127 else 0
                MidiDispatcher.sendControlChange(ch, 0, defaultMsb, targetTimeNs)
                MidiDispatcher.sendControlChange(ch, 32, 0, targetTimeNs)
            }
            MidiDispatcher.sendControlChange(ch, 64, 0, targetTimeNs)  // Sustain Pedal = 0
            MidiDispatcher.sendControlChange(ch, 66, 0, targetTimeNs)  // Sostenuto Pedal = 0
            MidiDispatcher.sendControlChange(ch, 1, 0, targetTimeNs)   // Modulation = 0
            MidiDispatcher.sendControlChange(ch, 5, 0, targetTimeNs)   // Portamento Time = 0
            val defaultVol = voiceManager?.channelVolumes?.get(ch)
                ?: (127 * styleChannelLoudnessGain[ch]).toInt().coerceIn(1, 127)
            MidiDispatcher.sendControlChange(ch, 7, defaultVol, targetTimeNs) // Volume = 127 (escalado)
            val defaultPan = voiceManager?.channelPans?.get(ch) ?: 64
            MidiDispatcher.sendControlChange(ch, 10, defaultPan, targetTimeNs) // Pan = 64
            MidiDispatcher.sendControlChange(ch, 11, 127, targetTimeNs) // Expression = 127
            MidiDispatcher.sendControlChange(ch, 71, 64, targetTimeNs)  // Filter Resonance = 64
            MidiDispatcher.sendControlChange(ch, 72, 64, targetTimeNs)  // Release Time = 64
            MidiDispatcher.sendControlChange(ch, 73, 64, targetTimeNs)  // Attack Time = 64
            MidiDispatcher.sendControlChange(ch, 74, 64, targetTimeNs)  // Filter Cutoff = 64
            val defaultRev = voiceManager?.channelReverbs?.get(ch) ?: if (ch == 8 || ch == 9) 0 else 40
            MidiDispatcher.sendControlChange(ch, 91, defaultRev, targetTimeNs) // Reverb Send = 0 (Bateria limpa) / 40 (Melódicos)
            val defaultCho = voiceManager?.channelChoruses?.get(ch) ?: 0
            MidiDispatcher.sendControlChange(ch, 93, defaultCho, targetTimeNs) // Chorus Send = 0
        }
    }

    /**
     * Normalizador de Volume de Estilos da Internet (`Style Loudness Correction`: `Off`, `Average`, `Fixed`).
     * Analisa a energia média `(CC7 / 127) * (Velocity / 127)` de todas as notas de `Main A..D` nos canais 9..16.
     */
    fun computeStyleLoudnessGains(styFile: com.example.domain.models.StyFile?) {
        for (i in 0..15) {
            styleChannelLoudnessGain[i] = 1.0f
        }
        if (styFile == null) return
        val mode = com.example.MidiState.styleLoudnessMode
        if (mode == com.example.StyleLoudnessMode.OFF) return

        val initialCC7 = IntArray(16) { 100 }
        val defaultChord = Chord(0, com.example.domain.models.ChordType.Major)

        // Captura CC#7 iniciais das seções do estilo
        styFile.sections.values.forEach { sec ->
            sec.tracks.values.forEach { track ->
                track.events.filter { it.tick == 0L }.forEach { ev ->
                    if (ev is MidiEvent.ControlChange && ev.controller == 7) {
                        val rule = casmEngine.resolveActiveRule(ev.channel, sec.name, defaultChord)
                        val dstCh = (rule?.destChannel ?: ev.channel).coerceIn(0, 15)
                        initialCC7[dstCh] = ev.value.coerceIn(1, 127)
                    }
                }
            }
        }
        for (ch in 0..15) {
            styleChannelBaseCC7[ch] = initialCC7[ch]
        }

        val mainSections = listOf(StyleSection.MainA, StyleSection.MainB, StyleSection.MainC, StyleSection.MainD)
            .mapNotNull { styFile.sections[it] }
            .ifEmpty { styFile.sections.values.toList() }

        val chEnergySum = FloatArray(16)
        val chNoteCount = IntArray(16)
        var totalEnergySum = 0.0f
        var totalNoteCount = 0

        mainSections.forEach { sec ->
            sec.tracks.values.forEach { track ->
                track.events.forEach { ev ->
                    if (ev is MidiEvent.NoteOn && ev.velocity > 0) {
                        val rule = casmEngine.resolveActiveRule(ev.channel, sec.name, defaultChord)
                        val dstCh = (rule?.destChannel ?: ev.channel).coerceIn(0, 15)
                        if (dstCh in 8..15) {
                            val cc7Factor = initialCC7[dstCh].coerceIn(1, 127) / 127.0f
                            val velFactor = ev.velocity.coerceIn(1, 127) / 127.0f
                            val energy = cc7Factor * velFactor
                            chEnergySum[dstCh] += energy
                            chNoteCount[dstCh]++
                            totalEnergySum += energy
                            totalNoteCount++
                        }
                    }
                }
            }
        }

        val targetEnergy = 0.62f
        when (mode) {
            com.example.StyleLoudnessMode.AVERAGE -> {
                if (totalNoteCount > 0) {
                    val styleMeanEnergy = (totalEnergySum / totalNoteCount).coerceAtLeast(0.05f)
                    val styleGain = (targetEnergy / styleMeanEnergy).coerceIn(0.5f, 1.8f)
                    for (ch in 8..15) {
                        styleChannelLoudnessGain[ch] = styleGain
                    }
                }
            }
            com.example.StyleLoudnessMode.FIXED -> {
                val fallbackMean = if (totalNoteCount > 0) (totalEnergySum / totalNoteCount).coerceAtLeast(0.05f) else targetEnergy
                for (ch in 8..15) {
                    val chMean = if (chNoteCount[ch] > 0) {
                        (chEnergySum[ch] / chNoteCount[ch]).coerceAtLeast(0.05f)
                    } else {
                        fallbackMean
                    }
                    styleChannelLoudnessGain[ch] = (targetEnergy / chMean).coerceIn(0.5f, 1.8f)
                }
            }
            com.example.StyleLoudnessMode.OFF -> {}
        }
    }

    fun recalculateStyleLoudnessNow() {
        val style = state.loadedStyle.get() ?: return
        computeStyleLoudnessGains(style)
        val nowNs = System.nanoTime()
        for (ch in 8..15) {
            val userVol = voiceManager?.channelVolumes?.get(ch)
            val baseVol = styleChannelBaseCC7[ch].coerceIn(1, 127)
            val scaledVol = userVol ?: (baseVol * styleChannelLoudnessGain[ch]).toInt().coerceIn(1, 127)
            MidiDispatcher.sendControlChange(ch, 7, scaledVol, nowNs)
        }
    }

    /**
     * Índice da variação atual (0 = Main/Intro/Ending/Fill A, 1 = B, 2 = C, 3 = D)
     * para a curva dinâmica do One Man Band 10/11 (-8, 0, +8, +15).
     */
    private fun getSectionVariationIndex(section: StyleSection): Int {
        return when (section) {
            StyleSection.MainA, StyleSection.IntroA, StyleSection.EndingA, StyleSection.FillInAA -> 0
            StyleSection.MainB, StyleSection.IntroB, StyleSection.EndingB, StyleSection.FillInBB, StyleSection.FillInAB, StyleSection.FillInBA, StyleSection.Break -> 1
            StyleSection.MainC, StyleSection.IntroC, StyleSection.EndingC, StyleSection.FillInCC -> 2
            StyleSection.MainD, StyleSection.IntroD, StyleSection.EndingD, StyleSection.FillInDD, StyleSection.FillInCD -> 3
            else -> 1
        }
    }

    /**
     * Executa o cabeçalho de mixagem (SInt / Tick 0) da seção:
     * CC#0 (Bank MSB), CC#32 (Bank LSB), Program Change, CC#7 (Volume),
     * CC#10 (Pan), CC#11 (Expression), CC#91 (Reverb), CC#93 (Chorus) e Time Signature Meta.
     * Sem isso, todas as tracks tocariam no volume máximo (127) e cobririam o solo!
     */
    private fun applySectionSetupEvents(
        sectionData: com.example.domain.models.SectionData?,
        targetTimeNs: Long = System.nanoTime(),
        isFillJump: Boolean = false
    ) {
        if (sectionData == null) return
        val currentChord = state.currentChord.get()
        val initEvents = sectionData.tracks.values.flatMap { track ->
            track.events.filter { it.tick == 0L }
        }
        var appliedDrumParamsHere = false

        initEvents.forEach { event ->
            when (event) {
                is MidiEvent.ControlChange -> {
                    val rule = casmEngine.resolveActiveRule(event.channel, sectionData.name, currentChord)
                    val dstCh = (rule?.destChannel ?: event.channel).coerceIn(0, 15)
                    val isSfOverride = isChannelUsingSoundFont(dstCh)
                    val override = voiceManager?.channelRemap?.get(dstCh)
                    val isDrumCh = (dstCh == 8 || dstCh == 9)
                    val isDrumNrpn = isDrumCh && (event.controller == 98 || event.controller == 99 || event.controller == 6)

                    // Evita rajadas redundantes de NRPN de bateria ao entrar em Fill-In ou trocar de seção no mesmo estilo
                    if (isDrumNrpn && (isFillJump || styleDrumSetupApplied)) {
                        return@forEach
                    }

                    if (event.controller == 0) {
                        isMegaVoiceChannel[dstCh] = (event.value == 8)
                        channelPendingMsb[dstCh] = if (event.value == 8) 0 else event.value.coerceIn(0, 127)
                    } else if (event.controller == 32) {
                        channelPendingLsb[dstCh] = event.value.coerceIn(0, 127)
                    }
                    trackDrumNrpnForNative(dstCh, event.controller, event.value)
                    if (isDrumNrpn) {
                        appliedDrumParamsHere = true
                    }
                    if ((isSfOverride || override != null) && (event.controller == 0 || event.controller == 32)) {
                        // Preserva o banco do SoundFont ou override do usuário
                    } else if (event.controller == 0 && event.value == 8) {
                        // Filtro Anti-MegaVoice: redireciona Bank MSB 8 (MegaVoice) para Bank MSB 0 (GM Normal)
                        sendControlChangeDedup(dstCh, 0, 0, targetTimeNs)
                    } else if (event.controller == 64 || event.controller == 66) {
                        // Acordes e acompanhamento são controlados estritamente por NoteOn/NoteOff do estilo: nunca trava pedal de sustain/sostenuto!
                        sendControlChangeDedup(dstCh, event.controller, 0, targetTimeNs)
                    } else if (event.controller == 7) {
                        styleChannelBaseCC7[dstCh] = event.value.coerceIn(1, 127)
                        val scaledDefault = if (dstCh in 8..15) {
                            (event.value * styleChannelLoudnessGain[dstCh]).toInt().coerceIn(1, 127)
                        } else {
                            event.value
                        }
                        val vol = voiceManager?.channelVolumes?.get(dstCh) ?: scaledDefault
                        sendControlChangeDedup(dstCh, 7, vol, targetTimeNs)
                    } else if (event.controller == 10) {
                        val pan = voiceManager?.channelPans?.get(dstCh) ?: event.value
                        sendControlChangeDedup(dstCh, 10, pan, targetTimeNs)
                    } else if (event.controller == 91) {
                        val rev = voiceManager?.channelReverbs?.get(dstCh)
                            ?: if (isDrumCh && !isSfOverride) event.value.coerceAtMost(12) else event.value
                        sendControlChangeDedup(dstCh, 91, rev, targetTimeNs)
                    } else if (event.controller == 93) {
                        val cho = voiceManager?.channelChoruses?.get(dstCh) ?: event.value
                        sendControlChangeDedup(dstCh, 93, cho, targetTimeNs)
                    } else if (event.controller == 94) {
                        sendControlChangeDedup(dstCh, 94, event.value, targetTimeNs)
                    } else if (event.controller == 72 && dstCh in 8..15) {
                        // Nunca permite que CC#72 (Release Time) do .STY estique o release transformando acordes em sustain
                        sendControlChangeDedup(dstCh, 72, event.value.coerceAtMost(64), targetTimeNs)
                    } else if (event.controller == 0 || event.controller == 32) {
                        sendControlChangeDedup(dstCh, event.controller, event.value, targetTimeNs)
                    } else {
                        MidiDispatcher.sendControlChange(dstCh, event.controller, event.value, targetTimeNs)
                    }
                }
                is MidiEvent.ProgramChange -> {
                    val rule = casmEngine.resolveActiveRule(event.channel, sectionData.name, currentChord)
                    val dstCh = (rule?.destChannel ?: event.channel).coerceIn(0, 15)
                    val isSfOverride = isChannelUsingSoundFont(dstCh)
                    val override = voiceManager?.channelRemap?.get(dstCh)
                    val effMsb = override?.msb ?: channelPendingMsb[dstCh]
                    val effLsb = override?.lsb ?: channelPendingLsb[dstCh]
                    val effPc = override?.pc ?: event.program
                    channelOriginalProgram[dstCh] = effPc
                    channelTempBassActive[dstCh] = false
                    if (isSfOverride) {
                        val currentAssigned = com.example.MidiState.soundFontSynth.getChannelVoice(dstCh)
                        val sf = resolveChannelSoundFont(dstCh)
                        if (sf != null && currentAssigned?.id != sf.id) {
                            com.example.MidiState.soundFontSynth.setChannelVoice(dstCh, sf)
                        }
                    } else {
                        val isDrumCh = (dstCh == 8 || dstCh == 9)
                        val kitSig = "$effMsb:$effLsb:$effPc"
                        if (lastDrumKitSignature[dstCh] != kitSig) {
                            lastDrumKitSignature[dstCh] = kitSig
                            com.example.MidiRhythmState.sendXgPartModeForTrack(dstCh, isDrumCh)
                            MidiDispatcher.sendProgramChange(dstCh, effMsb, effLsb, effPc)
                            if (isDrumCh) {
                                applyLiveDrumParamsToChannel(dstCh, targetTimeNs)
                                appliedDrumParamsHere = true
                            }
                        }
                    }
                }
                is MidiEvent.Meta -> {
                    if (event.type == 0x58 && event.data.size >= 2) {
                        val nn = (event.data[0].toInt() and 0xFF).coerceIn(1, 16)
                        val dd = (1 shl (event.data[1].toInt() and 0xFF).coerceIn(0, 4)).coerceIn(1, 16)
                        state.timeSigNumerator = nn
                        state.timeSigDenominator = dd
                    }
                }
                is MidiEvent.SysEx -> {
                    if (!isSystemResetSysEx(event.data) && !isXgPartModeSysEx(event.data)) {
                        if (isDrumSetupSysEx(event.data)) {
                            if (!isFillJump && !styleDrumSetupApplied) {
                                MidiDispatcher.sendSysEx(event.data)
                                appliedDrumParamsHere = true
                            }
                        } else if (!isFillJump) {
                            MidiDispatcher.sendSysEx(event.data)
                        }
                    }
                }
                else -> {}
            }
        }
        if (appliedDrumParamsHere) {
            styleDrumSetupApplied = true
        }
    }

    private fun isXgPartModeSysEx(data: ByteArray): Boolean {
        if (data.size >= 9 &&
            (data[0].toInt() and 0xFF) == 0xF0 &&
            (data[1].toInt() and 0xFF) == 0x43 &&
            (data[3].toInt() and 0xFF) == 0x4C &&
            (data[4].toInt() and 0xFF) == 0x08 &&
            (data[6].toInt() and 0xFF) == 0x07
        ) {
            return true
        }
        if (data.size >= 8 &&
            (data[0].toInt() and 0xFF) == 0x43 &&
            (data[2].toInt() and 0xFF) == 0x4C &&
            (data[3].toInt() and 0xFF) == 0x08 &&
            (data[5].toInt() and 0xFF) == 0x07
        ) {
            return true
        }
        return false
    }

    /**
     * Calcula o tick de salto In-Place para um Fill-In acionado no meio do compasso:
     * Ex: Músico aperta Main B no Tempo 2 (tick 1920) do Main A -> salta direto para o Tempo 2
     * do último compasso de Fill In BB, toca o resto da virada no tempo exato e entra em Main B no Tempo 1!
     */
    private fun resolveEffectiveSection(style: com.example.domain.models.StyFile?, target: StyleSection): StyleSection {
        if (style == null) return target
        if (style.sections.containsKey(target)) return target
        if (target == StyleSection.Break && style.sections.containsKey(StyleSection.FillInBA)) {
            return StyleSection.FillInBA
        }
        if (target == StyleSection.FillInBA && style.sections.containsKey(StyleSection.Break)) {
            return StyleSection.Break
        }
        return target
    }

    private fun jumpToFillInInPlace(fillSection: StyleSection, style: com.example.domain.models.StyFile?) {
        val effectiveFill = resolveEffectiveSection(style, fillSection)
        val fillData = style?.sections?.get(effectiveFill)
        cutActiveTransposedNotes()
        state.currentSection.set(effectiveFill)
        if (state.isPlaying.get() && fillData != null) {
            val nowNs = System.nanoTime()
            applySectionSetupEvents(fillData, nowNs, isFillJump = true)
            val ticksPerBeat = ((ppq * 4) / state.timeSigDenominator.coerceAtLeast(1)).coerceAtLeast(1)
            val ticksPerMeasure = (state.timeSigNumerator.coerceAtLeast(1) * ticksPerBeat).coerceAtLeast(1)
            val fillTotalTicks = alignSectionLengthToBar(
                fillData.endTick - fillData.startTick,
                ticksPerMeasure,
                effectiveFill
            ).toInt()
            val jumpTick = com.example.domain.audio.NativeAudioBridge.computeFillInJumpTick(
                currentSectionTick = state.currentTick.get(),
                ticksPerMeasure = ticksPerMeasure,
                fillInTotalTicks = fillTotalTicks
            )
            state.currentTick.set(jumpTick)
        } else {
            state.resetTick()
            applySectionSetupEvents(fillData, System.nanoTime(), isFillJump = false)
        }
    }

    /**
     * Retrigger Rule (RTR) quando o músico troca o acorde na mão esquerda no meio do compasso:
     * - RTR = STOP (0) ou canal mutado pelo ChordMute/NoteMute do novo acorde: corta a nota imediatamente.
     * - RTR = PITCH_SHIFT / RETRIGGER (1..4): corta a nota antiga e dispara imediatamente a nota
     *   transposta para o novo acorde com velocity suavizada (85%), sem esperar o próximo compasso!
     */
    private class PendingRetriggerUpdate(
        val key: Int,
        val active: ActiveStyleNote,
        val shouldStop: Boolean,
        val shouldRetrigger: Boolean,
        val newDst: Int,
        val newMidiNote: Int,
        val newRule: CasmChannel?,
        val retriggerVel: Int
    )

    @Synchronized
    fun onChordChangedMidMeasure(newChord: Chord, newBassNote: Int, timestampNs: Long = System.nanoTime()) {
        lastEvaluatedChord = newChord
        lastEvaluatedBass = newBassNote

        if (activeStyleNotes.isEmpty()) {
            return
        }

        val retriggerEnabled = com.example.MidiState.leftHandBassWalkRetriggerEnabled
        var affectedMelodicMask = 0

        val updates = ArrayList<PendingRetriggerUpdate>(activeStyleNotes.size)
        for ((key, active) in activeStyleNotes) {
            val isDrum = active.srcChannel == 8 || active.srcChannel == 9 ||
                active.dstChannel == 8 || active.dstChannel == 9
            if (isDrum) continue

            if (active.dstChannel in 10..15) {
                affectedMelodicMask = affectedMelodicMask or (1 shl active.dstChannel)
            }

            val newRule = casmEngine.resolveActiveRule(
                srcChannel = active.srcChannel,
                sectionName = active.sectionName,
                currentChord = newChord
            )

            val isBassChannel = active.dstChannel == 10 ||
                newRule?.destChannel == 10 ||
                newRule?.isBassOn == true ||
                newRule?.ntt == com.example.domain.models.NTT.BASS

            if (newRule == null || (newRule.retriggerRule == RTR.STOP && !isBassChannel)) {
                updates.add(
                    PendingRetriggerUpdate(
                        key = key,
                        active = active,
                        shouldStop = true,
                        shouldRetrigger = false,
                        newDst = active.dstChannel,
                        newMidiNote = -1,
                        newRule = null,
                        retriggerVel = 0
                    )
                )
                continue
            }

            val newMidiNote = casmEngine.processNoteWithRule(
                originalNote = active.originalMidiNote,
                rule = newRule,
                currentChord = newChord,
                currentBassNote = newBassNote
            )

            if (newMidiNote !in 0..127) {
                updates.add(
                    PendingRetriggerUpdate(
                        key = key,
                        active = active,
                        shouldStop = true,
                        shouldRetrigger = false,
                        newDst = active.dstChannel,
                        newMidiNote = -1,
                        newRule = null,
                        retriggerVel = 0
                    )
                )
                continue
            }

            val newDst = newRule.destChannel.coerceIn(0, 15)
            if (newDst in 10..15) {
                affectedMelodicMask = affectedMelodicMask or (1 shl newDst)
            }

            // Mesmo com retrigger desativado, corta notas que mudaram de altura para nunca gerar sustain/choque harmônico
            if (!retriggerEnabled) {
                val clashes = (newMidiNote != active.soundingMidiNote) || (active.dstChannel != newDst)
                updates.add(
                    PendingRetriggerUpdate(
                        key = key,
                        active = active,
                        shouldStop = clashes,
                        shouldRetrigger = false,
                        newDst = newDst,
                        newMidiNote = newMidiNote,
                        newRule = newRule,
                        retriggerVel = 0
                    )
                )
                continue
            }

            val isKorgStyleRetrigger = com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.KORG_PA &&
                com.example.MidiState.korgMidMeasureRetriggerEnabled
            val isRolandSmoothHold = com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.ROLAND_G8 &&
                com.example.MidiState.rolandCloseVoicingEnabled &&
                newMidiNote == active.soundingMidiNote && active.dstChannel == newDst && newDst in 11..13
            val shouldRetriggerAlways = !isRolandSmoothHold && (isKorgStyleRetrigger ||
                newRule.retriggerRule == RTR.RETRIGGER ||
                newRule.retriggerRule == RTR.RETRIGGER_TO_ROOT)
            val needsRetrigger = !isRolandSmoothHold && (newMidiNote != active.baseTransposedNote || (newMidiNote != active.soundingMidiNote && shouldRetriggerAlways) || active.dstChannel != newDst || shouldRetriggerAlways)
            val retriggerVel = (active.velocity * 0.85f).toInt().coerceIn(1, 127)

            updates.add(
                PendingRetriggerUpdate(
                    key = key,
                    active = active,
                    shouldStop = false,
                    shouldRetrigger = needsRetrigger,
                    newDst = newDst,
                    newMidiNote = newMidiNote,
                    newRule = newRule,
                    retriggerVel = retriggerVel
                )
            )
        }

        // Garante pedal Sustain/Sostenuto = 0 nos canais melódicos de acompanhamento afetados antes de cortar notas antigas
        for (ch in 10..15) {
            if ((affectedMelodicMask and (1 shl ch)) != 0) {
                MidiDispatcher.sendControlChange(ch, 64, 0, timestampNs)
                MidiDispatcher.sendControlChange(ch, 66, 0, timestampNs)
            }
        }

        // Fase 1: Envia NoteOff para todas as notas antigas que vão parar ou mudar de pitch/retrigger,
        // sem alterar soundingMidiNote de entradas ainda não processadas!
        for (i in 0 until updates.size) {
            val u = updates[i]
            if (u.shouldStop) {
                if (u.active.soundingMidiNote in 0..127) {
                    MidiDispatcher.sendNoteOff(u.active.dstChannel, u.active.soundingMidiNote, 0, timestampNs)
                }
                activeStyleNotes.remove(u.key)
                if (u.key in 0 until 4096) {
                    lastSoundingPitchByKey[u.key] = -1
                    lastDstChannelByKey[u.key] = -1
                }
            } else if (u.shouldRetrigger) {
                if (u.active.soundingMidiNote in 0..127) {
                    MidiDispatcher.sendNoteOff(u.active.dstChannel, u.active.soundingMidiNote, 0, timestampNs)
                }
            }
        }

        // Fase 2: Deduplica (newDst, newMidiNote) e garante Baixo (CH 10) estritamente monofônico
        val occupiedPitches = HashSet<Int>(updates.size * 2)
        var bassSlotOccupied = false
        // Primeiro registra as notas que continuam soando sem retrigger
        for (i in 0 until updates.size) {
            val u = updates[i]
            if (!u.shouldStop && !u.shouldRetrigger) {
                val effectiveSounding = u.active.soundingMidiNote
                val pitchKey = (u.newDst shl 8) or (effectiveSounding and 0xFF)
                val isBassCh = u.newDst == 10
                if ((isBassCh && bassSlotOccupied) || !occupiedPitches.add(pitchKey)) {
                    if (isBassCh && bassSlotOccupied && !occupiedPitches.contains(pitchKey) && effectiveSounding in 0..127) {
                        MidiDispatcher.sendNoteOff(u.newDst, effectiveSounding, 0, timestampNs)
                    }
                    activeStyleNotes.remove(u.key)
                    if (u.key in 0 until 4096) {
                        lastSoundingPitchByKey[u.key] = effectiveSounding
                        lastDstChannelByKey[u.key] = u.newDst
                    }
                } else {
                    if (isBassCh) bassSlotOccupied = true
                    if (u.newRule != null) {
                        u.active.rule = u.newRule
                    }
                }
            }
        }
        // Agora processa as notas que vão disparar NoteOn (retrigger / pitch shift)
        for (i in 0 until updates.size) {
            val u = updates[i]
            if (!u.shouldStop && u.shouldRetrigger) {
                val pitchKey = (u.newDst shl 8) or (u.newMidiNote and 0xFF)
                val isBassCh = u.newDst == 10
                if ((isBassCh && bassSlotOccupied) || !occupiedPitches.add(pitchKey)) {
                    activeStyleNotes.remove(u.key)
                    if (u.key in 0 until 4096) {
                        lastSoundingPitchByKey[u.key] = u.newMidiNote
                        lastDstChannelByKey[u.key] = u.newDst
                    }
                } else {
                    if (isBassCh) bassSlotOccupied = true
                    MidiDispatcher.sendNoteOn(u.newDst, u.newMidiNote, u.retriggerVel, timestampNs)
                    u.active.dstChannel = u.newDst
                    u.active.soundingMidiNote = u.newMidiNote
                    u.active.baseTransposedNote = u.newMidiNote
                    if (u.newRule != null) {
                        u.active.rule = u.newRule
                    }
                    if (u.key in 0 until 4096) {
                        lastSoundingPitchByKey[u.key] = u.newMidiNote
                        lastDstChannelByKey[u.key] = u.newDst
                    }
                }
            }
        }

        // Fase 3: Garante zero notas órfãs penduradas no hardware/SF2 após troca de acorde
        for (ch in 10..15) {
            if ((affectedMelodicMask and (1 shl ch)) != 0) {
                com.example.MidiState.safetyManager.releaseOrphanedNotesOnChannel(
                    channel = ch,
                    keepNotes = { n -> occupiedPitches.contains((ch shl 8) or (n and 0xFF)) },
                    timestampNs = timestampNs
                )
            }
        }
    }

    /**
     * Garante que nunca existam duas entradas ativas em `activeStyleNotes` tocando simultaneamente
     * o mesmo `(dstChannel, soundingMidiNote)` (por exemplo, quando o Sub-Octave Bass da Korg ou um Acorde Menor
     * dobra duas notas originais diferentes para a mesma nota), memorizando o pitch transposto para o NoteOff!
     */
    @Synchronized
    private fun releaseDuplicateSoundingPitch(dstChannel: Int, soundingNote: Int, timestampNs: Long) {
        if (soundingNote !in 0..127) return
        val iter = activeStyleNotes.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val existingKey = entry.key
            val existing = entry.value
            // Baixo (CH 10 / MIDI CH 11) é estritamente monofônico: corta qualquer nota anterior antes da nova nota
            if (existing.dstChannel == dstChannel && (dstChannel == 10 || existing.soundingMidiNote == soundingNote)) {
                MidiDispatcher.sendNoteOff(existing.dstChannel, existing.soundingMidiNote, 0, timestampNs)
                if (existingKey in 0 until 4096) {
                    lastSoundingPitchByKey[existingKey] = existing.soundingMidiNote
                    lastDstChannelByKey[existingKey] = existing.dstChannel
                }
                iter.remove()
            }
        }
    }

    @Synchronized
    private fun handleStyleNoteOff(
        key: Int,
        srcChannel: Int,
        originalNote: Int,
        offVelocity: Int,
        sectionName: String,
        currentChord: Chord,
        targetTimeNs: Long
    ) {
        val active = activeStyleNotes.remove(key)
        if (active != null) {
            if (key in 0 until 4096) {
                lastSoundingPitchByKey[key] = -1
                lastDstChannelByKey[key] = -1
            }
            if (activeStyleNotes.values.none { it.dstChannel == active.dstChannel && it.soundingMidiNote == active.soundingMidiNote }) {
                MidiDispatcher.sendNoteOff(active.dstChannel, active.soundingMidiNote, offVelocity, targetTimeNs)
            }
            return
        }

        val rememberedPitch = if (key in 0 until 4096) lastSoundingPitchByKey[key] else -1
        val rememberedDst = if (key in 0 until 4096) lastDstChannelByKey[key] else -1
        if (key in 0 until 4096) {
            lastSoundingPitchByKey[key] = -1
            lastDstChannelByKey[key] = -1
        }
        if (rememberedPitch in 0..127 && rememberedDst in 0..15) {
            if (activeStyleNotes.values.none { it.dstChannel == rememberedDst && it.soundingMidiNote == rememberedPitch }) {
                MidiDispatcher.sendNoteOff(rememberedDst, rememberedPitch, offVelocity, targetTimeNs)
            }
            return
        }

        val fallbackRule = casmEngine.resolveActiveRule(srcChannel, sectionName, currentChord)
        val dstChannel = (fallbackRule?.destChannel ?: srcChannel).coerceIn(0, 15)
        val isDrumChannel = (srcChannel == 8 || srcChannel == 9 || dstChannel == 8 || dstChannel == 9)
        val fallbackTransposed = if (isDrumChannel) {
            com.example.domain.yamaha.YamahaDrumMap.resolveDrumNote(
                originalNote = originalNote,
                userOverrides = voiceManager?.drumNoteRemap
            )
        } else if (fallbackRule != null) {
            casmEngine.processNoteWithRule(
                originalNote = originalNote,
                rule = fallbackRule,
                currentChord = currentChord,
                currentBassNote = state.currentBassNote
            )
        } else {
            originalNote
        }
        if (fallbackTransposed in 0..127 &&
            activeStyleNotes.values.none { it.dstChannel == dstChannel && it.soundingMidiNote == fallbackTransposed }
        ) {
            MidiDispatcher.sendNoteOff(dstChannel, fallbackTransposed, offVelocity, targetTimeNs)
        }
    }

    @Volatile
    private var lastFadeUpdateNs: Long = 0L

    /**
     * Fade In / Fade Out Linear de 6 Segundos (OMB 10/11 Seção 2.2.5):
     * Multiplica todos os CC#11 (Expression) dos canais 9..16 (índices 8..15) por um fator linear
     * `fadeGain` (0.0f a 1.0f) ao longo de 6 segundos. No Fade Out, quando `fadeGain` chega a 0.0f,
     * para o clock automaticamente e restaura `fadeGain = 1.0f`.
     */
    fun triggerFadeInOrOut() {
        val nowNs = System.nanoTime()
        lastFadeUpdateNs = nowNs
        if (!state.isPlaying.get()) {
            com.example.MidiState.fadeGain = 0.02f
            com.example.MidiState.fadeDirection = 1 // Fade In (6s)
            start()
            for (ch in 8..15) {
                MidiDispatcher.sendControlChange(ch, 11, 3, nowNs)
            }
        } else {
            if (com.example.MidiState.fadeDirection < 0) {
                // Se já estava em Fade Out, inverte suavemente para Fade In
                com.example.MidiState.fadeDirection = 1
            } else {
                // Inicia Fade Out de 6 segundos até parar automaticamente
                com.example.MidiState.fadeDirection = -1
            }
        }
    }

    private fun updateFadeGainOnTick(targetTimeNs: Long) {
        val dir = com.example.MidiState.fadeDirection
        if (dir == 0) return
        val prevNs = if (lastFadeUpdateNs == 0L) targetTimeNs else lastFadeUpdateNs
        val elapsedNs = (targetTimeNs - prevNs).coerceAtLeast(0L)
        // Atualiza a cada ~55ms para suavidade máxima sem congestionar o barramento MIDI
        if (elapsedNs < 55_000_000L) return
        lastFadeUpdateNs = targetTimeNs

        val deltaGain = (elapsedNs.toDouble() / 6_000_000_000.0).toFloat()
        val nextGain = (com.example.MidiState.fadeGain + dir * deltaGain).coerceIn(0.0f, 1.0f)
        com.example.MidiState.fadeGain = nextGain

        val exprVal = (127.0f * nextGain).toInt().coerceIn(0, 127)
        for (ch in 8..15) {
            MidiDispatcher.sendControlChange(ch, 11, exprVal, targetTimeNs)
        }

        if (dir > 0 && nextGain >= 1.0f) {
            com.example.MidiState.fadeGain = 1.0f
            com.example.MidiState.fadeDirection = 0
            for (ch in 8..15) {
                MidiDispatcher.sendControlChange(ch, 11, 127, targetTimeNs)
            }
        } else if (dir < 0 && nextGain <= 0.0f) {
            stop()
        }
    }

    fun start() {
        if (!state.isPlaying.get()) {
            if (com.example.MidiRhythmState.isPlaying) {
                com.example.MidiRhythmState.isRecording = false
                com.example.MidiRhythmState.isPlaying = false
                com.example.MidiRhythmState.isPaused = false
                com.example.MidiRhythmState.syncPlaybackEngine()
            }
            com.example.MidiState.isMainArrangerPlaying = true
            state.resetTick()
            state.isPlaying.set(true)
            state.isPaused.set(false)
            if (com.example.MidiState.fadeDirection <= 0) {
                com.example.MidiState.fadeDirection = 0
                com.example.MidiState.fadeGain = 1.0f
            }
            lastFadeUpdateNs = System.nanoTime()
            lastEvaluatedChord = state.currentChord.get()
            lastEvaluatedBass = state.currentBassNote
            com.example.MidiState.soundFontSynth.resetDrumRoundRobin()
            val style = state.loadedStyle.get()
            val curSec = state.currentSection.get()
            resetSetupDedupCache()
            // Se existir SInt separado no estilo, aplica primeiro o SInt e depois a seção inicial
            style?.sections?.get(StyleSection.SInt)?.let { sint ->
                applySectionSetupEvents(sint, System.nanoTime())
            }
            applySectionSetupEvents(style?.sections?.get(curSec), System.nanoTime())
            sendOverrides()
            clock.start()
            for (i in 0..15) {
                MidiDispatcher.sendControlChange(i, 64, 0, 0L)
                MidiDispatcher.sendControlChange(i, 66, 0, 0L)
                MidiDispatcher.sendControlChange(i, 123, 0, 0L)
                MidiDispatcher.sendControlChange(i, 120, 0, 0L)
            }
            clearActiveStyleNotes()
        }
    }

    fun stop() {
        com.example.MidiState.isMainArrangerPlaying = false
        state.isPlaying.set(false)
        clock.stop()
        state.resetTick()
        com.example.MidiState.fadeDirection = 0
        com.example.MidiState.fadeGain = 1.0f
        if (pendingMetronomeNote != -1) {
            MidiDispatcher.sendNoteOff(com.example.domain.metronome.MetronomeConfig.channel, pendingMetronomeNote, 0, 0L)
            pendingMetronomeNote = -1
        }
        val nowNs = System.nanoTime()
        for (i in 0..15) {
            MidiDispatcher.sendControlChange(i, 64, 0, 0L)
            MidiDispatcher.sendControlChange(i, 66, 0, 0L)
            MidiDispatcher.sendControlChange(i, 123, 0, 0L)
            MidiDispatcher.sendControlChange(i, 120, 0, 0L)
            if (i in 8..15) {
                MidiDispatcher.sendControlChange(i, 11, 127, nowNs)
            }
        }
        clearActiveStyleNotes()
    }

    fun sendCommand(cmd: ArrangerCommand) {
        commandQueue.add(cmd)
        if (!state.isPlaying.get()) {
            processCommands()
        }
    }

    private fun sendOverrides() {
        val nowNs = System.nanoTime()
        voiceManager?.channelSoundFontRemap?.forEach { (channel, sfVoice) ->
            if (voiceManager?.isChannelSoundFont(channel) == true) {
                com.example.MidiState.soundFontSynth.setChannelVoice(channel, sfVoice)
            }
        }
        voiceManager?.channelRemap?.forEach { (channel, voice) ->
            if (!isChannelUsingSoundFont(channel)) {
                val isDrumCh = (channel == 8 || channel == 9)
                val kitSig = "${voice.msb}:${voice.lsb}:${voice.pc}"
                if (!isDrumCh || lastDrumKitSignature[channel] != kitSig) {
                    lastDrumKitSignature[channel] = kitSig
                    com.example.MidiRhythmState.sendXgPartModeForTrack(channel, isDrumCh)
                    MidiDispatcher.sendProgramChange(channel, voice.msb, voice.lsb, voice.pc)
                }
            }
        }
        voiceManager?.channelVolumes?.forEach { (channel, vol) ->
            MidiDispatcher.sendControlChange(channel, 7, vol, nowNs)
        }
        voiceManager?.channelPans?.forEach { (channel, pan) ->
            MidiDispatcher.sendControlChange(channel, 10, pan, nowNs)
        }
        voiceManager?.channelReverbs?.forEach { (channel, rev) ->
            MidiDispatcher.sendControlChange(channel, 91, rev, nowNs)
        }
        voiceManager?.channelChoruses?.forEach { (channel, cho) ->
            MidiDispatcher.sendControlChange(channel, 93, cho, nowNs)
        }
        // Always apply Drum Setup AFTER Program Changes so PSR-S750 never initializes/wipes tuning!
        applyLiveDrumParamsToChannel(8, nowNs)
        applyLiveDrumParamsToChannel(9, nowNs)
        com.example.domain.soundfont.synth.SoundFontSynthParamsManager.syncAllToNative()
    }

    @Synchronized
    private fun cutActiveTransposedNotes(timestampNs: Long = System.nanoTime()) {
        if (activeStyleNotes.isEmpty()) {
            lastSoundingPitchByKey.fill(-1)
            lastDstChannelByKey.fill(-1)
            hasCustomNoteOffs = false
            return
        }
        activeStyleNotes.values.forEach { active ->
            MidiDispatcher.sendNoteOff(active.dstChannel, active.soundingMidiNote, 0, timestampNs)
        }
        activeStyleNotes.clear()
        lastSoundingPitchByKey.fill(-1)
        lastDstChannelByKey.fill(-1)
        hasCustomNoteOffs = false
    }

    private fun resolveFallbackMain(style: com.example.domain.models.StyFile, preferred: StyleSection): StyleSection {
        if (style.sections.containsKey(preferred)) return preferred
        return listOf(StyleSection.MainA, StyleSection.MainB, StyleSection.MainC, StyleSection.MainD)
            .firstOrNull { style.sections.containsKey(it) }
            ?: style.sections.keys.firstOrNull { !it.name.startsWith("FillIn") && it != StyleSection.Break }
            ?: style.sections.keys.firstOrNull()
            ?: StyleSection.MainA
    }

    private fun processCommands() {
        while (true) {
            val cmd = commandQueue.poll() ?: break
            when (cmd) {
                is ArrangerCommand.ChangeSection -> {
                    val style = state.loadedStyle.get()
                    val target = cmd.section
                    val isTargetFill = target.name.startsWith("FillIn") || target == StyleSection.Break
                    val isTargetIntro = target.name.startsWith("Intro")
                    val isTargetEnding = target.name.startsWith("Ending")
                    val isTargetMain = target.name.startsWith("Main")

                    if (isTargetFill) {
                        val destMain = when (target) {
                            StyleSection.FillInAA -> StyleSection.MainA
                            StyleSection.FillInAB, StyleSection.FillInBB -> StyleSection.MainB
                            StyleSection.FillInCC -> StyleSection.MainC
                            StyleSection.FillInCD, StyleSection.FillInDD -> StyleSection.MainD
                            StyleSection.Break, StyleSection.FillInBA -> {
                                val cur = state.currentSection.get()
                                if (cur.name.startsWith("Main")) cur else lastActiveMainSection
                            }
                            else -> {
                                val cur = state.currentSection.get()
                                if (cur.name.startsWith("Main")) cur else lastActiveMainSection
                            }
                        }
                        if (style != null) {
                            state.targetMainAfterFill.set(resolveFallbackMain(style, destMain))
                        } else {
                            state.targetMainAfterFill.set(destMain)
                        }
                        state.nextSection.set(null)
                        jumpToFillInInPlace(target, style)
                    } else if (isTargetIntro || isTargetEnding) {
                        state.targetMainAfterFill.set(null)
                        state.nextSection.set(null)
                        cutActiveTransposedNotes()
                        state.currentSection.set(target)
                        state.resetTick()
                        applySectionSetupEvents(style?.sections?.get(target), System.nanoTime())
                    } else if (isTargetMain) {
                        lastActiveMainSection = target
                        val cur = state.currentSection.get()
                        if (state.isPlaying.get() && state.autoFillEnabled.get()) {
                            val fillForMain = when (target) {
                                StyleSection.MainA -> StyleSection.FillInAA
                                StyleSection.MainB -> StyleSection.FillInBB
                                StyleSection.MainC -> StyleSection.FillInCC
                                StyleSection.MainD -> StyleSection.FillInDD
                                else -> StyleSection.FillInAA
                            }
                            if (style != null && style.sections.containsKey(fillForMain)) {
                                state.targetMainAfterFill.set(resolveFallbackMain(style, target))
                                state.nextSection.set(null)
                                jumpToFillInInPlace(fillForMain, style)
                            } else {
                                state.targetMainAfterFill.set(null)
                                state.nextSection.set(null)
                                if (cur != target) {
                                    cutActiveTransposedNotes()
                                    state.currentSection.set(target)
                                    state.resetTick()
                                    applySectionSetupEvents(style?.sections?.get(target), System.nanoTime())
                                }
                            }
                        } else {
                            state.targetMainAfterFill.set(null)
                            state.nextSection.set(null)
                            cutActiveTransposedNotes()
                            state.currentSection.set(target)
                            state.resetTick()
                            applySectionSetupEvents(style?.sections?.get(target), System.nanoTime())
                        }
                    } else {
                        state.nextSection.set(target)
                    }
                    com.example.MidiState.soundFontSynth.resetDrumRoundRobin()
                }
                is ArrangerCommand.UpdateBpm -> {
                    state.bpm = cmd.bpm
                }
                is ArrangerCommand.ToggleLeftHold -> {
                    state.leftHoldEnabled.set(cmd.enabled)
                    com.example.MidiRhythmState.isLeftHoldEnabled = cmd.enabled
                    if (!cmd.enabled) {
                        chordDetector.clearLeftHold()
                        com.example.domain.midi.GlobalMidiRouter.releaseHeldLeftVoiceNotes()
                        if (com.example.MidiRhythmState.getActiveArrangerNotesSnapshot().isEmpty()) {
                            com.example.domain.midi.GlobalMidiRouter.resetLeftHandLatch()
                        }
                    }
                }
                is ArrangerCommand.LoadStyle -> {
                    if (state.isPlaying.get() && state.loadedStyle.get() != null) {
                        // Transição Quantizada no Fim do Compasso (jmseq.dll 0x1002D850 & 0x1000270E):
                        // Nunca interrompe o compasso no meio! Enfileira o novo .sty para entrar no tick 0 do próximo compasso.
                        pendingStyleSwitch = cmd.styFile
                    } else {
                        pendingStyleSwitch = null
                        applyLoadedStyleImmediate(cmd.styFile, System.nanoTime(), preserveMainSection = false)
                    }
                }
            }
        }
    }

    private fun applyLoadedStyleImmediate(
        styFile: com.example.domain.models.StyFile,
        nowNs: Long = System.nanoTime(),
        preserveMainSection: Boolean = false
    ) {
        if (com.example.MidiRhythmState.isPlaying) {
            com.example.MidiRhythmState.isRecording = false
            com.example.MidiRhythmState.isPlaying = false
            com.example.MidiRhythmState.isPaused = false
            com.example.MidiRhythmState.syncPlaybackEngine()
        }
        cutActiveTransposedNotes(nowNs)
        resetSetupDedupCache()
        isMegaVoiceChannel.fill(false)
        channelOriginalProgram.fill(-1)
        channelTempBassActive.fill(false)
        lastDrumKitSignature.fill(null)
        nrpnMsbByCh.fill(-1)
        nrpnLsbByCh.fill(-1)
        for (c in 0..15) {
            channelPendingMsb[c] = if (c == 8 || c == 9) 127 else 0
            channelPendingLsb[c] = 0
        }
        if (!com.example.MidiState.blockTempoLocked && !preserveMainSection && styFile.defaultBpm in 20.0..300.0) {
            state.bpm = styFile.defaultBpm.toFloat()
        }
        state.loadedStyle.set(styFile)
        ensureIndexedStyle(styFile)
        casmEngine.updateStyle(styFile.casm.sections)
        computeStyleLoudnessGains(styFile)

        // Aplica a Tabela Exata de Controller Defaults (jmseq.dll 0x1002D850) nos canais 9..16 sem GM Reset
        sendOmb11ControllerDefaults(nowNs)

        state.nextSection.set(null)
        state.targetMainAfterFill.set(null)
        val preferredMain = if (preserveMainSection) lastActiveMainSection else StyleSection.MainA
        val initialMain = resolveFallbackMain(styFile, preferredMain)
        lastActiveMainSection = initialMain
        state.currentSection.set(initialMain)
        state.resetTick()

        val firstSection = styFile.sections.values.minByOrNull { it.startTick }
        applySectionSetupEvents(firstSection, nowNs)
        val initialSectionData = styFile.sections[initialMain]
        if (initialSectionData != null && initialSectionData !== firstSection) {
            applySectionSetupEvents(initialSectionData, nowNs)
        }
        sendOverrides()
        com.example.MidiState.soundFontSynth.resetDrumRoundRobin()
    }

    private fun onTick(tick: Int, targetTimeNs: Long) {
        chordDetector.flushPendingChordIfReady(targetTimeNs)
        processCommands()
        val effectiveTick = manageLoopAndSections(tick, targetTimeNs)
        if (!state.isPlaying.get()) return

        updateFadeGainOnTick(targetTimeNs)
        if (!state.isPlaying.get()) return

        // Check if chord changed via GlobalMidiRouter or external state update and apply RTR immediately
        val currentChord = state.currentChord.get()
        val currentBass = state.currentBassNote
        if (lastEvaluatedChord != currentChord || lastEvaluatedBass != currentBass) {
            onChordChangedMidMeasure(currentChord, currentBass, targetTimeNs)
        }

        processStyleTracks(effectiveTick, targetTimeNs)
        processMetronome(effectiveTick, targetTimeNs)
    }

    @Synchronized
    private fun processStyleTracks(currentTick: Int, targetTimeNs: Long) {
        val style = state.loadedStyle.get() ?: return
        val currentSection = state.currentSection.get()
        val indexedSection = ensureIndexedStyle(style)[currentSection] ?: return

        val tickInLoop = currentTick.toLong()
        val currentChord = state.currentChord.get()
        val variationIdx = getSectionVariationIndex(currentSection)

        val ticksPerBeat = ((ppq * 4) / state.timeSigDenominator.coerceAtLeast(1)).coerceAtLeast(1)
        val barTicks = (state.timeSigNumerator.coerceAtLeast(1) * ticksPerBeat).coerceAtLeast(1)

        // Nunca troca o Program Change GM do baixo (32..39) no meio da música: mantém 100% o timbre do estilo/SoundFont!
        if (currentTick % barTicks == 0) {
            for (ch in 0..15) {
                channelTempBassActive[ch] = false
            }
        }

        // Processa NoteOffs antecipados ou postergados pelo NoteLength Variety (somente quando ativos!)
        if (hasCustomNoteOffs && activeStyleNotes.isNotEmpty()) {
            var remainingCustom = false
            val customOffIterator = activeStyleNotes.entries.iterator()
            while (customOffIterator.hasNext()) {
                val entry = customOffIterator.next()
                val active = entry.value
                if (active.customNoteOffTick >= 0L) {
                    if (active.customNoteOffTick <= tickInLoop) {
                        MidiDispatcher.sendNoteOff(active.dstChannel, active.soundingMidiNote, 0, targetTimeNs)
                        if (entry.key in 0 until 4096) {
                            lastSoundingPitchByKey[entry.key] = -1
                            lastDstChannelByKey[entry.key] = -1
                        }
                        customOffIterator.remove()
                    } else {
                        remainingCustom = true
                    }
                }
            }
            hasCustomNoteOffs = remainingCustom
        }

        // Barloop (jmseq.dll 0x068B80): Se ativo, silencia imediatamente canais harmônicos (Ch 12..16 / idx 11..15)
        val isBarloop = com.example.MidiState.barloopActive
        if (isBarloop && activeStyleNotes.isNotEmpty()) {
            val harmIterator = activeStyleNotes.entries.iterator()
            while (harmIterator.hasNext()) {
                val entry = harmIterator.next()
                val active = entry.value
                if (active.dstChannel in 11..15) {
                    MidiDispatcher.sendNoteOff(active.dstChannel, active.soundingMidiNote, 0, targetTimeNs)
                    if (entry.key in 0 until 4096) {
                        lastSoundingPitchByKey[entry.key] = -1
                        lastDstChannelByKey[entry.key] = -1
                    }
                    harmIterator.remove()
                }
            }
        }

        val sectionName = indexedSection.name
        val tracksArr = indexedSection.tracks
        for (tIdx in tracksArr.indices) {
            val track = tracksArr[tIdx]
            val eventsNow = track.getEventsAt(tickInLoop) ?: continue

            for (eIdx in eventsNow.indices) {
                val event = eventsNow[eIdx]
                when (event) {
                    is MidiEvent.NoteOn -> {
                        val key = packNoteKey(event.channel, event.note)
                        if (event.velocity > 0) {
                            // 1. Resolver a regra ativa no Ctab para o canal de origem e o acorde atual (NoteMute / ChordMute)
                            val rule = casmEngine.resolveActiveRule(
                                srcChannel = event.channel,
                                sectionName = sectionName,
                                currentChord = currentChord
                            )
                            if (rule == null) {
                                // Sub-track mutada para este acorde (ex: sub-track Menor enquanto toca Maior)
                                continue
                            }

                            val dstChannel = rule.destChannel.coerceIn(0, 15)
                            // Barloop (0x068B80): Toca APENAS Bateria e Baixo (Ch 9, 10, 11 / idx 8, 9, 10)
                            if (isBarloop && dstChannel in 11..15) continue

                            val isChannelEnabled = com.example.domain.models.VoiceEngine.channels.getOrNull(dstChannel)?.isEnabled != false
                            if (!isChannelEnabled) continue

                            val isDrumChannel = dstChannel == 9 || dstChannel == 8 ||
                                com.example.MidiState.soundFontSynth.isChannelDrum(dstChannel)

                            // TweakerConvert Out-of-Range Mode 1 & Filtro Anti-Apito (jmseq.dll 0x1005CAA0..0x1005D550):
                            val effectiveRuleForNote = rule.resolveForNote(event.note)
                            val isMegaOrGuitar = !isDrumChannel && (isMegaVoiceChannel[dstChannel] || effectiveRuleForNote.ntr == com.example.domain.models.NTR.GUITAR)
                            if (isMegaOrGuitar) {
                                val lowLim = minOf(effectiveRuleForNote.noteLowLimit, effectiveRuleForNote.noteHighLimit)
                                val highLim = maxOf(effectiveRuleForNote.noteLowLimit, effectiveRuleForNote.noteHighLimit).let { if (it >= 84) 84 else it }
                                if ((dstChannel in 11..15 && event.note < 36) || event.note < lowLim || event.note > highLim) {
                                    continue
                                }
                                if (isMegaVoiceChannel[dstChannel] && event.velocity > 110) {
                                    val matchingOffTick = track.findNextNoteOffTick(tickInLoop, event.channel, event.note)
                                    val durTicks = if (matchingOffTick >= 0L) (matchingOffTick - tickInLoop) else 240L
                                    if (durTicks < 120L) {
                                        continue
                                    }
                                }
                            } else if (!isDrumChannel && com.example.MidiState.antiWhistleFilterEnabled) {
                                // Filtro Anti-Apito para Trilhas Tyros/MegaVoice em Sintetizador GM:
                                // Bloqueia notas originais de articulação/fret noise acima de C6 (84) em canais de baixo/violão
                                if ((dstChannel == 10 || dstChannel == 11 || dstChannel == 12) && event.note > 84 && effectiveRuleForNote.noteHighLimit <= 84) {
                                    continue
                                }
                            }

                            // Se já havia uma nota soando para este (srcChannel, originalNote), encerra antes de re-disparar
                            activeStyleNotes.remove(key)?.let { prev ->
                                MidiDispatcher.sendNoteOff(prev.dstChannel, prev.soundingMidiNote, 0, targetTimeNs)
                                if (key in 0 until 4096) {
                                    lastSoundingPitchByKey[key] = -1
                                    lastDstChannelByKey[key] = -1
                                }
                            }

                            var transposedNote = casmEngine.processNoteWithRule(
                                originalNote = event.note,
                                rule = rule,
                                currentChord = currentChord,
                                currentBassNote = state.currentBassNote
                            )
                            if (transposedNote < 0) continue

                            val isInStylemaker = com.example.MidiState.currentTab == "creator" || com.example.MidiRhythmState.isRecording

                            val isHumanizerActive = !isInStylemaker && com.example.MidiState.humanizer5AxisEnabled

                            val baseTransposedBeforeHumanizer = transposedNote
                            if (isDrumChannel) {
                                transposedNote = com.example.domain.yamaha.YamahaDrumMap.resolveDrumNote(
                                    originalNote = event.note,
                                    userOverrides = voiceManager?.drumNoteRemap
                                )
                                if (transposedNote < 0) continue
                            } else if (dstChannel == 10 && isHumanizerActive) {
                                // Humanizer Eixo 1 (Disponível nos 4 Motores): Bass Variety Melódico (0..10):
                                // Mantém o Tempo 1 (Downbeat) firme na Tônica (effRoot), e nos tempos fracos
                                // (ou última colcheia do compasso) alterna musicalmente entre Quinta Justa (5ª),
                                // Oitava (8ª), Terça do acorde (3ª) ou nota de aproximação diatônica dentro de noteLowLimit..noteHighLimit.
                                val bassVar = com.example.MidiState.humanizeBassVariety.coerceIn(0, 10)
                                val tickInBar = (tickInLoop % barTicks).toInt()
                                val isDownbeat1 = tickInBar < (ticksPerBeat / 2)
                                if (!isDownbeat1 && bassVar > 0 && humanizeRandom.nextInt(100) < (bassVar * 4)) {
                                    val lowLim = minOf(effectiveRuleForNote.noteLowLimit, effectiveRuleForNote.noteHighLimit).coerceIn(24, 127)
                                    val highLim = maxOf(effectiveRuleForNote.noteLowLimit, effectiveRuleForNote.noteHighLimit).coerceIn(lowLim, 127)
                                    val isMinorChord = currentChord.type.name.contains("Minor", ignoreCase = true) ||
                                        currentChord.type == com.example.domain.models.ChordType.Diminished ||
                                        currentChord.type == com.example.domain.models.ChordType.Diminished7
                                    val thirdInterval = if (isMinorChord) 3 else 4
                                    val fifthInterval = when (currentChord.type) {
                                        com.example.domain.models.ChordType.Diminished,
                                        com.example.domain.models.ChordType.Diminished7,
                                        com.example.domain.models.ChordType.Minor7b5,
                                        com.example.domain.models.ChordType.Dom7b5 -> 6
                                        com.example.domain.models.ChordType.Augmented,
                                        com.example.domain.models.ChordType.Dom7Aug,
                                        com.example.domain.models.ChordType.Major7Aug -> 8
                                        else -> 7
                                    }
                                    val isLastBeat = tickInBar >= (barTicks - ticksPerBeat)
                                    val shiftSemis = when (humanizeRandom.nextInt(if (isLastBeat) 5 else 4)) {
                                        0 -> fifthInterval        // Quinta acima (+7)
                                        1 -> fifthInterval - 12   // Quinta abaixo (-5)
                                        2 -> 12                   // Oitava acima (+12)
                                        3 -> thirdInterval        // Terça do acorde (+3/+4)
                                        else -> -2                // Nota de aproximação diatônica (7ª menor / 1 tom abaixo da tônica)
                                    }
                                    var candidate = transposedNote + shiftSemis
                                    if (candidate > highLim && candidate - 12 >= lowLim) candidate -= 12
                                    if (candidate < lowLim && candidate + 12 <= highLim) candidate += 12
                                    if (candidate in lowLim..highLim) {
                                        transposedNote = candidate
                                    }
                                }
                            } else if (dstChannel in 11..15 && isHumanizerActive) {
                                // Humanizer Eixo 2 (Disponível nos 4 Motores): Pitch Variety (0..10) (jmseq.dll 0x068FF8):
                                // Nunca desafina em cents! Sorteia uma pequena porcentagem de notas melódicas (Ch 12..16)
                                // para transpor exatamente +12 ou -12 semitons respeitando noteLowLimit..noteHighLimit.
                                val pitchVar = com.example.MidiState.humanizePitchVariety.coerceIn(0, 10)
                                if (pitchVar > 0 && humanizeRandom.nextInt(100) < pitchVar * 2) {
                                    val lowLim = minOf(effectiveRuleForNote.noteLowLimit, effectiveRuleForNote.noteHighLimit).coerceIn(0, 127)
                                    val highLim = maxOf(effectiveRuleForNote.noteLowLimit, effectiveRuleForNote.noteHighLimit).coerceIn(lowLim, 127)
                                    val dir = if (humanizeRandom.nextBoolean()) 12 else -12
                                    val cand1 = transposedNote + dir
                                    val cand2 = transposedNote - dir
                                    if (cand1 in lowLim..highLim) {
                                        transposedNote = cand1
                                    } else if (cand2 in lowLim..highLim) {
                                        transposedNote = cand2
                                    }
                                }
                            }

                            // Escala de Velocity Sem Clipping (jmseq.dll TweakerConvert 0x1005CF45..0x1005CF81)
                            val rawVel = if (!isDrumChannel && isMegaVoiceChannel[dstChannel]) {
                                scaleVelocityOmb11(event.velocity, -20).coerceIn(36, 95)
                            } else {
                                event.velocity.coerceIn(1, 127)
                            }
                            var finalVelocity = if (com.example.MidiState.styleLoudnessNormalization && !isInStylemaker) {
                                val varAdjust = when (variationIdx.coerceIn(0, 3)) {
                                    0 -> -8
                                    1 -> 0
                                    2 -> +8
                                    else -> +15
                                }
                                scaleVelocityOmb11(rawVel, varAdjust)
                            } else {
                                rawVel
                            }

                            // Humanizer Eixo 3 (Disponível nos 4 Motores): Velocity Variety (0..10) + Bass Variety velocity
                            val velVar = if (!isHumanizerActive) 0 else com.example.MidiState.humanizeVelocityVariety.coerceIn(0, 10)
                            val effectiveVelVar = if (!isHumanizerActive) {
                                0
                            } else if (dstChannel == 10) {
                                maxOf(velVar, com.example.MidiState.humanizeBassVariety.coerceIn(0, 10))
                            } else {
                                velVar
                            }
                            if (effectiveVelVar > 0) {
                                val maxDelta = effectiveVelVar * 2
                                val velDelta = humanizeRandom.nextInt(maxDelta * 2 + 1) - maxDelta
                                finalVelocity = scaleVelocityOmb11(finalVelocity, velDelta)
                            }

                            // Humanizer Eixo 4 (NoteStart Variety) & Eixo 5 (NoteLength Variety - Disponíveis nos 4 Motores)
                            val startVar = if (!isHumanizerActive) 0 else com.example.MidiState.humanizeNoteStartVariety.coerceIn(0, 10)
                            val lenVar = if (!isHumanizerActive) 0 else com.example.MidiState.humanizeNoteLengthVariety.coerceIn(0, 10)
                            var noteOnTimestampNs = targetTimeNs
                            var customNoteOffTick = -1L

                            if ((startVar > 0 || lenVar > 0) && !isDrumChannel) {
                                val matchingOffTick = track.findNextNoteOffTick(tickInLoop, event.channel, event.note)
                                val naturalOffTick = if (matchingOffTick >= 0L) matchingOffTick else (tickInLoop + (ticksPerBeat / 2))
                                val noteDurationTicks = (naturalOffTick - tickInLoop).toInt()

                                if (startVar > 0 && noteDurationTicks > 20) {
                                    val maxDelayNs = startVar * 1_600_000L
                                    noteOnTimestampNs = targetTimeNs + (humanizeRandom.nextInt(maxDelayNs.toInt().coerceAtLeast(1))).toLong()
                                }

                                if (lenVar > 0) {
                                    val minDur = barTicks shr 3
                                    val maxDur = (barTicks * 7) shr 3
                                    if (noteDurationTicks > minDur && noteDurationTicks < maxDur) {
                                        val deltaTicks = humanizeRandom.nextInt(10) * ((lenVar * barTicks) / 800)
                                        if (deltaTicks > 0) {
                                            val secData = style.sections[currentSection]
                                            val secLen = ((secData?.endTick ?: 0L) - (secData?.startTick ?: 0L)).coerceAtLeast(barTicks.toLong())
                                            val rawCandidateOff = naturalOffTick - deltaTicks
                                            val candidateOff = rawCandidateOff.coerceAtMost(secLen - 2L)
                                            if (candidateOff > tickInLoop + 10L && candidateOff < naturalOffTick) {
                                                customNoteOffTick = candidateOff
                                                hasCustomNoteOffs = true
                                            }
                                        }
                                    }
                                }
                            }

                            releaseDuplicateSoundingPitch(dstChannel, transposedNote, noteOnTimestampNs)
                            MidiDispatcher.sendNoteOn(dstChannel, transposedNote, finalVelocity, noteOnTimestampNs)
                            if (key in 0 until 4096) {
                                lastSoundingPitchByKey[key] = transposedNote
                                lastDstChannelByKey[key] = dstChannel
                            }
                            activeStyleNotes[key] = ActiveStyleNote(
                                srcChannel = event.channel,
                                dstChannel = dstChannel,
                                sectionName = sectionName,
                                originalMidiNote = event.note,
                                soundingMidiNote = transposedNote,
                                velocity = finalVelocity,
                                rule = rule,
                                customNoteOffTick = customNoteOffTick,
                                baseTransposedNote = if (isDrumChannel) transposedNote else baseTransposedBeforeHumanizer
                            )
                        } else {
                            handleStyleNoteOff(key, event.channel, event.note, 0, sectionName, currentChord, targetTimeNs)
                        }
                    }
                    is MidiEvent.NoteOff -> {
                        val key = packNoteKey(event.channel, event.note)
                        handleStyleNoteOff(key, event.channel, event.note, event.velocity, sectionName, currentChord, targetTimeNs)
                    }
                    is MidiEvent.ControlChange -> {
                        // A configuração estática de tick 0 (Bank/PC/Volume/Pan/Reverb/Chorus/DSP/NRPN de bateria)
                        // JÁ foi aplicada uma única vez em applySectionSetupEvents() ao carregar ou trocar de seção.
                        // Pular esses CCs no loop wrap (tickInLoop == 0L) elimina 100% da travada de fim de loop
                        // (ex: a cada 8 compassos) tanto em .sty já salvos quanto em .sty baixados da internet!
                        if (tickInLoop == 0L && isStaticLoopSetupCc(event.controller)) {
                            continue
                        }
                        val rule = casmEngine.resolveActiveRule(event.channel, sectionName, currentChord)
                            ?: continue
                        val dstChannel = rule.destChannel.coerceIn(0, 15)
                        val isSfOverride = isChannelUsingSoundFont(dstChannel)
                        val override = voiceManager?.channelRemap?.get(dstChannel)
                        if (event.controller == 0) {
                            isMegaVoiceChannel[dstChannel] = (event.value == 8)
                            channelPendingMsb[dstChannel] = if (event.value == 8) 0 else event.value.coerceIn(0, 127)
                        } else if (event.controller == 32) {
                            channelPendingLsb[dstChannel] = event.value.coerceIn(0, 127)
                        }
                        trackDrumNrpnForNative(dstChannel, event.controller, event.value)
                        if (event.controller == 64 || event.controller == 66) {
                            sendControlChangeDedup(dstChannel, event.controller, 0, targetTimeNs)
                        } else if ((isSfOverride || override != null) && (event.controller == 0 || event.controller == 32)) {
                            // Ignora Bank Select do style quando o usuário definiu timbre ou SoundFont
                        } else if (event.controller == 0 && event.value == 8) {
                            sendControlChangeDedup(dstChannel, 0, 0, targetTimeNs)
                        } else if (event.controller == 7) {
                            styleChannelBaseCC7[dstChannel] = event.value.coerceIn(1, 127)
                            val scaledDefault = if (dstChannel in 8..15) {
                                (event.value * styleChannelLoudnessGain[dstChannel]).toInt().coerceIn(1, 127)
                            } else {
                                event.value
                            }
                            val userVol = voiceManager?.channelVolumes?.get(dstChannel) ?: scaledDefault
                            sendControlChangeDedup(dstChannel, 7, userVol, targetTimeNs)
                        } else if (event.controller == 91) {
                            val isDrumCh = (dstChannel == 8 || dstChannel == 9)
                            val rev = voiceManager?.channelReverbs?.get(dstChannel)
                                ?: if (isDrumCh && !isSfOverride) event.value.coerceAtMost(12) else event.value
                            sendControlChangeDedup(dstChannel, 91, rev, targetTimeNs)
                        } else if (event.controller == 93) {
                            val cho = voiceManager?.channelChoruses?.get(dstChannel) ?: event.value
                            sendControlChangeDedup(dstChannel, 93, cho, targetTimeNs)
                        } else if (event.controller == 72 && dstChannel in 8..15) {
                            sendControlChangeDedup(dstChannel, 72, event.value.coerceAtMost(64), targetTimeNs)
                        } else {
                            MidiDispatcher.sendControlChange(dstChannel, event.controller, event.value, targetTimeNs)
                        }
                    }
                    is MidiEvent.ProgramChange -> {
                        if (tickInLoop == 0L) {
                            continue
                        }
                        val rule = casmEngine.resolveActiveRule(event.channel, sectionName, currentChord)
                            ?: continue
                        val dstChannel = rule.destChannel.coerceIn(0, 15)
                        val isSfOverride = isChannelUsingSoundFont(dstChannel)
                        val override = voiceManager?.channelRemap?.get(dstChannel)
                        val effMsb = override?.msb ?: channelPendingMsb[dstChannel]
                        val effLsb = override?.lsb ?: channelPendingLsb[dstChannel]
                        val effPc = override?.pc ?: event.program
                        channelOriginalProgram[dstChannel] = effPc
                        channelTempBassActive[dstChannel] = false
                        if (isSfOverride) {
                            val currentAssigned = com.example.MidiState.soundFontSynth.getChannelVoice(dstChannel)
                            val sf = resolveChannelSoundFont(dstChannel)
                            if (sf != null && currentAssigned?.id != sf.id) {
                                com.example.MidiState.soundFontSynth.setChannelVoice(dstChannel, sf)
                            }
                        } else {
                            val isDrumCh = (dstChannel == 8 || dstChannel == 9)
                            val kitSig = "$effMsb:$effLsb:$effPc"
                            if (lastDrumKitSignature[dstChannel] != kitSig) {
                                lastDrumKitSignature[dstChannel] = kitSig
                                com.example.MidiRhythmState.sendXgPartModeForTrack(dstChannel, isDrumCh)
                                MidiDispatcher.sendProgramChange(dstChannel, effMsb, effLsb, effPc)
                                if (isDrumCh) {
                                    applyLiveDrumParamsToChannel(dstChannel, targetTimeNs)
                                }
                            }
                        }
                    }
                    is MidiEvent.PitchBend -> {
                        val rule = casmEngine.resolveActiveRule(event.channel, sectionName, currentChord)
                            ?: continue
                        val dstChannel = rule.destChannel.coerceIn(0, 15)
                        val isDrum = dstChannel == 8 || dstChannel == 9 ||
                            com.example.MidiState.soundFontSynth.isChannelDrum(dstChannel)
                        if (!isDrum) {
                            MidiDispatcher.sendPitchBend(dstChannel, event.value and 0x7F, (event.value shr 7) and 0x7F, targetTimeNs)
                        }
                    }
                    is MidiEvent.SysEx -> {
                        if (tickInLoop == 0L) {
                            continue
                        }
                        if (!isSystemResetSysEx(event.data) && !isXgPartModeSysEx(event.data)) {
                            MidiDispatcher.sendSysEx(event.data)
                        }
                    }
                    is MidiEvent.Meta -> {
                        if (event.type == 0x58 && event.data.size >= 2) {
                            val nn = (event.data[0].toInt() and 0xFF).coerceIn(1, 16)
                            val dd = (1 shl (event.data[1].toInt() and 0xFF).coerceIn(0, 4)).coerceIn(1, 16)
                            state.timeSigNumerator = nn
                            state.timeSigDenominator = dd
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    @Synchronized
    private fun manageLoopAndSections(tick: Int, targetTimeNs: Long = System.nanoTime()): Int {
        val style = state.loadedStyle.get() ?: return tick

        var currentSection = resolveEffectiveSection(style, state.currentSection.get())
        if (style.sections[currentSection] == null) {
            val fallback = resolveFallbackMain(style, StyleSection.MainA)
            state.currentSection.set(fallback)
            currentSection = fallback
        }

        val sectionData = style.sections[currentSection] ?: return tick

        val rawSectionLengthTicks = sectionData.endTick - sectionData.startTick
        if (rawSectionLengthTicks <= 0L) return tick

        val ticksPerBeat = ((ppq * 4) / state.timeSigDenominator.coerceAtLeast(1)).coerceAtLeast(1)
        val barTicks = (state.timeSigNumerator.coerceAtLeast(1) * ticksPerBeat).coerceAtLeast(1)
        val sectionLengthTicks = alignSectionLengthToBar(rawSectionLengthTicks, barTicks, currentSection)

        // Troca de Estilo Quantizada no Fim do Compasso sem Engasgos (jmseq.dll 0x1002D850 & 0x1000270E):
        // Assim que o ponteiro atinge exatamente o início do próximo compasso (tick % barTicks == 0),
        // efetua a transição limpa para o novo .sty!
        if (tick > 0 && tick % barTicks == 0) {
            val queuedStyle = pendingStyleSwitch
            if (queuedStyle != null) {
                pendingStyleSwitch = null
                applyLoadedStyleImmediate(queuedStyle, targetTimeNs, preserveMainSection = true)
                state.currentTick.set(1)
                return 0
            }
        }

        // Barloop (jmseq.dll 0x068B80): congela o compasso atual em loop contínuo (apenas Bateria e Baixo)
        if (com.example.MidiState.barloopActive) {
            val barIdx = ((tick % sectionLengthTicks).toInt() / barTicks)
            val barStart = (barIdx * barTicks).coerceAtMost((sectionLengthTicks - barTicks).toInt().coerceAtLeast(0))
            if (tick > 0 && tick % barTicks == 0) {
                cutActiveTransposedNotes()
                state.currentTick.set(barStart + 1)
                return barStart
            }
            return (barStart + (tick % barTicks)).coerceIn(0, (sectionLengthTicks - 1).toInt())
        }

        if (tick > 0 && tick % sectionLengthTicks == 0L) {
            val isPostEnding = currentSection == StyleSection.PostEnding
            val isEnding = currentSection == StyleSection.EndingA ||
                currentSection == StyleSection.EndingB ||
                currentSection == StyleSection.EndingC ||
                currentSection == StyleSection.EndingD
            val isFill = currentSection.name.startsWith("FillIn") || currentSection == StyleSection.Break
            val isPreIntro = currentSection == StyleSection.PreIntro
            val isIntro = currentSection.name.startsWith("Intro")

            if (isPostEnding || (isEnding && !style.sections.containsKey(StyleSection.PostEnding))) {
                // Confirm Restart (Proteção Pós-Ending para Full Keyboard / Guitar Mode):
                // Quando um Ending/PostEnding termina e para o ritmo, bloqueia o reinício automático por detecção de acordes
                // até que o músico aperte Start/Sync Start ou toque um acorde isolado na zona esquerda!
                val fMode = com.example.MidiState.chordFingeringMode
                if (fMode == com.example.domain.models.ChordFingeringMode.FULL_KEYBOARD ||
                    fMode == com.example.domain.models.ChordFingeringMode.GUITAR_MODE
                ) {
                    com.example.MidiState.confirmRestartProtected = true
                    com.example.MidiState.syncStartArmed = false
                }
                stop()
                return 0
            } else if (isEnding && style.sections.containsKey(StyleSection.PostEnding)) {
                // Transição OMB 11.0 Ending -> Post Ending -> Auto-Stop
                state.currentSection.set(StyleSection.PostEnding)
                applySectionSetupEvents(style.sections[StyleSection.PostEnding], targetTimeNs)
                cutActiveTransposedNotes()
                state.currentTick.set(1)
                return 0
            }

            // Fill-In Hold-to-Repeat (jmseq.dll 0x068C18):
            // Enquanto o músico mantiver o botão de Fill/Break pressionado (ou Hold Fill ativo),
            // repete continuamente o compasso de virada sem avançar para o Main!
            if (isFill && com.example.MidiState.fillHoldToRepeatActive) {
                cutActiveTransposedNotes()
                state.currentTick.set(1)
                return 0
            }

            var next = state.targetMainAfterFill.getAndSet(null) ?: state.nextSection.getAndSet(null)

            if (next == null && isPreIntro) {
                // Transição OMB 11.0 Pre Intro -> Intro (ou Main se não houver Intro)
                next = listOf(StyleSection.IntroA, StyleSection.IntroB, StyleSection.IntroC, StyleSection.IntroD)
                    .firstOrNull { style.sections.containsKey(it) }
                    ?: resolveFallbackMain(style, lastActiveMainSection)
            }

            if (next == null && isFill) {
                val desiredMain = when (currentSection) {
                    StyleSection.FillInAA -> StyleSection.MainA
                    StyleSection.FillInAB -> StyleSection.MainB
                    StyleSection.FillInBB -> StyleSection.MainB
                    StyleSection.FillInCC -> StyleSection.MainC
                    StyleSection.FillInCD -> StyleSection.MainD
                    StyleSection.FillInDD -> StyleSection.MainD
                    StyleSection.Break, StyleSection.FillInBA -> lastActiveMainSection
                    else -> lastActiveMainSection
                }
                next = resolveFallbackMain(style, desiredMain)
            }

            if (next == null && isIntro) {
                val desiredMain = when (currentSection) {
                    StyleSection.IntroA -> StyleSection.MainA
                    StyleSection.IntroB -> StyleSection.MainB
                    StyleSection.IntroC -> StyleSection.MainC
                    StyleSection.IntroD -> StyleSection.MainD
                    else -> StyleSection.MainA
                }
                next = resolveFallbackMain(style, desiredMain)
            }

            if (next != null) {
                val resolvedNext = if (style.sections[next] != null) next else resolveFallbackMain(style, next)
                if (resolvedNext.name.startsWith("Main")) {
                    lastActiveMainSection = resolvedNext
                }
                state.currentSection.set(resolvedNext)
                applySectionSetupEvents(style.sections[resolvedNext], targetTimeNs)
                com.example.MidiState.soundFontSynth.resetDrumRoundRobin()
            }

            casmEngine.onNewVariationLoopCycle()
            cutActiveTransposedNotes(targetTimeNs)
            state.currentTick.set(1)
            return 0
        }
        return (tick % sectionLengthTicks).toInt()
    }

    private var pendingMetronomeOffTick = -1
    private var pendingMetronomeNote = -1

    private fun processMetronome(tick: Int, targetTimeNs: Long) {
        val isMetronomeActive = state.metronomeEnabled.get() || com.example.domain.metronome.MetronomeConfig.enabled

        if (pendingMetronomeNote != -1 && tick >= pendingMetronomeOffTick) {
            MidiDispatcher.sendNoteOff(com.example.domain.metronome.MetronomeConfig.channel, pendingMetronomeNote, 0, targetTimeNs)
            pendingMetronomeNote = -1
        }

        if (!isMetronomeActive) return

        val ticksPerBeat = (ppq * 4) / state.timeSigDenominator
        if (tick % ticksPerBeat == 0) {
            val isFirstBeat = (tick % (state.timeSigNumerator * ticksPerBeat)) == 0
            val note = if (isFirstBeat) com.example.domain.metronome.MetronomeConfig.downbeatNote else com.example.domain.metronome.MetronomeConfig.upbeatNote
            val vel = if (isFirstBeat) com.example.domain.metronome.MetronomeConfig.accentVelocity else com.example.domain.metronome.MetronomeConfig.normalVelocity
            val ch = com.example.domain.metronome.MetronomeConfig.channel

            MidiDispatcher.sendControlChange(ch, 7, com.example.domain.metronome.MetronomeConfig.volume, targetTimeNs)
            MidiDispatcher.sendControlChange(ch, 11, 127, targetTimeNs)
            MidiDispatcher.sendNoteOn(ch, note, vel, targetTimeNs)

            pendingMetronomeNote = note
            pendingMetronomeOffTick = tick + (ticksPerBeat / 4).coerceAtLeast(1)
        }
    }

    /**
     * Fórmula Exata de Escala de Velocity Sem Clipping (`jmseq.dll` TweakerConvert `0x1005CF45..0x1005CF81`):
     * Para `velAdjust` em `-100..+100` (`factor = velAdjust + 100` em `0..200`), aplica compressão suave
     * em direção a 127 quando `factor >= 100` para nunca estourar nem achatar a dinâmica!
     */
    private fun scaleVelocityOmb11(vel: Int, velAdjust: Int): Int {
        val factor = (velAdjust + 100).coerceIn(0, 200)
        val newVel = if (factor < 100) {
            (vel * factor) / 100
        } else {
            vel + ((127 - vel) * (factor - 100)) / 100
        }
        return newVel.coerceIn(1, 127)
    }
}

sealed class ArrangerCommand {
    data class ChangeSection(val section: StyleSection) : ArrangerCommand()
    data class UpdateBpm(val bpm: Float) : ArrangerCommand()
    data class ToggleLeftHold(val enabled: Boolean) : ArrangerCommand()
    data class LoadStyle(val styFile: com.example.domain.models.StyFile) : ArrangerCommand()
}
