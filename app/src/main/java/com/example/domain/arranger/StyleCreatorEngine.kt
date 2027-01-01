package com.example.domain.arranger

import com.example.MidiState
import com.example.RhythmTrack
import com.example.domain.casm.CasmPlaybackEngine
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.Chord
import com.example.domain.models.RTR
import com.example.domain.models.StyleSection
import java.util.concurrent.atomic.AtomicBoolean

class StyleCreatorEngine(
    private val state: ArrangerCoreState,
    private val ppq: Int = 1920
) {
    val casmEngine = CasmPlaybackEngine(state)
    val tracks: List<RhythmTrack> get() = com.example.MidiRhythmState.tracks
    val metronomeEnabled: Boolean get() = com.example.MidiRhythmState.metronomeEnabled
    val timeSigNumerator: Int get() = com.example.MidiRhythmState.timeSigNumerator
    val timeSigDenominator: Int get() = com.example.MidiRhythmState.timeSigDenominator
    val loopMeasures: Int get() = com.example.MidiRhythmState.measures
    val detectedChord: Chord? get() = com.example.MidiRhythmState.detectedChord
    val currentStyleCasm: com.example.domain.models.StyleCasm? get() = com.example.MidiRhythmState.currentStyle?.casm
    val section: StyleSection get() = when (com.example.MidiRhythmState.currentSection) {
        com.example.StyleSection.INTRO_A -> StyleSection.IntroA
        com.example.StyleSection.INTRO_B -> StyleSection.IntroB
        com.example.StyleSection.INTRO_C -> StyleSection.IntroC
        com.example.StyleSection.MAIN_A -> StyleSection.MainA
        com.example.StyleSection.MAIN_B -> StyleSection.MainB
        com.example.StyleSection.MAIN_C -> StyleSection.MainC
        com.example.StyleSection.MAIN_D -> StyleSection.MainD
        com.example.StyleSection.FILL_A -> StyleSection.FillInAA
        com.example.StyleSection.FILL_B -> StyleSection.FillInBB
        com.example.StyleSection.FILL_C -> StyleSection.FillInCC
        com.example.StyleSection.FILL_D -> StyleSection.FillInDD
        com.example.StyleSection.BREAK -> StyleSection.FillInBA
        com.example.StyleSection.ENDING_A -> StyleSection.EndingA
        com.example.StyleSection.ENDING_B -> StyleSection.EndingB
        com.example.StyleSection.ENDING_C -> StyleSection.EndingC
    }

    private val activePlayingNotes = ArrayList<PlayingNote>(64)
    private var isRunning = AtomicBoolean(false)
    private var clock: ArrangerClock? = null
    private var currentTick = 0
    private var lastUiUpdateNs = 0L
    private var lastSection = com.example.MidiRhythmState.currentSection
    private var lastChord: Chord? = null
    private var lastSyncedCasm: com.example.domain.models.StyleCasm? = null
    private var lastEngineConfigHash: Int = 0
    private val lastAppliedDrumPan = IntArray(128) { -1 }
    private val lastAppliedDrumCoarse = IntArray(128) { -1 }

    private fun computeEngineConfigHash(): Int {
        var h = com.example.MidiState.activeArrangerEngine.engineId
        h = 31 * h + com.example.MidiState.korgNttMode.modeId
        h = 31 * h + (if (com.example.MidiState.korgNttTablesEnabled) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.korgCloseVoicingEnabled) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.korgBassToLowest) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.korgWrapAroundEnabled) 1 else 0)
        h = 31 * h + com.example.MidiState.korgWrapAroundKey
        h = 31 * h + (if (com.example.MidiState.korgFullCv6Enabled) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.korgOctaveBassEnabled) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.ketronRiffModeEnabled) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.ketronBassToLowest) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.rolandCloseVoicingEnabled) 1 else 0)
        h = 31 * h + (if (com.example.MidiState.rolandBassInversionEnabled) 1 else 0)
        return h
    }

    fun onEngineOrRulesChanged(explicitChord: Chord? = null) {
        lastEngineConfigHash = computeEngineConfigHash()
        val chord = explicitChord ?: detectedChord ?: lastChord ?: Chord(0, com.example.domain.models.ChordType.Major)
        handleMidMeasureChordChange(chord, System.nanoTime())
    }

    data class PlayingNote(
        val channel: Int,
        val originalNote: Int,
        var note: Int,
        val velocity: Int,
        var absoluteOffTick: Long,
        val isDrum: Boolean,
        val overrideSourceRootKey: Int?,
        val overrideSourceChordType: com.example.domain.models.ChordType?,
        val noteLowLimit: Int = 0,
        val noteHighLimit: Int = 127,
        val highKey: Int = 7,
        val ntrCode: Int = 0,
        val nttCode: Int = 2
    )

    private fun resolveTrackNtr(ntrCode: Int): com.example.domain.models.NTR =
        if (ntrCode == 1) com.example.domain.models.NTR.ROOT_FIXED else com.example.domain.models.NTR.ROOT_TRANS

    private fun resolveTrackNtt(nttCode: Int, fallback: com.example.domain.models.NTT): com.example.domain.models.NTT =
        when (nttCode) {
            0 -> com.example.domain.models.NTT.BYPASS
            1 -> com.example.domain.models.NTT.MELODY
            2 -> com.example.domain.models.NTT.CHORD
            3 -> com.example.domain.models.NTT.BASS
            4 -> com.example.domain.models.NTT.MELODIC_MINOR
            5, 6 -> com.example.domain.models.NTT.HARMONIC_MINOR
            7 -> com.example.domain.models.NTT.HARMONIC_MINOR_5TH
            8 -> com.example.domain.models.NTT.NATURAL_MINOR
            9 -> com.example.domain.models.NTT.NATURAL_MINOR_5TH
            else -> fallback
        }

    fun updateTracks(newTracks: List<RhythmTrack>) {}

    private fun syncSectionVoicesAndDrumTuning() {
        state.timeSigNumerator = timeSigNumerator
        state.timeSigDenominator = timeSigDenominator
        java.util.Arrays.fill(lastAppliedDrumPan, -1)
        java.util.Arrays.fill(lastAppliedDrumCoarse, -1)
        tracks.forEach { track ->
            com.example.MidiRhythmState.applyTrackVoice(track, force = false)
        }
    }

    /**
     * Retrigger Rule (RTR) em tempo real durante o modo Arranger / StyleCreator:
     * Quando o usuário muda o acorde no meio do compasso, notas sustentadas de Pad/Chord/Bass
     * mudam imediatamente para o novo acorde sem esperar o próximo evento.
     */
    private fun handleMidMeasureChordChange(newChord: Chord, targetTimeNs: Long) {
        // Regras de transposição dos motores (CASM / NTT / RTR) são 100% bloqueadas durante a gravação
        // e só são aplicadas quando a gravação terminou E o Modo Arranjador está ativo!
        val isArrangerTranspositionActive = !com.example.MidiRhythmState.isRecording &&
            (com.example.MidiState.isArrangerMode || com.example.MidiState.currentTab == "arranger")
        if (!isArrangerTranspositionActive) {
            return
        }
        val retriggerEnabled = com.example.MidiState.leftHandBassWalkRetriggerEnabled
        synchronized(activePlayingNotes) {
            if (activePlayingNotes.isEmpty()) return
            val secName = section.name
            val toRemove = BooleanArray(activePlayingNotes.size)
            val needsRetrigger = BooleanArray(activePlayingNotes.size)
            val targetPitch = IntArray(activePlayingNotes.size)
            var affectedMelodicMask = 0

            // Fase 1: Calcula os novos pitches e envia NoteOff para todas as notas antigas que vão parar ou mudar,
            // sem alterar pNote.note das entradas ainda não visitadas!
            for (i in activePlayingNotes.indices) {
                val pNote = activePlayingNotes[i]
                targetPitch[i] = pNote.note
                if (pNote.isDrum) continue
                if (pNote.channel in 10..15) {
                    affectedMelodicMask = affectedMelodicMask or (1 shl pNote.channel)
                }

                val baseRule = casmEngine.resolveActiveRule(pNote.channel, secName, newChord)
                    ?: casmEngine.createDefaultRule(pNote.channel, secName)
                if (baseRule.retriggerRule == RTR.STOP && pNote.channel != 10 && pNote.nttCode != 3) {
                    if (pNote.note in 0..127) {
                        MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                    }
                    toRemove[i] = true
                    continue
                }
                val isMelodicCh = !pNote.isDrum && pNote.channel in 10..15
                val safeNtr = if (isMelodicCh && pNote.ntrCode == 1 && currentStyleCasm == null) {
                    com.example.domain.models.NTR.ROOT_TRANS
                } else {
                    resolveTrackNtr(pNote.ntrCode)
                }
                val safeNtt = if (isMelodicCh && pNote.nttCode == 0) {
                    if (pNote.channel == 10) com.example.domain.models.NTT.BASS else com.example.domain.models.NTT.CHORD
                } else {
                    resolveTrackNtt(pNote.nttCode, baseRule.ntt)
                }
                val rule = baseRule.copy(
                    ntr = safeNtr,
                    ntt = safeNtt,
                    isBassOn = (pNote.channel == 10 || pNote.nttCode == 3),
                    noteLowLimit = pNote.noteLowLimit,
                    noteHighLimit = pNote.noteHighLimit,
                    highKey = pNote.highKey,
                    lowZoneRule = if (currentStyleCasm == null) null else baseRule.lowZoneRule,
                    midZoneRule = if (currentStyleCasm == null) null else baseRule.midZoneRule,
                    highZoneRule = if (currentStyleCasm == null) null else baseRule.highZoneRule
                )

                val newTransposed = casmEngine.processNoteWithRule(
                    originalNote = pNote.originalNote,
                    rule = rule,
                    currentChord = newChord,
                    currentBassNote = newChord.bassKey,
                    overrideSourceRootKey = pNote.overrideSourceRootKey,
                    overrideSourceChordType = pNote.overrideSourceChordType
                )
                if (newTransposed !in 0..127) {
                    if (pNote.note in 0..127) {
                        MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                    }
                    toRemove[i] = true
                    continue
                }
                targetPitch[i] = newTransposed

                // Mesmo com retrigger desativado, corta notas que mudaram de altura para nunca gerar sustain sobre o novo acorde
                if (!retriggerEnabled) {
                    if (newTransposed != pNote.note) {
                        if (pNote.note in 0..127) {
                            MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                        }
                        toRemove[i] = true
                    }
                    continue
                }

                val curClockTick = state.currentTick.get().toLong()
                val remainingTicks = pNote.absoluteOffTick - curClockTick
                if (remainingTicks <= 160L) {
                    if (pNote.note in 0..127) {
                        MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                    }
                    toRemove[i] = true
                    continue
                }
                val isKorgStyleRetrigger = com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.KORG_PA &&
                    com.example.MidiState.korgMidMeasureRetriggerEnabled
                val isRolandSmoothHold = com.example.MidiState.activeArrangerEngine == com.example.ArrangerEngineType.ROLAND_G8 &&
                    com.example.MidiState.rolandCloseVoicingEnabled &&
                    newTransposed == pNote.note && pNote.channel in 11..13
                if (!isRolandSmoothHold && (newTransposed != pNote.note || isKorgStyleRetrigger || rule.retriggerRule == RTR.RETRIGGER || rule.retriggerRule == RTR.RETRIGGER_TO_ROOT)) {
                    if (pNote.note in 0..127) {
                        MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                    }
                    needsRetrigger[i] = true
                }
            }

            // Garante pedal Sustain/Sostenuto = 0 nos canais melódicos afetados
            for (ch in 10..15) {
                if ((affectedMelodicMask and (1 shl ch)) != 0) {
                    MidiDispatcher.sendControlChange(ch, 64, 0, targetTimeNs)
                    MidiDispatcher.sendControlChange(ch, 66, 0, targetTimeNs)
                }
            }

            // Fase 2: Deduplica (channel, targetPitch) e garante Baixo (CH 10) estritamente monofônico!
            val occupied = HashMap<Int, PlayingNote>(activePlayingNotes.size * 2)
            var bassSlotOccupied = false
            for (i in activePlayingNotes.indices) {
                if (toRemove[i] || needsRetrigger[i]) continue
                val pNote = activePlayingNotes[i]
                if (pNote.isDrum) continue
                val isBassCh = pNote.channel == 10
                val key = (pNote.channel shl 8) or (targetPitch[i] and 0xFF)
                val existing = occupied[key]
                if (existing != null || (isBassCh && bassSlotOccupied)) {
                    if (pNote.note in 0..127 && (isBassCh || pNote.note != targetPitch[i])) {
                        MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                    }
                    toRemove[i] = true
                } else {
                    occupied[key] = pNote
                    if (isBassCh) bassSlotOccupied = true
                }
            }
            for (i in activePlayingNotes.indices) {
                if (toRemove[i] || !needsRetrigger[i]) continue
                val pNote = activePlayingNotes[i]
                val isBassCh = pNote.channel == 10
                val newPitch = targetPitch[i]
                val key = (pNote.channel shl 8) or (newPitch and 0xFF)
                val existing = occupied[key]
                if (existing != null || (isBassCh && bassSlotOccupied)) {
                    toRemove[i] = true
                } else {
                    val retriggerVel = (pNote.velocity * 0.85f).toInt().coerceIn(1, 127)
                    MidiDispatcher.sendNoteOn(pNote.channel, newPitch, retriggerVel, targetTimeNs)
                    pNote.note = newPitch
                    occupied[key] = pNote
                    if (isBassCh) bassSlotOccupied = true
                }
            }
            for (i in activePlayingNotes.indices.reversed()) {
                if (toRemove[i]) {
                    activePlayingNotes.removeAt(i)
                }
            }

            // Fase 3: Limpa qualquer nota órfã que tenha ficado pendente no hardware/SF2 após troca de acorde
            for (ch in 10..15) {
                if ((affectedMelodicMask and (1 shl ch)) != 0) {
                    com.example.MidiState.safetyManager.releaseOrphanedNotesOnChannel(
                        channel = ch,
                        keepNotes = { n -> occupied.containsKey((ch shl 8) or (n and 0xFF)) },
                        timestampNs = targetTimeNs
                    )
                }
            }
        }
    }

    fun start() {
        if (isRunning.getAndSet(true)) return
        currentTick = 0
        state.currentTick.set(0)
        lastUiUpdateNs = 0L
        lastSection = com.example.MidiRhythmState.currentSection
        lastChord = detectedChord
        com.example.MidiRhythmState.pendingSectionTickReset = false
        com.example.MidiRhythmState.currentTick = 0
        com.example.MidiRhythmState.lastTickWallNs = System.nanoTime()
        com.example.MidiRhythmState.uiTick = 0
        state.bpm = com.example.MidiRhythmState.bpm
        state.timeSigNumerator = timeSigNumerator
        state.timeSigDenominator = timeSigDenominator
        com.example.MidiState.soundFontSynth.resetDrumRoundRobin()
        synchronized(activePlayingNotes) {
            activePlayingNotes.clear()
        }

        // Preload active rhythm soundfonts + live performance parts to guarantee immediate zero-latency playback
        val rhythmVoices = com.example.MidiRhythmState.sectionTracks.values.flatten().mapNotNull { it.soundFontVoice }
        val liveVoices = (com.example.domain.models.VoiceEngine.channels.mapNotNull { it.soundFontVoice } +
            listOfNotNull(com.example.domain.metronome.MetronomeConfig.metronomeSoundFontVoice))
        com.example.MidiState.soundFontRepository.preloadActiveRhythmAndParts(rhythmVoices, liveVoices)

        // Apply each track's voice and drum tuning in strict PSR-S750 order (Part Mode -> PC -> NRPN/SysEx)
        for (i in 0..15) {
            MidiDispatcher.sendControlChange(i, 64, 0, 0L)
            MidiDispatcher.sendControlChange(i, 66, 0, 0L)
            MidiDispatcher.sendControlChange(i, 123, 0, 0L)
        }
        tracks.forEach { track ->
            com.example.MidiRhythmState.applyTrackVoice(track, force = false)
        }
        Thread.sleep(20)

        clock = ArrangerClock(state, ppq, ::onTick)
        clock?.start()
    }

    private var pendingMetronomeOffTick = -1
    private var pendingMetronomeNote = -1

    fun stop() {
        isRunning.set(false)
        clock?.stop()
        clock = null
        if (pendingMetronomeNote != -1) {
            MidiDispatcher.sendNoteOff(com.example.domain.metronome.MetronomeConfig.channel, pendingMetronomeNote, 0, 0L)
            pendingMetronomeNote = -1
        }
        synchronized(activePlayingNotes) {
            activePlayingNotes.forEach {
                MidiDispatcher.sendNoteOff(it.channel, it.note, 0, System.nanoTime())
            }
            activePlayingNotes.clear()
        }
        for (i in 0..15) {
            MidiDispatcher.sendControlChange(i, 64, 0, 0L)
            MidiDispatcher.sendControlChange(i, 66, 0, 0L)
            MidiDispatcher.sendControlChange(i, 123, 0, 0L)
        }
    }

    fun cancelActivePlayingNoteForLiveInput(channel: Int, note: Int) {
        val nowNs = System.nanoTime()
        synchronized(activePlayingNotes) {
            for (i in activePlayingNotes.indices.reversed()) {
                val pNote = activePlayingNotes[i]
                if (pNote.channel == channel && (pNote.note == note || pNote.originalNote == note)) {
                    // Desliga explicitamente a voz antiga do sequenciador antes de removê-la da lista,
                    // garantindo que nenhuma nota fique presa (como sustain travado) se o monitoramento ao vivo filtrar ou empilhar vozes!
                    MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, nowNs)
                    activePlayingNotes.removeAt(i)
                }
            }
        }
    }

    fun isNoteActivelyPlayingFromSequencer(channel: Int, note: Int): Boolean {
        synchronized(activePlayingNotes) {
            for (i in 0 until activePlayingNotes.size) {
                val pNote = activePlayingNotes[i]
                if (pNote.channel == channel && (pNote.note == note || pNote.originalNote == note)) {
                    return true
                }
            }
        }
        return false
    }

    private fun onTick(clockTick: Int, targetTimeNs: Long) {
        // IMPORTANTE: ArrangerClock já incrementa `state.currentTick` atomicamente via `getAndIncrement()`
        // antes de chamar `onTick(clockTick, targetTimeNs)`. NUNCA chame `state.currentTick.set(clockTick)` aqui,
        // pois isso desfaz o incremento do relógio e trava `clockTick` em 0 (impedindo o envio de NoteOff)!
        val activeSec = com.example.MidiRhythmState.currentSection
        if (activeSec != lastSection || com.example.MidiRhythmState.pendingSectionTickReset) {
            lastSection = activeSec
            com.example.MidiRhythmState.pendingSectionTickReset = false
            currentTick = 0
            com.example.MidiRhythmState.currentTick = 0
            com.example.MidiRhythmState.postUiTickThreadSafe(0)
            synchronized(activePlayingNotes) {
                for (i in activePlayingNotes.indices.reversed()) {
                    val pNote = activePlayingNotes[i]
                    MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                }
                activePlayingNotes.clear()
            }
            for (ch in 8..15) {
                MidiDispatcher.sendControlChange(ch, 64, 0, targetTimeNs)
                MidiDispatcher.sendControlChange(ch, 66, 0, targetTimeNs)
            }
            syncSectionVoicesAndDrumTuning()
        }

        val totalTicks = maxOf(1, loopMeasures * timeSigNumerator * ((ppq * 4) / timeSigDenominator))
        com.example.MidiRhythmState.lastTickWallNs = targetTimeNs

        if (pendingMetronomeNote != -1 && currentTick >= pendingMetronomeOffTick) {
            MidiDispatcher.sendNoteOff(com.example.domain.metronome.MetronomeConfig.channel, pendingMetronomeNote, 0, targetTimeNs)
            pendingMetronomeNote = -1
        }

        synchronized(activePlayingNotes) {
            if (activePlayingNotes.isNotEmpty()) {
                for (i in activePlayingNotes.indices.reversed()) {
                    val pNote = activePlayingNotes[i]
                    if (pNote.absoluteOffTick <= clockTick) {
                        // Sempre envia NoteOff para notas iniciadas pelo sequenciador quando atingem absoluteOffTick
                        // (qualquer sobreposição com entrada ao vivo já foi encerrada em cancelActivePlayingNoteForLiveInput)
                        MidiDispatcher.sendNoteOff(pNote.channel, pNote.note, 0, targetTimeNs)
                        activePlayingNotes.removeAt(i)
                    }
                }
            }
        }

        // Update CASM Engine ONLY when the loaded style reference actually changed (never 3,840x/sec!)
        val styleCasm = currentStyleCasm
        if (styleCasm !== lastSyncedCasm) {
            lastSyncedCasm = styleCasm
            casmEngine.updateStyle(styleCasm?.sections ?: emptyList())
        }

        // Check mid-measure chord change OR arranger engine/rule switch and apply Retrigger Rule (RTR)
        val curChord = detectedChord
        val engHash = computeEngineConfigHash()
        val engineChanged = (engHash != lastEngineConfigHash)
        if (engineChanged) {
            lastEngineConfigHash = engHash
        }
        if (curChord != null && (curChord != lastChord || engineChanged)) {
            lastChord = curChord
            handleMidMeasureChordChange(curChord, targetTimeNs)
        }

        val ticksPerBeat = (ppq * 4) / timeSigDenominator
        val isMetronomeOn = metronomeEnabled || com.example.domain.metronome.MetronomeConfig.enabled
        if (isMetronomeOn) {
            val metroSub = com.example.domain.metronome.MetronomeConfig.subdivision
            val subTicks = when (metroSub) {
                com.example.domain.metronome.MetronomeSubdivision.BEAT_ONLY -> ticksPerBeat
                com.example.domain.metronome.MetronomeSubdivision.EIGHTH_NOTES -> ticksPerBeat / 2
                com.example.domain.metronome.MetronomeSubdivision.SIXTEENTH_NOTES -> ticksPerBeat / 4
                com.example.domain.metronome.MetronomeSubdivision.TRIPLET_SWING -> ticksPerBeat / 3
            }
            if (subTicks > 0 && currentTick % subTicks == 0) {
                val isMeasureStart = (currentTick % (timeSigNumerator * ticksPerBeat)) == 0
                val isBeatStart = (currentTick % ticksPerBeat) == 0

                val note = if (isMeasureStart) {
                    com.example.domain.metronome.MetronomeConfig.downbeatNote
                } else {
                    com.example.domain.metronome.MetronomeConfig.upbeatNote
                }

                val vel = when {
                    isMeasureStart -> com.example.domain.metronome.MetronomeConfig.accentVelocity
                    isBeatStart -> com.example.domain.metronome.MetronomeConfig.normalVelocity
                    else -> (com.example.domain.metronome.MetronomeConfig.normalVelocity * 0.70f).toInt().coerceAtLeast(30)
                }

                val ch = com.example.domain.metronome.MetronomeConfig.channel
                MidiDispatcher.sendControlChange(ch, 7, com.example.domain.metronome.MetronomeConfig.volume, targetTimeNs)
                MidiDispatcher.sendControlChange(ch, 11, 127, targetTimeNs)
                MidiDispatcher.sendNoteOn(ch, note, vel, targetTimeNs)

                pendingMetronomeNote = note
                pendingMetronomeOffTick = currentTick + (subTicks / 2).coerceIn(1, 240)
            }
        }

        val trackList = tracks
        val isRecActive = com.example.MidiRhythmState.isRecording
        val isArrangerTranspositionMode = !isRecActive &&
            (com.example.MidiState.isArrangerMode || com.example.MidiState.currentTab == "arranger")
        val selectedTrackIdx = com.example.MidiRhythmState.selectedTrackIndex
        val overrideRhCh = com.example.domain.midi.GlobalMidiRouter.overrideRightHandChannel
        for (tIdx in 0 until trackList.size) {
            val track = trackList[tIdx]
            if (!track.isMuted) {
                val ccs = track.getCCsAt(currentTick)
                if (ccs != null && ccs.isNotEmpty()) {
                    var pitchLsb = 0
                    var pitchMsb = -1
                    for (i in 0 until ccs.size) {
                        val cc = ccs[i]
                        val chIdx = (track.channel - 1).coerceIn(0, 15)
                        when {
                            cc.cc == 128 -> MidiDispatcher.sendChannelPressure(chIdx, cc.value, targetTimeNs)
                            cc.cc == 129 -> pitchLsb = cc.value
                            cc.cc == 130 -> {
                                pitchMsb = cc.value
                                if (!track.isDrumTrack) {
                                    MidiDispatcher.sendPitchBend(chIdx, pitchLsb, pitchMsb, targetTimeNs)
                                }
                            }
                            cc.cc == 64 || cc.cc == 66 -> {
                                // Nunca trava pedal Sustain/Sostenuto nas tracks de ritmo (8..15) — duração é controlada por NoteOn/NoteOff!
                                MidiDispatcher.sendControlChange(chIdx, cc.cc, 0, targetTimeNs)
                            }
                            cc.cc == 72 && chIdx in 8..15 -> {
                                MidiDispatcher.sendControlChange(chIdx, 72, cc.value.coerceAtMost(64), targetTimeNs)
                            }
                            cc.cc < 128 -> MidiDispatcher.sendControlChange(chIdx, cc.cc, cc.value, targetTimeNs)
                        }
                    }
                }

                val isRecTrack = isRecActive && (tIdx == selectedTrackIdx || track.channel - 1 == overrideRhCh)

                val notes = track.getNotesAt(currentTick)
                if (notes != null && notes.isNotEmpty()) {
                    val isDrum = track.isDrumTrack || (track.channel - 1 == 9) || (track.channel - 1 == 8)
                    val wallNowForRecGuard = System.nanoTime()
                    for (i in 0 until notes.size) {
                        val note = notes[i]
                        // Enquanto uma nota estiver sendo segurada pelo usuário no passe ATUAL (elapsedTicks < totalTicks / 2),
                        // o monitoramento ao vivo já está soando essa nota diretamente do Note-On e só encerrará no Note-Off real.
                        // Porém, se a nota já deu a volta completa no loop (elapsedTicks >= totalTicks - 20), finaliza a flag
                        // e reproduz normalmente na repetição do loop!
                        val elapsedTicksSinceOn = clockTick - note.rawOnTick
                        val ageNs = kotlin.math.abs(wallNowForRecGuard - note.timestampNs)
                        if (note.isBeingRecorded) {
                            if (isRecActive && !isDrum && elapsedTicksSinceOn in 0 until (totalTicks - 20) && ageNs < 3_500_000_000L) {
                                // Apenas evita eco duplicado enquanto o usuário segura a tecla ao vivo, sem inflar durationTicks!
                                continue
                            } else {
                                note.isBeingRecorded = false
                            }
                        }
                        if (isRecTrack && elapsedTicksSinceOn < (totalTicks / 2) && ageNs < 450_000_000L) {
                            continue
                        }
                        // Se o músico está segurando exatamente essa nota ao vivo na pista em gravação, não dispara eco duplicado do sequenciador
                        if (isRecTrack && !isDrum && com.example.MidiRhythmState.isPitchCurrentlyHeldLive(note.note)) {
                            continue
                        }

                        val varIdx = when (com.example.MidiRhythmState.currentSection) {
                            com.example.StyleSection.MAIN_A, com.example.StyleSection.INTRO_A, com.example.StyleSection.ENDING_A, com.example.StyleSection.FILL_A -> 0
                            com.example.StyleSection.MAIN_B, com.example.StyleSection.INTRO_B, com.example.StyleSection.ENDING_B, com.example.StyleSection.FILL_B, com.example.StyleSection.BREAK -> 1
                            com.example.StyleSection.MAIN_C, com.example.StyleSection.INTRO_C, com.example.StyleSection.ENDING_C, com.example.StyleSection.FILL_C -> 2
                            com.example.StyleSection.MAIN_D, com.example.StyleSection.FILL_D -> 3
                        }
                        val finalVel = if (isArrangerTranspositionMode && com.example.MidiState.styleLoudnessNormalization) {
                            com.example.domain.audio.NativeAudioBridge.scaleVariationVelocity(note.velocity, varIdx)
                        } else {
                            note.velocity.coerceIn(1, 127)
                        }
                        var finalNote = note.note
                        val trackSourceChord = track.sourceRoot ?: Chord(0, com.example.domain.models.ChordType.Major7)
                        val effLowLimit = track.effectiveNoteLowLimit()
                        val effHighLimit = track.effectiveNoteHighLimit()

                        // Separação estrita Yamaha Style Creator / One Man Band 10 & 11:
                        // 1. Durante a GRAVAÇÃO (isRecording == true) ou no Modo Criador sem Arranger ativo:
                        //    Sequenciador 100% Raw MIDI Linear (Zero CASM, Zero NTT, Zero RTR, Zero transposição dos motores).
                        // 2. Fora da gravação E em Modo Arranjador (isArrangerTranspositionMode == true):
                        //    Aplica as regras de transposição do motor selecionado conforme o acorde reconhecido.
                        if (!isDrum) {
                            if (!isArrangerTranspositionMode) {
                                finalNote = (note.note + note.pitchOffset).coerceIn(0, 127)
                            } else {
                                val activeChord = detectedChord ?: trackSourceChord
                                val baseRule = casmEngine.resolveActiveRule(track.channel - 1, section.name, activeChord)
                                    ?: casmEngine.createDefaultRule(track.channel - 1, section.name)
                                val isMelodicCreatorCh = (track.channel in 11..16)
                                val safeNtr = if (isMelodicCreatorCh && track.ntr == 1 && currentStyleCasm == null) {
                                    com.example.domain.models.NTR.ROOT_TRANS
                                } else {
                                    resolveTrackNtr(track.ntr)
                                }
                                val safeNtt = if (isMelodicCreatorCh && track.ntt == 0) {
                                    if (track.channel == 11) com.example.domain.models.NTT.BASS else com.example.domain.models.NTT.CHORD
                                } else {
                                    resolveTrackNtt(track.ntt, baseRule.ntt)
                                }
                                val rule = baseRule.copy(
                                    ntr = safeNtr,
                                    ntt = safeNtt,
                                    isBassOn = (track.channel == 11 || track.ntt == 3),
                                    noteLowLimit = effLowLimit,
                                    noteHighLimit = effHighLimit,
                                    highKey = track.highKey,
                                    lowZoneRule = if (currentStyleCasm == null) null else baseRule.lowZoneRule,
                                    midZoneRule = if (currentStyleCasm == null) null else baseRule.midZoneRule,
                                    highZoneRule = if (currentStyleCasm == null) null else baseRule.highZoneRule
                                )
                                finalNote = casmEngine.processNoteWithRule(
                                    originalNote = (note.note + note.pitchOffset).coerceIn(0, 127),
                                    rule = rule,
                                    currentChord = activeChord,
                                    currentBassNote = activeChord.bassKey,
                                    overrideSourceRootKey = trackSourceChord.rootKey,
                                    overrideSourceChordType = trackSourceChord.type
                                )
                            }
                        }

                        val targetCh = track.channel - 1
                        if (isDrum) {
                            val safeDrumKey = finalNote.coerceIn(0, 127)
                            val baseParams = track.drumParams[safeDrumKey]
                                ?: com.example.MidiState.liveDrumParams[safeDrumKey]
                            val baseCoarse = baseParams?.pitchCoarse ?: 64
                            val baseFine = baseParams?.pitchFine ?: 64
                            val baseLevel = baseParams?.level ?: 127
                            val basePan = baseParams?.pan ?: 64
                            val baseRev = baseParams?.reverb ?: 0
                            val baseCho = baseParams?.chorus ?: 0
                            val effCoarse = (baseCoarse + note.pitchOffset).coerceIn(0, 127)
                            val effPan = if (note.panOverride in 0..127) note.panOverride else basePan

                            val hasHitOverride = note.panOverride in 0..127 || note.pitchOffset != 0
                            val panChangedFromPrev = lastAppliedDrumPan[safeDrumKey] != -1 && lastAppliedDrumPan[safeDrumKey] != effPan
                            val coarseChangedFromPrev = lastAppliedDrumCoarse[safeDrumKey] != -1 && lastAppliedDrumCoarse[safeDrumKey] != effCoarse

                            if (hasHitOverride || panChangedFromPrev || coarseChangedFromPrev) {
                                com.example.domain.audio.NativeAudioBridge.setDrumKeyTuning(
                                    note = safeDrumKey,
                                    pitchCoarse = effCoarse,
                                    pitchFine = baseFine,
                                    level = baseLevel,
                                    pan = effPan,
                                    reverb = baseRev,
                                    chorus = baseCho
                                )
                                if (hasHitOverride || panChangedFromPrev) {
                                    MidiDispatcher.sendControlChange(targetCh, 99, 28, targetTimeNs)
                                    MidiDispatcher.sendControlChange(targetCh, 98, safeDrumKey, targetTimeNs)
                                    MidiDispatcher.sendControlChange(targetCh, 6, effPan and 0x7F, targetTimeNs)
                                }
                                if (hasHitOverride || coarseChangedFromPrev) {
                                    MidiDispatcher.sendControlChange(targetCh, 99, 24, targetTimeNs)
                                    MidiDispatcher.sendControlChange(targetCh, 98, safeDrumKey, targetTimeNs)
                                    MidiDispatcher.sendControlChange(targetCh, 6, effCoarse and 0x7F, targetTimeNs)
                                }
                                lastAppliedDrumPan[safeDrumKey] = effPan
                                lastAppliedDrumCoarse[safeDrumKey] = effCoarse
                            }
                        }

                        val preservedDuration = (if (note.durationTicks > 0) note.durationTicks else note.rawDurationTicks).coerceIn(1, totalTicks)
                        val absOffTick = (clockTick + preservedDuration).toLong()
                        synchronized(activePlayingNotes) {
                            for (k in activePlayingNotes.indices.reversed()) {
                                val existing = activePlayingNotes[k]
                                // Baixo (CH 10 / MIDI CH 11) é estritamente monofônico: corta qualquer nota anterior antes do novo ataque
                                if (existing.channel == targetCh && (targetCh == 10 || existing.note == finalNote)) {
                                    MidiDispatcher.sendNoteOff(existing.channel, existing.note, 0, targetTimeNs)
                                    activePlayingNotes.removeAt(k)
                                }
                            }
                            if (activePlayingNotes.size >= 256) {
                                val oldest = activePlayingNotes.removeAt(0)
                                MidiDispatcher.sendNoteOff(oldest.channel, oldest.note, 0, targetTimeNs)
                            }
                            MidiDispatcher.sendNoteOn(targetCh, finalNote, finalVel, targetTimeNs)
                            activePlayingNotes.add(
                                PlayingNote(
                                    channel = targetCh,
                                    originalNote = note.note,
                                    note = finalNote,
                                    velocity = finalVel,
                                    absoluteOffTick = absOffTick,
                                    isDrum = isDrum,
                                    overrideSourceRootKey = trackSourceChord.rootKey,
                                    overrideSourceChordType = trackSourceChord.type,
                                    noteLowLimit = effLowLimit,
                                    noteHighLimit = effHighLimit,
                                    highKey = track.highKey,
                                    ntrCode = track.ntr,
                                    nttCode = track.ntt
                                )
                            )
                        }
                    }
                }
            }
        }

        val isMeasureEnd = (currentTick + 1) >= totalTicks
        val shouldAutoReturn = (com.example.MidiRhythmState.fillMode == com.example.MidiRhythmState.FillMode.YAMAHA_TRANSITION ||
            com.example.MidiState.isArrangerMode) && !com.example.MidiRhythmState.isRecording
        if (isMeasureEnd && shouldAutoReturn) {
            val curSec = com.example.MidiRhythmState.currentSection
            val nextSection: com.example.StyleSection? = when (curSec) {
                com.example.StyleSection.FILL_A -> com.example.StyleSection.MAIN_A
                com.example.StyleSection.FILL_B -> com.example.StyleSection.MAIN_B
                com.example.StyleSection.FILL_C -> com.example.StyleSection.MAIN_C
                com.example.StyleSection.FILL_D -> com.example.StyleSection.MAIN_D
                com.example.StyleSection.BREAK -> com.example.StyleSection.MAIN_A
                com.example.StyleSection.INTRO_A -> com.example.StyleSection.MAIN_A
                com.example.StyleSection.INTRO_B -> com.example.StyleSection.MAIN_B
                com.example.StyleSection.INTRO_C -> com.example.StyleSection.MAIN_C
                com.example.StyleSection.ENDING_A,
                com.example.StyleSection.ENDING_B,
                com.example.StyleSection.ENDING_C -> null
                else -> null
            }

            if (nextSection != null) {
                currentTick = 0
                lastSection = nextSection
                com.example.MidiRhythmState.switchSectionThreadSafe(nextSection)
                com.example.MidiRhythmState.pendingSectionTickReset = false
                syncSectionVoicesAndDrumTuning()
                return
            } else if (curSec == com.example.StyleSection.ENDING_A ||
                curSec == com.example.StyleSection.ENDING_B ||
                curSec == com.example.StyleSection.ENDING_C
            ) {
                stop()
                com.example.MidiRhythmState.setPlayingThreadSafe(false)
                return
            }
        }

        if (isMeasureEnd) {
            for (ch in 8..15) {
                MidiDispatcher.sendControlChange(ch, 64, 0, targetTimeNs)
                MidiDispatcher.sendControlChange(ch, 66, 0, targetTimeNs)
            }
        }
        currentTick = (currentTick + 1) % totalTicks
        com.example.MidiRhythmState.currentTick = currentTick
        val nowNs = targetTimeNs
        if (nowNs - lastUiUpdateNs >= 50_000_000L && MidiState.currentTab == "creator") {
            lastUiUpdateNs = nowNs
            com.example.MidiRhythmState.postUiTickThreadSafe(currentTick)
        }
    }
}
