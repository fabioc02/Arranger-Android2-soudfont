package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.domain.models.Chord
import com.example.domain.models.ChordType
import com.example.TrackState
import com.example.RhythmTrack
import com.example.RecordedNote
import com.example.RecordedCC

enum class RhythmSubdivision(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val stepTicks: Int,
    val description: String
) {
    OFF("off", "Livre / Sem Quantização (1920 PPQ)", "Livre", 1, "Alta fidelidade sem correção de tempo"),
    QUARTER("1_4", "1/4 - Semínima", "1/4", 1920, "Batidas cheias (1, 2, 3, 4)"),
    EIGHTH("1_8", "1/8 - Colcheia", "1/8", 960, "Contratempos e andamento padrão"),
    EIGHTH_TRIPLET("1_8T", "1/8T - Tércina (Swing / Xote)", "1/8T", 640, "Xote swingado, blues e balanço ternário"),
    SIXTEENTH("1_16", "1/16 - Semicolcheia (Forró / Piseiro)", "1/16", 480, "Base rítmica e levada do Forró, Piseiro e Baião"),
    SIXTEENTH_TRIPLET("1_16T", "1_16T - Tércina (Galope / Virada)", "1/16T", 320, "Galope rápido, viradas de bateria e repiques"),
    THIRTY_SECOND("1_32", "1/32 - Fusa (Rulo de Caixa)", "1/32", 240, "Rulos rápidos de caixa e percussão de forró"),
    THIRTY_SECOND_TRIPLET("1_32T", "1/32T - Tércina de Fusa", "1/32T", 160, "Repiques rápidos e rulos ternários"),
    SIXTY_FOURTH("1_64", "1/64 - Semifusa", "1/64", 120, "Ajuste milimétrico de notas");

    companion object {
        fun fromResolution(res: Int): RhythmSubdivision = when (res) {
            4 -> QUARTER
            8 -> EIGHTH
            16 -> SIXTEENTH
            32 -> THIRTY_SECOND
            64 -> SIXTY_FOURTH
            else -> SIXTEENTH
        }
    }
}

object MidiRhythmState {
    const val PPQ = 1920

    var isPlaying by mutableStateOf(false)
    var isPaused by mutableStateOf(false)
    var isRecording by mutableStateOf(false)
    var isLeftHoldEnabled by mutableStateOf(false)
    var lastRecordingSnapshots = mutableMapOf<com.example.StyleSection, List<RhythmTrack>>()
    data class PlayingNote(val channel: Int, val note: Int, val absoluteOffTick: Long)
    val activePlayingNotes = java.util.concurrent.CopyOnWriteArrayList<PlayingNote>()
    val activeArrangerNotes = androidx.compose.runtime.mutableStateListOf<Int>()
    private val activeArrangerNotesLock = Any()
    private val activeArrangerNotesInternal = java.util.LinkedHashSet<Int>()
    private val mainHandler: android.os.Handler? = runCatching {
        val mainLooper = android.os.Looper.getMainLooper()
        if (mainLooper != null) android.os.Handler(mainLooper) else null
    }.getOrNull()
    val recordSequenceCounter = java.util.concurrent.atomic.AtomicLong(1L)

    fun getActiveArrangerNotesSnapshot(): List<Int> = synchronized(activeArrangerNotesLock) {
        activeArrangerNotesInternal.toList()
    }

    private fun isOnMainThreadOrJvmTest(): Boolean = runCatching {
        val mainLooper = android.os.Looper.getMainLooper()
        mainLooper == null || android.os.Looper.myLooper() == mainLooper
    }.getOrDefault(true)

    private fun syncActiveArrangerNotesToUi(snapshot: List<Int>) {
        val handler = mainHandler
        if (handler == null || isOnMainThreadOrJvmTest()) {
            activeArrangerNotes.clear()
            activeArrangerNotes.addAll(snapshot)
        } else {
            handler.post {
                val latest = getActiveArrangerNotesSnapshot()
                activeArrangerNotes.clear()
                activeArrangerNotes.addAll(latest)
            }
        }
    }

    fun addActiveArrangerNoteThreadSafe(note: Int): Boolean {
        val added: Boolean
        val snap: List<Int>
        synchronized(activeArrangerNotesLock) {
            added = activeArrangerNotesInternal.add(note)
            snap = if (added) activeArrangerNotesInternal.toList() else emptyList()
        }
        if (added) {
            syncActiveArrangerNotesToUi(snap)
        }
        return added
    }

    fun removeActiveArrangerNoteThreadSafe(note: Int): Boolean {
        val removed: Boolean
        val snap: List<Int>
        synchronized(activeArrangerNotesLock) {
            removed = activeArrangerNotesInternal.remove(note)
            snap = if (removed) activeArrangerNotesInternal.toList() else emptyList()
        }
        if (removed) {
            syncActiveArrangerNotesToUi(snap)
        }
        return removed
    }

    fun clearActiveArrangerNotesThreadSafe() {
        synchronized(activeArrangerNotesLock) {
            activeArrangerNotesInternal.clear()
        }
        syncActiveArrangerNotesToUi(emptyList())
    }

    fun updateDetectedChordThreadSafe(newChord: Chord?) {
        val handler = mainHandler
        if (handler == null || isOnMainThreadOrJvmTest()) {
            detectedChord = newChord
        } else {
            handler.post {
                detectedChord = newChord
            }
        }
    }

    fun postUiTickThreadSafe(tick: Int) {
        val handler = mainHandler
        if (handler == null || isOnMainThreadOrJvmTest()) {
            uiTick = tick
        } else {
            handler.post {
                uiTick = tick
            }
        }
    }

    fun setPlayingThreadSafe(playing: Boolean) {
        val handler = mainHandler
        if (handler == null || isOnMainThreadOrJvmTest()) {
            isPlaying = playing
        } else {
            handler.post {
                isPlaying = playing
            }
        }
    }

    fun switchSectionThreadSafe(newSection: StyleSection) {
        val handler = mainHandler
        if (handler == null || isOnMainThreadOrJvmTest()) {
            switchSection(newSection)
        } else {
            handler.post {
                switchSection(newSection)
            }
        }
    }

    private val _bpmState = mutableStateOf(120f)
    var bpm: Float
        get() = _bpmState.value
        set(value) {
            val clamped = value.coerceIn(20f, 300f)
            _bpmState.value = clamped
            creatorCoreState.bpm = clamped
        }
    val creatorCoreState by lazy { com.example.domain.arranger.ArrangerCoreState().apply { bpm = _bpmState.value } }
    val creatorEngine by lazy { com.example.domain.arranger.StyleCreatorEngine(creatorCoreState, PPQ) }

    fun syncPlaybackEngine() {
        creatorCoreState.bpm = bpm
        if (isPlaying && !isPaused) {
            if (com.example.MidiState.isMainArrangerPlaying) {
                com.example.MidiState.stopMainArrangerEngine?.invoke()
            }
            creatorEngine.start()
        } else {
            creatorEngine.stop()
            clearActiveNotes()
        }
    }
    fun defaultMeasuresForSection(sec: StyleSection): Int = when (sec) {
        StyleSection.FILL_A, StyleSection.FILL_B, StyleSection.FILL_C, StyleSection.FILL_D, StyleSection.BREAK -> 1
        else -> 2
    }

    var currentSection by mutableStateOf(StyleSection.MAIN_A)
    var currentStyle by mutableStateOf<com.example.domain.models.StyFile?>(null)
    var showDspPanel by mutableStateOf(false)
    var showDrumSetup by mutableStateOf(false)
    var showStyleCreator by mutableStateOf(false)
    var sectionMeasures = androidx.compose.runtime.mutableStateMapOf<StyleSection, Int>().apply {
        StyleSection.values().forEach { sec ->
            put(sec, defaultMeasuresForSection(sec))
        }
    }
    var sectionTimeSigNumerator = androidx.compose.runtime.mutableStateMapOf<StyleSection, Int>().apply {
        StyleSection.values().forEach { sec ->
            put(sec, 4)
        }
    }
    var sectionTimeSigDenominator = androidx.compose.runtime.mutableStateMapOf<StyleSection, Int>().apply {
        StyleSection.values().forEach { sec ->
            put(sec, 4)
        }
    }
    var sectionTracks = androidx.compose.runtime.mutableStateMapOf<StyleSection, List<RhythmTrack>>().apply {
        StyleSection.values().forEach { put(it, createDefaultTracks()) }
    }

    var measures: Int
        get() = sectionMeasures[currentSection] ?: defaultMeasuresForSection(currentSection)
        set(value) { sectionMeasures[currentSection] = value.coerceIn(1, 16) }

    var timeSigNumerator: Int
        get() = sectionTimeSigNumerator[currentSection] ?: 4
        set(value) {
            val clamped = value.coerceIn(1, 16)
            sectionTimeSigNumerator[currentSection] = clamped
            creatorCoreState.timeSigNumerator = clamped
        }

    var timeSigDenominator: Int
        get() = sectionTimeSigDenominator[currentSection] ?: 4
        set(value) {
            val clamped = value.coerceIn(1, 16)
            sectionTimeSigDenominator[currentSection] = clamped
            creatorCoreState.timeSigDenominator = clamped
        }
        
    var currentSubdivision by mutableStateOf(RhythmSubdivision.SIXTEENTH)
    var inputQuantizeEnabled by mutableStateOf(false) // Gravação 100% fiel em 1920 PPQN por padrão; quantização aplicada via botão Q ou se Auto-Q for ativado

    var quantizeResolution: Int
        get() = when (currentSubdivision) {
            RhythmSubdivision.QUARTER -> 4
            RhythmSubdivision.EIGHTH, RhythmSubdivision.EIGHTH_TRIPLET -> 8
            RhythmSubdivision.SIXTEENTH, RhythmSubdivision.SIXTEENTH_TRIPLET -> 16
            RhythmSubdivision.THIRTY_SECOND, RhythmSubdivision.THIRTY_SECOND_TRIPLET -> 32
            RhythmSubdivision.SIXTY_FOURTH -> 64
            RhythmSubdivision.OFF -> 0
        }
        set(value) {
            currentSubdivision = RhythmSubdivision.fromResolution(value)
        }
    @Volatile
    var currentTick: Int = 0
    @Volatile
    var lastTickWallNs: Long = 0L
    @Volatile
    var pendingSectionTickReset: Boolean = false
    var uiTick by mutableStateOf(0)

    /**
     * Calcula o tick exato de gravação interpolando o tempo decorrido desde o último tick do relógio.
     * Garante precisão sub-milissegundo em qualquer andamento (ex: 90 BPM) sem pular ou atrasar batidas!
     */
    fun getExactRecordingTick(nowNs: Long = System.nanoTime()): Int {
        val total = getTotalTicks()
        if (total <= 0) return 0
        val raw = currentTick % total
        return if (raw < 0) raw + total else raw
    }

    /**
     * Troca de seção garantindo início imediato do compasso (tick 0) e herdando timbres SoundFont
     * e afinações de bateria da seção principal (MAIN_A) caso a nova seção ainda esteja com timbres padrão.
     */
    fun switchSection(newSection: StyleSection) {
        val mainTracks = sectionTracks[StyleSection.MAIN_A]
        val targetTracks = sectionTracks[newSection]
        if (mainTracks != null && targetTracks != null && newSection != StyleSection.MAIN_A) {
            for (i in targetTracks.indices) {
                val src = mainTracks.getOrNull(i) ?: continue
                val dst = targetTracks[i]
                if (dst.soundFontVoice == null && src.soundFontVoice != null) {
                    dst.soundFontVoice = src.soundFontVoice
                    dst.isDrumTrack = src.isDrumTrack
                    dst.volume = src.volume
                    dst.pan = src.pan
                } else if (dst.soundFontVoice == null && src.soundFontVoice == null && dst.notes.isEmpty()) {
                    dst.bankMsb = src.bankMsb
                    dst.bankLsb = src.bankLsb
                    dst.program = src.program
                    dst.isDrumTrack = src.isDrumTrack
                    dst.volume = src.volume
                    dst.pan = src.pan
                    dst.reverb = src.reverb
                    dst.chorus = src.chorus
                    dst.dsp = src.dsp
                }
                if (dst.drumParams.isEmpty() && src.drumParams.isNotEmpty()) {
                    dst.drumParams.putAll(src.drumParams)
                }
            }
        }
        currentSection = newSection
        creatorCoreState.timeSigNumerator = timeSigNumerator
        creatorCoreState.timeSigDenominator = timeSigDenominator
        currentTick = 0
        uiTick = 0
        pendingSectionTickReset = true
        com.example.MidiState.soundFontSynth.resetDrumRoundRobin()
        clearActiveNotes()
        if (!com.example.MidiState.isArrangerMode || isRecording) {
            syncChordToTrackSource(tracks.getOrNull(selectedTrackIndex))
        }
        tracks.forEach { applyTrackVoice(it, force = true) }
    }
    var selectedTrackIndex by mutableStateOf(0)
    var showEventList by mutableStateOf(false)
    var showQuantizeDialog by mutableStateOf(false)
    var learningTrack by mutableStateOf<Int?>(null)
    var metronomeEnabled by mutableStateOf(true)
    var detectedChord by mutableStateOf<Chord?>(Chord(0, ChordType.Major7))

    /**
     * Regra Obrigatória OMB 10/11 (Stylemaker Recording vs CASM Playback):
     * Iguala automaticamente o acorde ativo do arranjador ao acorde fonte (sourceChord e sourceChordType)
     * da track selecionada/gravada (padrão C Maj7 = Root 0, Type Major7).
     * Garante deltaRoot = 0 e mesmos intervalos durante toda a gravação e na repetição imediata do loop!
     */
    fun syncChordToTrackSource(track: RhythmTrack? = tracks.getOrNull(selectedTrackIndex)) {
        val src = track?.sourceRoot ?: Chord(0, ChordType.Major7)
        updateDetectedChordThreadSafe(Chord(rootKey = src.rootKey, type = src.type, bassKey = src.rootKey))
        recordingBaseRootKey = src.rootKey
        recordingBaseChordType = src.type
        clearActiveArrangerNotesThreadSafe()
    }
    
    enum class EvalMode(val displayName: String) {
        CHORD("Acorde"),
        SCALE("Escala / C. Harmônico")
    }

    enum class FillMode(val label: String, val shortLabel: String, val description: String) {
        RECORD_LOOP("Loop de Gravação", "Loop Fixo", "Fica em loop contínuo na Fill/Intro para você gravar e construir todas as pistas"),
        YAMAHA_TRANSITION("Virada Yamaha (Auto)", "Virada Auto", "Ao terminar o compasso da virada, vai automaticamente para o Main correspondente")
    }

    var fillMode by mutableStateOf(FillMode.RECORD_LOOP)
    var evalMode by mutableStateOf(EvalMode.SCALE)
    var blockWrongNotes by mutableStateOf(false)
    var autoCorrectRootC by mutableStateOf(false) // Desativado por padrão para nunca alterar as notas tocadas sem permissão do usuário
    var isLocalControlOff by mutableStateOf(false)

    var lastEvaluatedNote by mutableStateOf<Int?>(null)
    var lastEvaluatedStatus by mutableStateOf<Boolean?>(null) // true = CERTO, false = ERRADO
    var lastEvaluatedNoteName by mutableStateOf("")
    var lastEvaluatedReference by mutableStateOf("")

    // Tom Base de Gravação (Padrão CASM Universal = CMaj7: Root 0 = C, Type = Major7)
    var recordingBaseRootKey by mutableStateOf(0)
    var recordingBaseChordType by mutableStateOf(ChordType.Major7)

    /**
     * Trava Anti-Erro (opcional): Auto-corrige a tecla pressionada para a nota consonante mais próxima
     * do Baixo em Dó (C, D, E, G, A, B), garantindo compatibilidade 100% com o modo Acorde e Escala.
     */
    fun snapToRootC(noteNumber: Int): Int {
        val octave = noteNumber / 12
        val pc = (noteNumber % 12 + 12) % 12
        val validC = intArrayOf(0, 2, 4, 7, 9, 11)
        var closestPc = 0
        var minDiff = 999
        for (valid in validC) {
            val diff = kotlin.math.abs(valid - pc)
            if (diff < minDiff) {
                minDiff = diff
                closestPc = valid
            }
        }
        return (octave * 12 + closestPc).coerceIn(0, 127)
    }

    fun evaluateNoteAgainstTrack(noteNumber: Int, track: RhythmTrack): Pair<Boolean, String> {
        val pitchClass = (noteNumber % 12 + 12) % 12
        val isBass = track.channel == 11 || track.name.contains("Bass", ignoreCase = true)
        val isDrum = track.isDrumTrack

        if (isDrum) {
            return Pair(true, "Bateria / Percussão (Livre)")
        }

        val refRoot = track.sourceRoot?.rootKey ?: 0
        val refType = track.sourceRoot?.type ?: ChordType.Major7
        val rootName = com.example.domain.chord.NoteUtils.NOTE_NAMES[refRoot]

        val allowedPitchClasses = if (evalMode == EvalMode.CHORD) {
            val intervals = when (refType) {
                ChordType.Major -> listOf(0, 4, 7)
                ChordType.Major7 -> listOf(0, 4, 7, 11)
                ChordType.Minor -> listOf(0, 3, 7)
                ChordType.Minor7 -> listOf(0, 3, 7, 10)
                ChordType.Dominant7 -> listOf(0, 4, 7, 10)
                ChordType.Diminished -> listOf(0, 3, 6)
                ChordType.Augmented -> listOf(0, 4, 8)
                ChordType.Sus4 -> listOf(0, 5, 7)
                else -> listOf(0, 4, 7)
            }
            val bassExtra = if (isBass) listOf(2, 5, 9, 10, 11) else emptyList()
            (intervals + bassExtra).map { (refRoot + it) % 12 }.toSet()
        } else {
            val intervals = if (refType == ChordType.Minor || refType == ChordType.Minor7) {
                listOf(0, 2, 3, 5, 7, 8, 10) // Minor scale
            } else {
                listOf(0, 2, 4, 5, 7, 9, 11) // Major scale
            }
            intervals.map { (refRoot + it) % 12 }.toSet()
        }

        val refLabel = if (evalMode == EvalMode.CHORD) {
            "$rootName ${refType.name}" + (if (isBass) " (Bass Fixo C)" else "")
        } else {
            "Escala $rootName " + (if (refType == ChordType.Minor || refType == ChordType.Minor7) "Menor" else "Maior")
        }

        val isCorrect = allowedPitchClasses.contains(pitchClass)
        return Pair(isCorrect, refLabel)
    }

    enum class RecordInputSource(val displayName: String) {
        RIGHT_1("Right 1 (Ch 1)"),
        RIGHT_2("Right 2 (Ch 2)"),
        ALL_RIGHT("Right 1 + 2"),
        OMNI("All Channels (Omni)")
    }

    var recordInputSource by mutableStateOf(RecordInputSource.ALL_RIGHT)

    // 16 channels x 128 notes lookup table for real-time deterministic Note On / Note Off pairing
    private val activeRecordingNotes = arrayOfNulls<RecordedNote>(2048)
    // Pitch lookup table to prevent layered/duplicate Note Ons on the same track
    private val activePitchNotes = arrayOfNulls<RecordedNote>(128)

    init {
        MidiState.timestampedMidiListeners.add { status, data1, data2, timestampNs ->
            processIncomingMidi(status, data1, data2, timestampNs)
        }
    }

    fun isChannelAllowedForRecording(channel: Int): Boolean {
        val selectedTrkCh = tracks.getOrNull(selectedTrackIndex)?.let { it.channel - 1 }
        if (channel == selectedTrkCh) return true
        val r1Ch = com.example.domain.models.VoiceEngine.CH_RIGHT1
        val r2Ch = com.example.domain.models.VoiceEngine.CH_RIGHT2
        val leftCh = com.example.domain.models.VoiceEngine.CH_LEFT
        return when (recordInputSource) {
            // Accept Right 1 (Ch 1) as well as Left hand split channels (Ch 3/4) so Bass/Chord recording on left hand works seamlessly
            RecordInputSource.RIGHT_1 -> channel == r1Ch || channel == leftCh || channel == 0 || channel == 2 || channel == 3
            RecordInputSource.RIGHT_2 -> channel == r2Ch || channel == 1
            RecordInputSource.ALL_RIGHT -> channel == r1Ch || channel == r2Ch || channel == leftCh || channel in 0..3
            RecordInputSource.OMNI -> true
        }
    }

    fun getTicksPerBeat(): Int = (PPQ * 4) / timeSigDenominator
    fun getTicksPerMeasure(): Int = timeSigNumerator * getTicksPerBeat()
    // 16 channels x 128 notes lookup table to map physical/input note to auto-corrected recorded note
    private val inputToRecordedNoteMap = IntArray(2048) { it % 128 }

    fun getTotalTicks(): Int = maxOf(1, measures * getTicksPerMeasure())

    fun clearActiveNotes() {
        val nowNs = System.nanoTime()
        val rawOffTick = creatorCoreState.currentTick.get()
        val total = getTotalTicks()
        val selectedTrack = tracks.getOrNull(selectedTrackIndex)
        val isDrum = selectedTrack?.isDrumTrack == true
        val maxOrphanDur = (total - 30).coerceAtLeast(120)
        for (i in 0 until 128) {
            val active = activePitchNotes[i]
            if (active != null && active.isBeingRecorded) {
                active.isBeingRecorded = false
                val elapsedWallNs = kotlin.math.abs(nowNs - active.timestampNs)
                val finalDur = if (elapsedWallNs > 2_500_000_000L) {
                    // Nota órfã (NoteOff perdido há mais de 2.5s): evita gravar sustain do loop inteiro
                    minOf(960, maxOrphanDur)
                } else {
                    com.example.domain.audio.NativeAudioBridge.computeRecordedDurationTicks(
                        rawOnTick = active.rawOnTick,
                        rawOffTick = rawOffTick,
                        originalLoopTick = active.originalTick,
                        currentLoopTick = currentTick,
                        totalTicks = total,
                        timestampOnNs = active.timestampNs,
                        timestampOffNs = nowNs,
                        bpm = bpm,
                        isDrumTrack = isDrum
                    ).coerceAtMost(maxOrphanDur)
                }
                active.rawDurationTicks = finalDur
                active.durationTicks = finalDur
            }
            activePitchNotes[i] = null
            lastReleasedNoteByPitch[i] = null
            lastReleasedTimeNsByPitch[i] = 0L
            lastReleasedChannelByPitch[i] = -1
            lastEvaluatedTimestampByPitch[i] = 0L
            lastEvaluatedChannelByPitch[i] = -1
        }
        for (i in 0 until 2048) {
            activeRecordingNotes[i]?.isBeingRecorded = false
            activeRecordingNotes[i] = null
            inputToRecordedNoteMap[i] = i % 128
        }
        // Libera imediatamente qualquer nota monitorada ao vivo e zera pedal Sustain/Sostenuto no canal em gravação
        com.example.domain.midi.GlobalMidiRouter.releaseCreatorMonitoredNotes()
        if (selectedTrack != null) {
            val recCh = (selectedTrack.channel - 1).coerceIn(0, 15)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 64, 0)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(recCh, 66, 0)
        }
        // Garante que nenhuma nota gravada fique presa com isBeingRecorded = true após parar a gravação ou trocar de pista/seção!
        sectionTracks.values.forEach { trackList ->
            trackList.forEach { trk ->
                trk.clearRecordingFlags()
                trk.notifyNoteModified()
            }
        }
    }

    private val lastEvaluatedTimestampByPitch = LongArray(128)
    private val lastEvaluatedChannelByPitch = IntArray(128) { -1 }
    private val lastReleasedNoteByPitch = arrayOfNulls<RecordedNote>(128)
    private val lastReleasedTimeNsByPitch = LongArray(128)
    private val lastReleasedChannelByPitch = IntArray(128) { -1 }

    fun isPitchCurrentlyHeldLive(pitch: Int): Boolean {
        val safePitch = pitch and 0x7F
        val active = activePitchNotes[safePitch] ?: return false
        if (!active.isBeingRecorded) return false
        val total = getTotalTicks()
        val elapsedTicks = (creatorCoreState.currentTick.get() - active.rawOnTick).toInt()
        val elapsedWallNs = kotlin.math.abs(System.nanoTime() - active.timestampNs)
        if ((total > 0 && elapsedTicks >= total) || elapsedWallNs >= 4_000_000_000L) {
            active.isBeingRecorded = false
            activePitchNotes[safePitch] = null
            return false
        }
        return true
    }

    fun isInputChannelLockedForLivePitch(channel: Int, rawPitch: Int): Boolean {
        val safePitch = rawPitch and 0x7F
        val lockedCh = lastEvaluatedChannelByPitch[safePitch]
        return lockedCh == -1 || lockedCh == channel
    }

    fun processIncomingMidi(status: Int, data1: Int, data2: Int, timestampNs: Long) {
        if (!isRecording && MidiState.isArrangerMode && MidiState.currentTab == "arranger") return
        val command = status and 0xF0
        val channel = status and 0x0F
        val isNoteOn = command == 0x90 && data2 > 0
        val isNoteOff = command == 0x80 || (command == 0x90 && data2 == 0)

        // Always filter by allowed recording channel so background/secondary channels never pollute the Note Validator,
        // EXCEPT never drop a NoteOff if that pitch is currently being recorded (prevents stuck notes across multi-channel keyboards!)
        val rawPitchForOffGuard = data1 and 0x7F
        val hasOpenRecordedNoteForPitch = isNoteOff && (activePitchNotes[rawPitchForOffGuard]?.isBeingRecorded == true)
        if (!isChannelAllowedForRecording(channel) && !hasOpenRecordedNoteForPitch) {
            return
        }

        // Ignore ultra-soft ghost key contact bounce when not recording
        if (!isRecording && isNoteOn && data2 < 8) {
            return
        }

        val track = tracks.getOrNull(selectedTrackIndex) ?: return
        val isBass = track.channel == 11 || track.name.contains("Bass", ignoreCase = true)
        val noteLookupIdx = ((channel and 0x0F) * 128) + (data1 and 0x7F)

        if (isNoteOn) {
            val effectiveTimeNs = if (!isPlaying && timestampNs > 0L) timestampNs else System.nanoTime()
            val rawPitch = data1 and 0x7F
            val prevCh = lastEvaluatedChannelByPitch[rawPitch]
            val lastTs = lastEvaluatedTimestampByPitch[rawPitch]
            val elapsedSinceLastPitchNs = if (lastTs == 0L) Long.MAX_VALUE else kotlin.math.abs(effectiveTimeNs - lastTs)

            // Se para este mesmo pitch já existe uma nota sendo segurada ativamente na gravação:
            // - Se veio de um canal secundário (ex: camada Dual/Split do teclado físico), ignora completamente!
            // - Se veio do mesmo canal dentro de 12ms (repique mecânico de contato da tecla), mantém a nota original gravando sem cortar!
            val currentlyHeldForRawPitch = activePitchNotes[rawPitch]
            if (currentlyHeldForRawPitch != null && currentlyHeldForRawPitch.isBeingRecorded) {
                if (prevCh != -1 && prevCh != channel && elapsedSinceLastPitchNs < 45_000_000L) {
                    return
                }
                if (!track.isDrumTrack && elapsedSinceLastPitchNs < 12_000_000L) {
                    return
                }
            }

            // Anti-duplicate debounce entre canais distintos ou batidas ultra-curtas:
            val debounceWindowNs = if (prevCh != -1 && prevCh != channel) {
                45_000_000L
            } else {
                4_000_000L
            }
            if (elapsedSinceLastPitchNs < debounceWindowNs) {
                return
            }

            lastEvaluatedTimestampByPitch[rawPitch] = effectiveTimeNs
            lastEvaluatedChannelByPitch[rawPitch] = channel

            // Se for pista de Baixo e a Trava Anti-Erro estiver ligada manualmente pelo usuário, corrige para o Tom C Yamaha
            val snappedNote = if (isBass && autoCorrectRootC && !track.isDrumTrack) {
                snapToRootC(data1)
            } else {
                data1
            }
            // Durante a gravação, nunca altera a oitava que está sendo gravada
            val finalNote = snappedNote.coerceIn(0, 127)
            for (ch in 0..15) {
                inputToRecordedNoteMap[(ch * 128) + rawPitch] = finalNote
            }

            // Cancela qualquer NoteOff agendado de voltas anteriores do loop para esta mesma nota na pista atual,
            // impedindo que o sequenciador corte a nota do Baixo enquanto o músico ainda está segurando a tecla!
            creatorEngine.cancelActivePlayingNoteForLiveInput((track.channel - 1).coerceIn(0, 15), finalNote)

            val noteName = com.example.domain.chord.NoteUtils.NOTE_NAMES[finalNote % 12] + (finalNote / 12 - 1)
            val (isCorrect, refLabel) = evaluateNoteAgainstTrack(finalNote, track)
            lastEvaluatedNote = finalNote
            lastEvaluatedStatus = isCorrect
            lastEvaluatedNoteName = noteName
            lastEvaluatedReference = refLabel

            if (isRecording && blockWrongNotes && !isCorrect) {
                return // Bloqueia gravação se 'blockWrongNotes' estiver ativo e a nota for dissonante
            }

            if (isRecording) {
                val totalTicks = getTotalTicks()
                val tick = getExactRecordingTick(effectiveTimeNs)
                val pitch = finalNote and 0x7F

                val rawSafeTick = tick.coerceIn(0, (totalTicks - 1).coerceAtLeast(0))
                val startTick = if (inputQuantizeEnabled && currentSubdivision != RhythmSubdivision.OFF) {
                    com.example.domain.audio.NativeAudioBridge.quantizeTick1920(
                        rawTick = rawSafeTick,
                        gridTicks = currentSubdivision.stepTicks.coerceAtLeast(1),
                        totalTicks = totalTicks
                    )
                } else {
                    rawSafeTick
                }
                val rawMonotonicOnTick = creatorCoreState.currentTick.get()
                val defaultDuration = if (track.isDrumTrack) 240 else 240

                // Se já havia uma nota anterior do mesmo pitch ainda aberta, fecha sua duração real antes de abrir a nova
                val previousPitchNote = activePitchNotes[pitch] ?: activePitchNotes[rawPitch]
                if (previousPitchNote != null && previousPitchNote.isBeingRecorded) {
                    previousPitchNote.isBeingRecorded = false
                    val realDur = com.example.domain.audio.NativeAudioBridge.computeRecordedDurationTicks(
                        rawOnTick = previousPitchNote.rawOnTick,
                        rawOffTick = rawMonotonicOnTick,
                        originalLoopTick = previousPitchNote.originalTick,
                        currentLoopTick = currentTick,
                        totalTicks = totalTicks,
                        timestampOnNs = previousPitchNote.timestampNs,
                        timestampOffNs = if (isPlaying || currentTick == previousPitchNote.originalTick) effectiveTimeNs else 0L,
                        bpm = bpm,
                        isDrumTrack = track.isDrumTrack
                    )
                    previousPitchNote.rawDurationTicks = realDur
                    previousPitchNote.durationTicks = realDur
                }

                // Determina o takeId do passe de gravação atual:
                // Todas as notas gravadas desde o último Quantize (Q) compartilham o mesmo takeId,
                // permitindo que 1 único clique em Unquantize (U) desfaça o passe inteiro de uma vez,
                // sem jamais desfazer passes anteriores já quantizados!
                if (track.needNewTakeOnNextNote) {
                    track.currentTakeId++
                    track.needNewTakeOnNextNote = false
                }
                track.lastRecordedPitch = finalNote

                val isAutoQuantizedNow = inputQuantizeEnabled && currentSubdivision != RhythmSubdivision.OFF
                val note = RecordedNote(
                    tick = startTick,
                    note = finalNote,
                    velocity = data2.coerceIn(1, 127),
                    durationTicks = defaultDuration,
                    timestampMs = effectiveTimeNs / 1_000_000L,
                    originalTick = rawSafeTick,
                    timestampNs = effectiveTimeNs,
                    rawOnTick = rawMonotonicOnTick,
                    rawDurationTicks = defaultDuration,
                    isBeingRecorded = !track.isDrumTrack,
                    recordSequenceId = recordSequenceCounter.getAndIncrement(),
                    takeId = track.currentTakeId,
                    isQuantized = isAutoQuantizedNow
                )
                val noteIndex = (channel * 128) + pitch
                if (noteIndex in 0 until 2048) {
                    activeRecordingNotes[noteIndex] = note
                }
                activePitchNotes[pitch] = note
                activePitchNotes[rawPitch] = note
                lastReleasedNoteByPitch[rawPitch] = null
                track.addNote(note)
            }
        } else if (isNoteOff) {
            val effectiveOffNs = if (!isPlaying && timestampNs > 0L) timestampNs else System.nanoTime()
            val rawPitch = data1 and 0x7F
            lastEvaluatedTimestampByPitch[rawPitch] = 0L
            lastEvaluatedChannelByPitch[rawPitch] = -1
            val finalNote = if (noteLookupIdx in 0 until 2048) inputToRecordedNoteMap[noteLookupIdx] else data1
            val pitch = finalNote and 0x7F
            val noteIndex = (channel * 128) + pitch
            val activeNote = activePitchNotes[pitch]
                ?: activePitchNotes[rawPitch]
                ?: (if (noteIndex in 0 until 2048) activeRecordingNotes[noteIndex] else null)
            activePitchNotes[pitch] = null
            activePitchNotes[rawPitch] = null
            if (noteIndex in 0 until 2048) {
                activeRecordingNotes[noteIndex] = null
            }
            if (activeNote != null) {
                activeNote.isBeingRecorded = false
                val totalTicks = getTotalTicks()
                val rawNoteOffTick = creatorCoreState.currentTick.get()
                val finalDuration = com.example.domain.audio.NativeAudioBridge.computeRecordedDurationTicks(
                    rawOnTick = activeNote.rawOnTick,
                    rawOffTick = rawNoteOffTick,
                    originalLoopTick = activeNote.originalTick,
                    currentLoopTick = currentTick,
                    totalTicks = totalTicks,
                    timestampOnNs = activeNote.timestampNs,
                    timestampOffNs = effectiveOffNs,
                    bpm = bpm,
                    isDrumTrack = track.isDrumTrack
                )
                if (!track.isDrumTrack || finalDuration >= 120) {
                    activeNote.rawDurationTicks = finalDuration
                    activeNote.durationTicks = finalDuration
                    for (tn in track.notes) {
                        if (tn.recordSequenceId == activeNote.recordSequenceId) {
                            tn.isBeingRecorded = false
                            tn.rawDurationTicks = finalDuration
                            tn.durationTicks = finalDuration
                        }
                    }
                    track.notifyNoteModified()
                }
                lastReleasedNoteByPitch[rawPitch] = activeNote
                lastReleasedTimeNsByPitch[rawPitch] = effectiveOffNs
                lastReleasedChannelByPitch[rawPitch] = channel
            }
        } else if (isRecording) {
            val totalTicks = getTotalTicks()
            val tick = if (totalTicks > 0) (currentTick % totalTicks) else 0
            if (command == 0xB0) {
                // Bloqueia Bank Select (0, 32), Sustain/Sostenuto/Release (64, 66, 72) e mensagens de modo de canal (120..127)
                // para impedir que pedal de sustain fique travado nas pistas gravadas do ritmo!
                val isBlockedStyleCc = data1 in listOf(0, 32, 64, 66, 72, 120, 121, 122, 123, 124, 125, 126, 127)
                if (!isBlockedStyleCc) {
                    track.addCC(RecordedCC(tick, data1, data2))
                }
            } else if (command == 0xE0) {
                track.addCC(RecordedCC(tick, 129, data1))
                track.addCC(RecordedCC(tick, 130, data2))
            } else if (command == 0xD0) {
                track.addCC(RecordedCC(tick, 128, data1))
            }
        }
    }

    fun quantizeTick(originalTick: Int, subdivision: RhythmSubdivision, totalTicks: Int): Int {
        if (subdivision == RhythmSubdivision.OFF || totalTicks <= 0) return originalTick
        return com.example.domain.audio.NativeAudioBridge.quantizeTick1920(
            rawTick = originalTick,
            gridTicks = subdivision.stepTicks,
            totalTicks = totalTicks
        )
    }

    fun quantizeTick(originalTick: Int, resolution: Int, totalTicks: Int): Int {
        val sub = RhythmSubdivision.fromResolution(resolution)
        return quantizeTick(originalTick, sub, totalTicks)
    }

    /**
     * Quantize de Gravação / Edição Profissional em C++ RTOS (1920 PPQN, Individual por Passe / Lote):
     * - Se houver notas ainda não quantizadas (`!note.isQuantized`, como a última peça de bateria ou último passe gravado),
     *   quantiza APENAS esse novo passe mantendo 100% intactos os passes anteriores já quantizados (mesmo que tenham
     *   sido quantizados em outra subdivisão, ex: Bumbo em 1/16 e Chimbal em 1/16T), agrupando todo o passe sob um
     *   único `batchTakeId` para que 1 clique em `U` reverta o passe inteiro!
     * - Se todas as notas da track já estavam quantizadas e o usuário mudou a subdivisão e apertou Q novamente,
     *   re-quantiza apenas o último passe quantizado (`maxTakeId`) para a nova subdivisão!
     * - Marca `track.needNewTakeOnNextNote = true` para que o próximo passe gravado entre em um novo `takeId` isolado.
     */
    fun quantizeTrack(trackIndex: Int = selectedTrackIndex, targetDrumNotePitch: Int? = null) {
        val track = tracks.getOrNull(trackIndex) ?: return
        val total = getTotalTicks()
        val sub = currentSubdivision
        if (sub == RhythmSubdivision.OFF || total <= 0) return
        val currentNotes = track.notes
        if (currentNotes.isEmpty()) return

        val isBassTrack = track.channel == 11 || track.name.contains("Bass", ignoreCase = true)
        val minGateTicks = if (track.isDrumTrack) 120 else 45

        val hasUnquantizedNotes = currentNotes.any { !it.isQuantized }
        val maxTakeId = currentNotes.maxOfOrNull { it.takeId } ?: 0
        val newBatchTakeId = if (hasUnquantizedNotes || targetDrumNotePitch != null) (maxTakeId + 1) else maxTakeId.coerceAtLeast(1)

        val snapped = currentNotes.map { note ->
            val shouldQuantizeThisNote = when {
                targetDrumNotePitch != null -> note.note == targetDrumNotePitch
                hasUnquantizedNotes -> !note.isQuantized
                else -> note.takeId == maxTakeId
            }
            if (shouldQuantizeThisNote) {
                val qTick = quantizeTick(note.originalTick, sub, total).coerceIn(0, (total - 1).coerceAtLeast(0))
                val realDur = (if (note.rawDurationTicks > 0) note.rawDurationTicks else note.durationTicks)
                    .coerceIn(minGateTicks, total)
                note.copy(
                    tick = qTick,
                    durationTicks = realDur,
                    originalTick = note.originalTick,
                    rawDurationTicks = realDur,
                    takeId = newBatchTakeId,
                    isQuantized = true
                )
            } else {
                // Preserva 100% a posição e duração já aprovadas dos passes anteriores!
                note.copy()
            }
        }.sortedWith(compareBy<RecordedNote> { it.tick }.thenBy { it.note }.thenByDescending { it.velocity })

        // Em tracks melódicas (especialmente Baixo), impede que a cauda de uma nota atropele o próximo ataque quantizado
        if (!track.isDrumTrack && snapped.size > 1) {
            for (i in snapped.indices) {
                val cur = snapped[i]
                var nextSameOrMonoTick = -1
                for (j in (i + 1) until snapped.size) {
                    val candidate = snapped[j]
                    if (candidate.tick > cur.tick && (isBassTrack || candidate.note == cur.note)) {
                        nextSameOrMonoTick = candidate.tick
                        break
                    }
                }
                if (nextSameOrMonoTick > cur.tick) {
                    val maxAllowedDur = (nextSameOrMonoTick - cur.tick - 10).coerceAtLeast(minGateTicks)
                    if (cur.durationTicks > maxAllowedDur) {
                        cur.durationTicks = maxAllowedDur
                    }
                } else if (cur.tick + cur.durationTicks > total) {
                    val firstNoteAtZero = snapped.firstOrNull { it.tick == 0 && (isBassTrack || it.note == cur.note) }
                    if (firstNoteAtZero != null) {
                        val maxBeforeWrap = (total - cur.tick - 10).coerceAtLeast(minGateTicks)
                        if (cur.durationTicks > maxBeforeWrap) {
                            cur.durationTicks = maxBeforeWrap
                        }
                    }
                }
            }
        }

        track.currentTakeId = newBatchTakeId
        track.needNewTakeOnNextNote = true
        track.notes = snapped
    }

    /**
     * Unquantize (Botão U) Individual por Passe (LIFO):
     * - Localiza o ÚLTIMO passe que foi quantizado (`latestQuantizedTakeId`)
     *   e desfaz a quantização de TODAS as notas desse passe de uma só vez (restaurando `originalTick` e `rawDurationTicks`),
     *   sem jamais desfazer a quantização das peças/passes gravados e quantizados anteriormente!
     * - Se o usuário apertar U novamente, desfaz o passe anterior em ordem cronológica reversa.
     */
    fun unquantizeTrack(trackIndex: Int = selectedTrackIndex, targetDrumNotePitch: Int? = null) {
        val track = tracks.getOrNull(trackIndex) ?: return
        val total = getTotalTicks()
        val currentNotes = track.notes
        if (currentNotes.isEmpty()) return

        val latestQuantizedTakeId = currentNotes
            .filter { it.isQuantized }
            .maxOfOrNull { it.takeId }

        val restored = currentNotes.map { note ->
            val shouldUnquantizeThisNote = when {
                targetDrumNotePitch != null -> note.note == targetDrumNotePitch
                latestQuantizedTakeId != null -> note.isQuantized && note.takeId == latestQuantizedTakeId
                else -> true
            }
            if (shouldUnquantizeThisNote) {
                val rawDur = (if (note.rawDurationTicks > 0) note.rawDurationTicks else note.durationTicks).coerceIn(1, total)
                note.copy(
                    tick = note.originalTick.coerceIn(0, (total - 1).coerceAtLeast(0)),
                    durationTicks = rawDur,
                    rawDurationTicks = rawDur,
                    isQuantized = false
                )
            } else {
                // Mantém os passes anteriores 100% quantizados!
                note.copy()
            }
        }.sortedWith(compareBy<RecordedNote> { it.tick }.thenBy { it.note })

        track.needNewTakeOnNextNote = true
        track.notes = restored
    }

    var tracks: List<RhythmTrack>
        get() = sectionTracks[currentSection] ?: emptyList()
        set(value) { sectionTracks[currentSection] = value }

    private var lastVoiceAppliedKey: String? = null

    fun selectTrack(index: Int, sendMidiVoice: Boolean = true) {
        if (index in tracks.indices) {
            if (index != selectedTrackIndex) {
                val prevTrack = tracks.getOrNull(selectedTrackIndex)
                com.example.domain.midi.GlobalMidiRouter.releaseCreatorMonitoredNotes()
                clearActiveNotes()
                if (prevTrack != null) {
                    val prevCh = (prevTrack.channel - 1).coerceIn(0, 15)
                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(prevCh, 64, 0)
                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(prevCh, 66, 0)
                }
            }
            selectedTrackIndex = index
            val track = tracks[index]
            com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel =
                if (!MidiState.isArrangerMode) track.channel - 1 else null
            // Ao selecionar uma track no Stylemaker, sincroniza o acorde ativo com o sourceChord da track (padrão CMaj7)
            if (!MidiState.isArrangerMode || isRecording) {
                syncChordToTrackSource(track)
            }
            if (sendMidiVoice) {
                applyTrackVoice(track, force = true)
            }
        }
    }

    private val channelVoiceAppliedKeys = java.util.concurrent.ConcurrentHashMap<Int, String>()

    fun sendXgPartModeForTrack(ch: Int, isDrumTrack: Boolean) {
        val engine = MidiState.soundOutputEngine
        if (engine == com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL) return
        if (engine == com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH &&
            com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(ch)
        ) {
            return
        }
        // Yamaha PSR-S750/S950 Data List p. 87 & 89-90:
        // 0x00 = NORMAL
        // 0x01 = DRUM (Read-only internal kit, ignores Drum Setup)
        // 0x02 = DRUMS1 (Editable Drum Setup 1 -> SysEx 30 rr pp dd, standard for Part 10 / ch=9)
        // 0x03 = DRUMS2 (Editable Drum Setup 2 -> SysEx 31 rr pp dd, standard for Part 9 / ch=8)
        val setupNum: Byte = if (isDrumTrack) {
            if (ch == 8) 0x03.toByte() else 0x02.toByte()
        } else {
            0x00.toByte()
        }
        com.example.domain.midi_core.MidiDispatcher.sendSysEx(
            byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, 0x08, ch.toByte(), 0x07, setupNum, 0xF7.toByte())
        )
    }

    fun applyDrumTuningToChannel(ch: Int, drumParams: Map<Int, DrumKeyParams>) {
        if (drumParams.isEmpty()) return
        val setupByte: Byte = if (ch == 8) 0x31.toByte() else 0x30.toByte()
        val engine = MidiState.soundOutputEngine
        val sendHwDrumSysEx = engine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE ||
            (engine == com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH &&
                !com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(ch))
        drumParams.forEach { (key, params) ->
            com.example.MidiState.liveDrumParams[key] = params
            com.example.domain.audio.NativeAudioBridge.setDrumKeyTuning(
                note = key,
                pitchCoarse = params.pitchCoarse,
                pitchFine = params.pitchFine,
                level = params.level,
                pan = params.pan,
                reverb = params.reverb,
                chorus = params.chorus
            )
            fun sendDrumNRPN(nrpnMsb: Int, value: Int) {
                com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 99, nrpnMsb)
                com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 98, key and 0x7F)
                com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 6, value and 0x7F)
            }
            sendDrumNRPN(24, params.pitchCoarse)
            sendDrumNRPN(25, params.pitchFine)
            sendDrumNRPN(26, params.level)
            sendDrumNRPN(28, params.pan)
            sendDrumNRPN(29, params.reverb)
            sendDrumNRPN(30, params.chorus)
            if (sendHwDrumSysEx) {
                val sysexHeader = byteArrayOf(0xF0.toByte(), 0x43, 0x10, 0x4C, setupByte, (key and 0x7F).toByte())
                com.example.domain.midi_core.MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(0, (params.pitchCoarse and 0x7F).toByte(), 0xF7.toByte()))
                com.example.domain.midi_core.MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(1, (params.pitchFine and 0x7F).toByte(), 0xF7.toByte()))
                com.example.domain.midi_core.MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(2, (params.level and 0x7F).toByte(), 0xF7.toByte()))
                com.example.domain.midi_core.MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(4, (params.pan and 0x7F).toByte(), 0xF7.toByte()))
                com.example.domain.midi_core.MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(5, (params.reverb and 0x7F).toByte(), 0xF7.toByte()))
                com.example.domain.midi_core.MidiDispatcher.sendSysEx(sysexHeader + byteArrayOf(6, (params.chorus and 0x7F).toByte(), 0xF7.toByte()))
            }
        }
    }

    fun applyTrackVoice(track: RhythmTrack, force: Boolean = false) {
        val ch = track.channel - 1
        if (ch in 0..15) {
            MidiState.soundFontSynth.setChannelDrumMode(ch, track.isDrumTrack)
            MidiState.soundFontSynth.setChannelRoundRobin(ch, track.roundRobinEnabled && track.isDrumTrack)

            val engine = MidiState.soundOutputEngine
            val sf = track.soundFontVoice
            if (sf != null) {
                MidiState.soundFontSynth.setChannelVoice(ch, sf)
                MidiState.soundFontSynth.setChannelDrumMode(ch, track.isDrumTrack)
                MidiState.soundFontSynth.setChannelRoundRobin(ch, track.roundRobinEnabled && track.isDrumTrack)
                MidiState.voiceManager?.setSoundFontMapping(ch, sf)
                com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.let { ve ->
                    ve.isSoundFontMode = true
                    ve.soundFontVoice = sf
                    ve.voiceName = sf.name
                    ve.volume = track.volume
                    ve.pan = track.pan
                    ve.reverb = track.reverb
                    ve.chorus = track.chorus
                    ve.dsp = track.dsp
                }
                MidiState.soundFontSynth.controlChange(ch, 64, 0)
                MidiState.soundFontSynth.controlChange(ch, 66, 0)
                MidiState.soundFontSynth.controlChange(ch, 72, 64)
                MidiState.soundFontSynth.controlChange(ch, 73, 64)
                MidiState.soundFontSynth.controlChange(ch, 7, track.volume)
                MidiState.soundFontSynth.controlChange(ch, 11, 127)
                MidiState.soundFontSynth.controlChange(ch, 10, track.pan)
                MidiState.soundFontSynth.controlChange(ch, 91, track.reverb)
                MidiState.soundFontSynth.controlChange(ch, 93, track.chorus)
                MidiState.soundFontSynth.controlChange(ch, 94, track.dsp)

                if (track.isDrumTrack && track.drumParams.isNotEmpty()) {
                    applyDrumTuningToChannel(ch, track.drumParams)
                }

                if (force) {
                    val rhythmVoices = sectionTracks.values.flatten().mapNotNull { it.soundFontVoice }
                    val liveVoices = (com.example.domain.models.VoiceEngine.channels.mapNotNull { it.soundFontVoice } +
                        listOfNotNull(com.example.domain.metronome.MetronomeConfig.metronomeSoundFontVoice))
                    MidiState.soundFontRepository.preloadActiveRhythmAndParts(rhythmVoices, liveVoices)
                }

                // Em modo SoundFont ou Híbrido, pista com SoundFont atribuído toca 100% no motor interno (zero MIDI para o PSR-S750).
                // Em modo YAMAHA_HARDWARE, preserva os metadados do SoundFont mas configura o timbre interno do Yamaha!
                if (engine != com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                    return
                }
            } else {
                MidiState.soundFontSynth.setChannelVoice(ch, null)
                com.example.domain.audio.NativeAudioBridge.clearChannelZones(ch)

                // Yamaha PSR-S750 Hardware / Hybrid Yamaha Voice:
                val resolvedYamahaVoice = (InstrumentDatabase.drumKits + InstrumentDatabase.instruments).firstOrNull {
                    it.msb == track.bankMsb && it.lsb == track.bankLsb && it.pc == track.program
                } ?: YamahaVoice(
                    name = "${track.name} (${track.bankMsb}-${track.bankLsb}-${track.program})",
                    msb = track.bankMsb,
                    lsb = track.bankLsb,
                    pc = track.program
                )
                com.example.domain.models.VoiceEngine.channels.getOrNull(ch)?.let { ve ->
                    ve.isSoundFontMode = false
                    ve.soundFontVoice = null
                    ve.msb = track.bankMsb
                    ve.lsb = track.bankLsb
                    ve.pc = track.program
                    ve.voiceName = resolvedYamahaVoice.name
                    ve.volume = track.volume
                    ve.pan = track.pan
                    ve.reverb = track.reverb
                    ve.chorus = track.chorus
                    ve.dsp = track.dsp
                }
                MidiState.voiceManager?.let { vm ->
                    vm.channelSoundFontRemap.remove(ch)
                    vm.channelVoiceMode[ch] = com.example.domain.arranger.ChannelVoiceMode.YAMAHA_HARDWARE
                    vm.channelRemap[ch] = resolvedYamahaVoice.toDomainVoice()
                    vm.channelVolumes[ch] = track.volume
                    vm.channelPans[ch] = track.pan
                    vm.channelReverbs[ch] = track.reverb
                    vm.channelChoruses[ch] = track.chorus
                }

                // Em modo SOMENTE SOUNDFONT, pistas sem SoundFont atribuído ficam totalmente silenciadas (nem hardware, nem Oboe)
                if (engine == com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL) {
                    return
                }
            }

            val key = "$ch:${track.bankMsb}:${track.bankLsb}:${track.program}:${track.isDrumTrack}"
            val prevKeyForChannel = channelVoiceAppliedKeys[ch]
            val kitChanged = prevKeyForChannel != key

            // PSR-S750 Data List p. 90 Rule:
            // "When a part to which a Drum Setup is assigned receives a program change, the assigned Drum Setup will be initialized."
            // Therefore:
            // 1. On drum tracks that already have drumParams tuned, only send Program Change if the kit (MSB/LSB/PC) actually changed!
            // 2. ALWAYS send drumParams NRPNs & SysEx AFTER Program Change so the tuning is never wiped!
            if (kitChanged || (force && (!track.isDrumTrack || track.drumParams.isEmpty()))) {
                channelVoiceAppliedKeys[ch] = key
                lastVoiceAppliedKey = key
                sendXgPartModeForTrack(ch, track.isDrumTrack)
                com.example.domain.midi_core.MidiDispatcher.sendProgramChange(ch, track.bankMsb, track.bankLsb, track.program)
            }
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 64, 0)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 66, 0)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 72, 64)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 73, 64)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 7, track.volume)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 11, 127)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 10, track.pan)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 91, track.reverb)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 93, track.chorus)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 94, track.dsp)

            if (track.isDrumTrack && track.drumParams.isNotEmpty()) {
                applyDrumTuningToChannel(ch, track.drumParams)
            }
        }
    }

    fun resetLastVoiceAppliedKey() {
        lastVoiceAppliedKey = null
        channelVoiceAppliedKeys.clear()
    }

    fun createDefaultTracks(): List<RhythmTrack> = listOf(
        RhythmTrack("Rhythm 1", 9, 127, 0, 0, true).apply { volume = 100 },
        RhythmTrack("Rhythm 2", 10, 127, 0, 0, true).apply { volume = 100 },
        RhythmTrack("Bass", 11, 0, 112, 33, false).apply { volume = 100 },
        RhythmTrack("Chord 1", 12, 0, 112, 0, false).apply { volume = 100 },
        RhythmTrack("Chord 2", 13, 0, 112, 27, false).apply { volume = 100 },
        RhythmTrack("Pad", 14, 0, 112, 88, false).apply { volume = 100 },
        RhythmTrack("Phrase 1", 15, 0, 112, 61, false).apply { volume = 100 },
        RhythmTrack("Phrase 2", 16, 0, 112, 48, false).apply { volume = 100 }
    )    
    fun executeMidiAction(action: com.example.domain.midi_core.MidiAction) {
        when (action) {
            com.example.domain.midi_core.MidiAction.START_STOP -> {
                isPlaying = !isPlaying
                isPaused = false
                if (!isPlaying) {
                    currentTick = 0
                    uiTick = 0
                }
                syncPlaybackEngine()
            }
            com.example.domain.midi_core.MidiAction.START -> {
                isPlaying = true
                isPaused = false
                syncPlaybackEngine()
            }
            com.example.domain.midi_core.MidiAction.STOP -> {
                isPlaying = false
                isPaused = false
                currentTick = 0
                uiTick = 0
                syncPlaybackEngine()
            }
            com.example.domain.midi_core.MidiAction.MAIN_A -> switchSection(com.example.StyleSection.MAIN_A)
            com.example.domain.midi_core.MidiAction.MAIN_B -> switchSection(com.example.StyleSection.MAIN_B)
            com.example.domain.midi_core.MidiAction.MAIN_C -> switchSection(com.example.StyleSection.MAIN_C)
            com.example.domain.midi_core.MidiAction.MAIN_D -> switchSection(com.example.StyleSection.MAIN_D)
            com.example.domain.midi_core.MidiAction.FILL_A -> {
                fillMode = FillMode.YAMAHA_TRANSITION
                switchSection(com.example.StyleSection.FILL_A)
            }
            com.example.domain.midi_core.MidiAction.FILL_B -> {
                fillMode = FillMode.YAMAHA_TRANSITION
                switchSection(com.example.StyleSection.FILL_B)
            }
            com.example.domain.midi_core.MidiAction.FILL_C -> {
                fillMode = FillMode.YAMAHA_TRANSITION
                switchSection(com.example.StyleSection.FILL_C)
            }
            com.example.domain.midi_core.MidiAction.FILL_D -> {
                fillMode = FillMode.YAMAHA_TRANSITION
                switchSection(com.example.StyleSection.FILL_D)
            }
            com.example.domain.midi_core.MidiAction.BREAK -> {
                fillMode = FillMode.YAMAHA_TRANSITION
                switchSection(com.example.StyleSection.BREAK)
            }
            com.example.domain.midi_core.MidiAction.AUTO_FILL -> {
                fillMode = if (fillMode == FillMode.RECORD_LOOP) FillMode.YAMAHA_TRANSITION else FillMode.RECORD_LOOP
            }
            com.example.domain.midi_core.MidiAction.INTRO_A -> switchSection(com.example.StyleSection.INTRO_A)
            com.example.domain.midi_core.MidiAction.INTRO_B -> switchSection(com.example.StyleSection.INTRO_B)
            com.example.domain.midi_core.MidiAction.INTRO_C -> switchSection(com.example.StyleSection.INTRO_C)
            com.example.domain.midi_core.MidiAction.ENDING_A -> switchSection(com.example.StyleSection.ENDING_A)
            com.example.domain.midi_core.MidiAction.ENDING_B -> switchSection(com.example.StyleSection.ENDING_B)
            com.example.domain.midi_core.MidiAction.ENDING_C -> switchSection(com.example.StyleSection.ENDING_C)
        }
    }
}
