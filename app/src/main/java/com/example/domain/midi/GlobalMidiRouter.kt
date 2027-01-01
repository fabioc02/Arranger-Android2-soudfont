package com.example.domain.midi

import com.example.MidiState
import com.example.domain.audio.NativeAudioBridge
import com.example.domain.models.Chord
import com.example.domain.models.ChordFingeringMode
import com.example.domain.models.ChordType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object GlobalMidiRouter {
    /**
     * For hardware workstations like the Yamaha PSR-S750, Local Control is ON, so the keyboard
     * generates sound natively. Automatic MIDI echo to output produces double notes, comb filtering,
     * and phase distortion. Therefore, live MIDI echo is disabled by default.
     */
    var enableLiveMidiEcho: Boolean = false

    var overrideRightHandChannel: Int? = null

    private val isStarted = AtomicBoolean(false)

    @Volatile
    var chordLockedUntilAllReleased: Boolean = false

    // 22ms per-target-channel, per-note anti-duplicate guard:
    // Prevents comb-filtering / phaser when a physical keyboard transmits simultaneous NoteOn events
    // on multiple MIDI channels (e.g. Ch 1 + Ch 2/3) for a single physical key press.
    private val lastLiveNoteOnNs = Array(18) { LongArray(128) }

    // Rastreia notas de harmonia automática geradas para cada nota da melodia na mão direita (Right 1)
    private val activeHarmonyNotes = ConcurrentHashMap<Int, List<Int>>()

    // Rastreia a nota transposta por totalSemitoneShift para cada ((canal shl 8) or notaOriginal) — zero Pair boxing!
    private val activeShiftedNotes = ConcurrentHashMap<Int, Int>()

    private fun packShiftKey(ch: Int, rawNote: Int): Int = ((ch and 0xFF) shl 8) or (rawNote and 0xFF)

    // Rastreia a nota de baixo monofônica (nota mais grave da mão esquerda) para canais em modo Bass/Split (OMB 11.0)
    private val activeBassSplitNotePerChannel = ConcurrentHashMap<Int, Int>()

    // Rastreia as teclas físicas atualmente pressionadas na mão esquerda e as notas sustentadas pelo Left Hold
    private val activeLeftPhysicalKeys = ConcurrentHashMap.newKeySet<Int>()
    private val latchedLeftNotesPerChannel = ConcurrentHashMap<Int, MutableSet<Int>>()
    @Volatile
    private var lastLeftHoldOnsetNs: Long = 0L

    // Filtra ecos multi-canal simultâneos vindos do teclado físico (ex: PSR-S750 transmitindo Ch 1 + Ch 2/3 para a mesma tecla)
    private val activePhysicalKeyChannel = IntArray(128) { -1 }
    private val activePhysicalKeyChannelMask = IntArray(128)
    private val activePhysicalKeyOnsetNs = LongArray(128)
    // Rastreia (canal shl 8) or notaMonitorada para cada tecla física durante gravação/edição no Criador
    private val activeCreatorMonitoredNotes = IntArray(128) { -1 }

    private fun getMultiVoiceSlotChannel(slotIdx: Int): Int = when (slotIdx) {
        0 -> com.example.domain.models.VoiceEngine.CH_RIGHT1
        1 -> com.example.domain.models.VoiceEngine.CH_RIGHT2
        2 -> com.example.domain.models.VoiceEngine.CH_LEFT
        else -> com.example.domain.models.VoiceEngine.CH_RIGHT3
    }

    private fun getMultiVoiceSlotAssignment(slotIdx: Int): Int = when (slotIdx) {
        0 -> MidiState.voice1Assignment
        1 -> MidiState.voice2Assignment
        2 -> {
            val raw = MidiState.voice3Assignment
            val leftVe = com.example.domain.models.VoiceEngine.channels.getOrNull(com.example.domain.models.VoiceEngine.CH_LEFT)
            if (MidiState.isLeftSplitEnabled && leftVe?.isEnabled == true && raw != 1 && raw != 2) 1 else raw
        }
        else -> MidiState.voice4Assignment
    }

    private fun getMultiVoiceSlotModeId(slotIdx: Int): Int = when (slotIdx) {
        0 -> MidiState.voice1ModeId
        1 -> MidiState.voice2ModeId
        2 -> MidiState.voice3ModeId
        else -> MidiState.voice4ModeId
    }

    private fun isThreeAdjacentSemitones(notes: Collection<Int>): Boolean {
        if (MidiState.threeAdjacentTriggerMode == com.example.ThreeAdjacentNotesMode.OFF) return false
        val distinctSorted = notes.distinct().sorted()
        if (distinctSorted.size != 3) return false
        return (distinctSorted[1] == distinctSorted[0] + 1) && (distinctSorted[2] == distinctSorted[0] + 2)
    }

    private fun updateBassSplitVoices(
        leftHandNotes: List<Int>,
        velocity: Int,
        isNoteOffEvent: Boolean = false,
        triggerNote: Int? = null
    ) {
        if (isThreeAdjacentSemitones(leftHandNotes)) return
        val lowestNote = leftHandNotes.minOrNull()
        val activeBassTarget = if (!isNoteOffEvent && chordLockedUntilAllReleased && triggerNote != null) {
            triggerNote
        } else {
            lowestNote
        }
        for (slotIdx in 0..3) {
            val ch = getMultiVoiceSlotChannel(slotIdx)
            val assign = getMultiVoiceSlotAssignment(slotIdx)
            if (assign != 2 || !MidiState.isLeftSplitEnabled) {
                activeBassSplitNotePerChannel.remove(ch)?.let { prev ->
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                }
                continue
            }
            val veState = com.example.domain.models.VoiceEngine.channels.getOrNull(ch)
            if (veState?.isEnabled != true) {
                activeBassSplitNotePerChannel.remove(ch)?.let { prev ->
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                }
                continue
            }
            val slotSf = veState.takeIf { it.isSoundFontMode }?.soundFontVoice
                ?: com.example.MidiState.voiceManager?.takeIf { it.isChannelSoundFont(ch) }?.channelSoundFontRemap?.get(ch)
            if (slotSf != null && MidiState.soundFontSynth.getChannelVoice(ch)?.id != slotSf.id) {
                MidiState.soundFontSynth.setChannelVoice(ch, slotSf)
            }
            if (activeBassTarget == null) {
                activeBassSplitNotePerChannel.remove(ch)?.let { prev ->
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                }
            } else {
                val shifted = activeBassTarget.coerceIn(0, 127)
                val prev = activeBassSplitNotePerChannel[ch]
                if (isNoteOffEvent) {
                    val releasedShifted = triggerNote?.coerceIn(0, 127)
                    if (prev != null && (prev != shifted || prev == releasedShifted)) {
                        activeBassSplitNotePerChannel.remove(ch)
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                    }
                } else if (prev != shifted) {
                    if (prev != null) {
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                    }
                    activeBassSplitNotePerChannel[ch] = shifted
                    val curvedVel = MidiState.applyTouchVelocityCurve(velocity)
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOn(ch, shifted, curvedVel)
                }
            }
        }
    }

    // Agendador de Debounce Anti-Glitch de 45ms para reconhecimento de acordes na mão esquerda
    private val chordDebounceScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "OMB11-RouterChordDebounce").apply { isDaemon = true }
    }
    @Volatile
    private var pendingRouterChordFuture: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile
    private var lastRouterConfirmedNotes: Set<Int> = emptySet()

    private fun scheduleRouterChordDetection(isFullKeyboardMode: Boolean) {
        val initialNotes = com.example.MidiRhythmState.getActiveArrangerNotesSnapshot()
        if (isThreeAdjacentSemitones(initialNotes)) {
            pendingRouterChordFuture?.cancel(false)
            return
        }
        val canEvaluate = if (isFullKeyboardMode) {
            initialNotes.size >= 3
        } else {
            !chordLockedUntilAllReleased && initialNotes.isNotEmpty()
        }
        if (!canEvaluate) return

        pendingRouterChordFuture?.cancel(false)
        pendingRouterChordFuture = chordDebounceScheduler.schedule({
            // Se a aba principal do Arranjador estiver ativa, o ChordDetectorCore do ArrangerEngine
            // já é a única fonte de verdade para avaliação de acordes (com ou sem ritmo tocando).
            if (MidiState.currentTab == "arranger" && !com.example.MidiRhythmState.showStyleCreator) {
                return@schedule
            }
            val snapshot = com.example.MidiRhythmState.getActiveArrangerNotesSnapshot()
            if (isThreeAdjacentSemitones(snapshot)) return@schedule
            val stillValid = if (isFullKeyboardMode) {
                snapshot.size >= 3
            } else {
                !chordLockedUntilAllReleased && snapshot.isNotEmpty()
            }
            if (stillValid) {
                val rawChord = com.example.ArrangerEngine.detectChord(
                    snapshot,
                    MidiState.chordFingeringMode
                )
                if (rawChord != null) {
                    val useLowestBass = MidiState.chordFingeringMode == ChordFingeringMode.FINGERED_ON_BASS ||
                        MidiState.korgBassToLowest ||
                        MidiState.ketronBassToLowest ||
                        MidiState.rolandBassInversionEnabled
                    val normalizedChord = if (useLowestBass) {
                        rawChord
                    } else {
                        rawChord.copy(bassKey = rawChord.rootKey)
                    }
                    lastRouterConfirmedNotes = snapshot.toSet()
                    com.example.MidiRhythmState.updateDetectedChordThreadSafe(normalizedChord)
                }
            }
        }, 45L, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun canTriggerLiveNoteOn(targetCh: Int, note: Int, nowNs: Long): Boolean {
        val ch = targetCh.coerceIn(0, 17)
        val n = note.coerceIn(0, 127)
        if (kotlin.math.abs(nowNs - lastLiveNoteOnNs[ch][n]) < 22_000_000L) {
            return false
        }
        lastLiveNoteOnNs[ch][n] = nowNs
        return true
    }

    // Agendador dedicado para Efeitos de Mão Direita (Right-Hand Strum, Echo/Repeat BPM, Trill)
    private val rhEffectScheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "OMB11-RightHandEffects").apply { isDaemon = true }
    }
    private val activeRhEffectFutures = ConcurrentHashMap<Int, MutableList<java.util.concurrent.ScheduledFuture<*>>>()

    private fun cancelRhEffectFutures(harmKey: Int) {
        activeRhEffectFutures.remove(harmKey)?.forEach { it.cancel(false) }
    }

    private fun pruneCompletedRhFutures() {
        if (activeRhEffectFutures.size <= 32) return
        val it = activeRhEffectFutures.entries.iterator()
        while (it.hasNext()) {
            val list = it.next().value
            if (list.all { f -> f.isDone || f.isCancelled }) {
                it.remove()
            }
        }
    }

    private fun sendShiftedNoteOn(targetCh: Int, rawNote: Int, velocity: Int, semitoneShift: Int): Int {
        val curvedVelocity = MidiState.applyTouchVelocityCurve(velocity)
        val shifted = (rawNote + semitoneShift).coerceIn(0, 127)
        val key = packShiftKey(targetCh, rawNote)
        // Sempre desliga qualquer NoteOn anterior na mesma tecla/canal (mesmo se prevShifted == shifted),
        // evitando que sintetizadores externos via USB MIDI (ex: Yamaha PSR-S750 com Local OFF) acumulem 2 vozes presas!
        activeShiftedNotes.put(key, shifted)?.let { prevShifted ->
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, prevShifted, 0)
        }
        com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, shifted, curvedVelocity)
        return shifted
    }

    private fun sendShiftedNoteOff(targetCh: Int, rawNote: Int, velocity: Int, currentSemitoneShift: Int): Int {
        val key = packShiftKey(targetCh, rawNote)
        val shifted = activeShiftedNotes.remove(key) ?: (rawNote + currentSemitoneShift).coerceIn(0, 127)
        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, shifted, velocity)
        return shifted
    }

    /**
     * Garante que qualquer tecla física solta (NoteOff) desligue imediatamente sua nota ativa em TODOS os canais ao vivo (0..3),
     * independentemente de o estado de Split, Sync Start, Oitava ou Aba ter mudado enquanto a tecla estava pressionada!
     */
    private fun releaseRawNoteFromAllLiveChannels(rawNote: Int, velocity: Int) {
        val r1Ch = com.example.domain.models.VoiceEngine.CH_RIGHT1
        for (slotIdx in 0..3) {
            val slotCh = getMultiVoiceSlotChannel(slotIdx)
            val assign = getMultiVoiceSlotAssignment(slotIdx)
            val modeId = getMultiVoiceSlotModeId(slotIdx)
            val isLeftHeldSlot = (assign == 1 || assign == 2) && MidiState.isLeftVoiceHoldEnabled && MidiState.isLeftSplitEnabled
            if (isLeftHeldSlot) continue

            val key = packShiftKey(slotCh, rawNote)
            val activeShifted = activeShiftedNotes.remove(key)
            if (activeShifted != null) {
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(slotCh, activeShifted, velocity)
                latchedLeftNotesPerChannel[slotCh]?.remove(activeShifted)
                if (slotCh == r1Ch || modeId == 2 || assign == 0) {
                    triggerRightHandHarmonyOff(activeShifted, slotCh)
                    triggerRightHandHarmonyOff(rawNote, slotCh)
                }
            } else if ((assign == 1 || assign == 2) && !MidiState.isLeftVoiceHoldEnabled) {
                val slotShift = com.example.domain.models.VoiceEngine.channels.getOrNull(slotCh)?.totalSemitoneShift ?: 0
                val fallbackShifted = (rawNote + slotShift).coerceIn(0, 127)
                if (latchedLeftNotesPerChannel[slotCh]?.remove(fallbackShifted) == true) {
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(slotCh, fallbackShifted, velocity)
                }
            }
        }
        // Also release any monitored note held across Creator/Arranger tab transitions
        val safeRaw = rawNote and 0x7F
        val prevMon = activeCreatorMonitoredNotes[safeRaw]
        if (prevMon != -1) {
            activeCreatorMonitoredNotes[safeRaw] = -1
            val prevCh = (prevMon ushr 8) and 0xFF
            val prevPitch = prevMon and 0x7F
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(prevCh, prevPitch, velocity)
        }
    }

    fun releaseCreatorMonitoredNotes() {
        val touchedChannels = BooleanArray(16)
        overrideRightHandChannel?.takeIf { it in 0..15 }?.let { touchedChannels[it] = true }
        com.example.MidiRhythmState.tracks
            .getOrNull(com.example.MidiRhythmState.selectedTrackIndex)
            ?.let { (it.channel - 1).coerceIn(0, 15) }
            ?.let { touchedChannels[it] = true }
        for (raw in activeCreatorMonitoredNotes.indices) {
            val prevMon = activeCreatorMonitoredNotes[raw]
            if (prevMon != -1) {
                activeCreatorMonitoredNotes[raw] = -1
                val prevCh = (prevMon ushr 8) and 0xFF
                val prevPitch = prevMon and 0x7F
                if (prevCh in 0..15) touchedChannels[prevCh] = true
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(prevCh, prevPitch, 0)
            }
        }
        activePhysicalKeyChannel.fill(-1)
        activePhysicalKeyChannelMask.fill(0)
        for (ch in 0..15) {
            if (touchedChannels[ch]) {
                lastLiveNoteOnNs[ch].fill(0L)
                com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 64, 0)
                com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 66, 0)
            }
        }
    }

    fun releaseAllLiveNotesAndSustain() {
        val it = activeShiftedNotes.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val ch = (entry.key ushr 8) and 0xFF
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, entry.value, 0)
            it.remove()
        }
        releaseCreatorMonitoredNotes()
        latchedLeftNotesPerChannel.forEach { (ch, notes) ->
            notes.forEach { n ->
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, n, 0)
            }
            notes.clear()
        }
        activeLeftPhysicalKeys.clear()
        for (row in lastLiveNoteOnNs) {
            row.fill(0L)
        }
        for (ch in 0..3) {
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 64, 0)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 66, 0)
        }
    }

    fun releaseChannelShiftedNotes(targetCh: Int) {
        val it = activeShiftedNotes.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val ch = (entry.key ushr 8) and 0xFF
            if (ch == targetCh) {
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, entry.value, 0)
                it.remove()
            }
        }
        latchedLeftNotesPerChannel.remove(targetCh)?.forEach { note ->
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, note, 0)
        }
        activeBassSplitNotePerChannel.remove(targetCh)?.let { prev ->
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, prev, 0)
        }
        NativeAudioBridge.allNotesOff(targetCh)
        com.example.domain.midi_core.MidiDispatcher.sendControlChange(targetCh, 123, 0)
    }

    fun releaseHeldLeftVoiceNotes() {
        val leftChannels = mutableSetOf(com.example.domain.models.VoiceEngine.CH_LEFT)
        for (slotIdx in 0..3) {
            val assign = getMultiVoiceSlotAssignment(slotIdx)
            if (assign == 1 || assign == 2) {
                leftChannels.add(getMultiVoiceSlotChannel(slotIdx))
            }
        }
        latchedLeftNotesPerChannel.forEach { (ch, notes) ->
            leftChannels.add(ch)
            notes.forEach { note ->
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, note, 0)
            }
        }
        latchedLeftNotesPerChannel.clear()
        val it = activeShiftedNotes.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val ch = (entry.key ushr 8) and 0xFF
            if (ch in leftChannels) {
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, entry.value, 0)
                it.remove()
            }
        }
        activeBassSplitNotePerChannel.forEach { (ch, prev) ->
            leftChannels.add(ch)
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
        }
        activeBassSplitNotePerChannel.clear()
        leftChannels.forEach { ch ->
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 64, 0)
            com.example.domain.midi_core.MidiDispatcher.sendControlChange(ch, 123, 0)
            NativeAudioBridge.allNotesOff(ch)
        }
    }

    fun resetLeftHandLatch() {
        chordLockedUntilAllReleased = false
        com.example.MidiRhythmState.clearActiveArrangerNotesThreadSafe()
        activeLeftPhysicalKeys.clear()
        for (i in 0 until 128) {
            activePhysicalKeyChannel[i] = -1
            activePhysicalKeyChannelMask[i] = 0
            activePhysicalKeyOnsetNs[i] = 0L
            val prevMon = activeCreatorMonitoredNotes[i]
            if (prevMon != -1) {
                activeCreatorMonitoredNotes[i] = -1
                val prevCh = (prevMon ushr 8) and 0xFF
                val prevPitch = prevMon and 0x7F
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(prevCh, prevPitch, 0)
            }
        }
        lastLeftHoldOnsetNs = 0L
        releaseHeldLeftVoiceNotes()
        releaseAllHarmonyNotes()
    }

    fun releaseAllHarmonyNotes() {
        activeRhEffectFutures.keys.toList().forEach { cancelRhEffectFutures(it) }
        val allVoiceChs = listOf(
            com.example.domain.models.VoiceEngine.CH_RIGHT1,
            com.example.domain.models.VoiceEngine.CH_RIGHT2,
            com.example.domain.models.VoiceEngine.CH_LEFT,
            com.example.domain.models.VoiceEngine.CH_RIGHT3
        )
        activeHarmonyNotes.forEach { (_, harmList) ->
            harmList.forEach { harmNote ->
                allVoiceChs.forEach { ch ->
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, harmNote, 0)
                }
            }
        }
        activeHarmonyNotes.clear()
    }

    /**
     * Todos os Tipos de Harmonia e Efeitos da Mão Direita (OMB 10 + OMB 11 Seção 6.2):
     * - Duet (1 voz abaixo): Grau do acorde 3 a 5 semitons abaixo de melodyNote
     * - Trio (2 vozes abaixo): Graus do acorde 3..5 e 6..9 semitons abaixo de melodyNote
     * - Block / 4-Way Close (3 vozes abaixo): Preenche as 3 notas do acorde imediatamente abaixo na mesma oitava
     * - Octave: Dobra melodyNote exatamente 12 semitons abaixo
     * - Right-Hand Strum (Dedilhado Automático): Dispara as notas da harmonia com atraso progressivo de 12ms a 25ms
     * - Echo / Repeat sincronizado com o BPM (1/4, 1/8, 1/12 triplet, 1/16) com decaimento de velocity 70%, 50%, 30%
     * - Trill (Trinado Automático): Alterna entre a nota da melodia e o próximo grau do acorde acima
     */
    private fun triggerRightHandHarmonyOn(melodyNote: Int, velocity: Int, targetCh: Int, forceLayerHarmony: Boolean = false) {
        val effectMode = MidiState.rightHandEffectMode
        val closeOn = MidiState.enableCloseHarmony || MidiState.enableVocalHarmony3 || forceLayerHarmony ||
            effectMode == com.example.RightHandHarmonyEffectMode.DUET ||
            effectMode == com.example.RightHandHarmonyEffectMode.TRIO ||
            effectMode == com.example.RightHandHarmonyEffectMode.BLOCK_4WAY ||
            effectMode == com.example.RightHandHarmonyEffectMode.STRUM_RH
        val wideOn = MidiState.enableWideHarmony || MidiState.enableVocalHarmony3 ||
            effectMode == com.example.RightHandHarmonyEffectMode.TRIO ||
            effectMode == com.example.RightHandHarmonyEffectMode.BLOCK_4WAY ||
            effectMode == com.example.RightHandHarmonyEffectMode.STRUM_RH
        val thirdOn = MidiState.enableVocalHarmony3 ||
            effectMode == com.example.RightHandHarmonyEffectMode.BLOCK_4WAY ||
            effectMode == com.example.RightHandHarmonyEffectMode.STRUM_RH

        if (!closeOn && !wideOn && effectMode == com.example.RightHandHarmonyEffectMode.OFF) return

        val harmKey = (targetCh shl 8) or (melodyNote and 0x7F)
        cancelRhEffectFutures(harmKey)
        pruneCompletedRhFutures()
        activeHarmonyNotes.remove(harmKey)?.forEach { oldHarm ->
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, oldHarm, 0)
        }

        val curvedVel = MidiState.applyTouchVelocityCurve(velocity)
        val harmVel = ((curvedVel * MidiState.harmonyVolumePercent) / 100).coerceIn(1, 127)
        val currentChord = com.example.MidiRhythmState.detectedChord ?: Chord(0, ChordType.Major)

        // 1. Modo OCTAVE (-12 semitons exatos)
        if (effectMode == com.example.RightHandHarmonyEffectMode.OCTAVE) {
            val octNote = (melodyNote - 12).coerceIn(24, 115)
            if (octNote != melodyNote) {
                com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, octNote, harmVel)
                activeHarmonyNotes[harmKey] = listOf(octNote)
            }
            return
        }

        // 2. Modo ECHO / REPEAT sincronizado com o BPM (1/4, 1/8, 1/12 triplet, 1/16) com decaimento 70%, 50%, 30%
        if (effectMode == com.example.RightHandHarmonyEffectMode.ECHO_REPEAT) {
            val bpm = com.example.MidiRhythmState.bpm.coerceIn(40f, 260f)
            val quarterMs = (60_000.0 / bpm).toLong()
            val stepMs = when (MidiState.rightHandEchoSubdivision) {
                4 -> quarterMs
                12 -> (quarterMs / 3L).coerceAtLeast(45L)
                16 -> (quarterMs / 4L).coerceAtLeast(40L)
                else -> (quarterMs / 2L).coerceAtLeast(55L) // 1/8
            }
            val decays = intArrayOf(70, 50, 30)
            val futures = mutableListOf<java.util.concurrent.ScheduledFuture<*>>()
            decays.forEachIndexed { idx, pct ->
                val delayMs = stepMs * (idx + 1)
                val echoVel = ((curvedVel * pct) / 100).coerceIn(1, 120)
                val gateMs = (stepMs * 3L / 4L).coerceAtLeast(30L)
                val fOn = rhEffectScheduler.schedule({
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, melodyNote, echoVel)
                }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                val fOff = rhEffectScheduler.schedule({
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, melodyNote, 0)
                }, delayMs + gateMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                futures.add(fOn)
                futures.add(fOff)
            }
            activeRhEffectFutures[harmKey] = futures
            return
        }

        // 3. Modo TRILL (Trinado Automático sincronizado ao BPM)
        if (effectMode == com.example.RightHandHarmonyEffectMode.TRILL) {
            val upperTrillNote = (melodyNote + 2).coerceIn(0, 127)
            val bpm = com.example.MidiRhythmState.bpm.coerceIn(40f, 260f)
            val stepMs = (15_000.0 / bpm).toLong().coerceIn(45L, 140L)
            activeHarmonyNotes[harmKey] = listOf(upperTrillNote)
            val futures = mutableListOf<java.util.concurrent.ScheduledFuture<*>>()
            for (step in 1..8) {
                val playUpper = (step % 2 == 1)
                val f = rhEffectScheduler.schedule({
                    if (playUpper) {
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, upperTrillNote, harmVel)
                    } else {
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, upperTrillNote, 0)
                    }
                }, step * stepMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                futures.add(f)
            }
            activeRhEffectFutures[harmKey] = futures
            return
        }

        // 4. Modos DUET (1 voz), TRIO (2 vozes), BLOCK 4-WAY (3 vozes) e STRUM RH (Dedilhado 12..25ms)
        val generated = NativeAudioBridge.generateRightHandHarmony(
            melodyNote = melodyNote,
            playedRoot = currentChord.rootKey.coerceIn(0, 11),
            playedChord = currentChord.type.yamahaId,
            enableCloseHarmony = closeOn,
            enableWideHarmony = wideOn,
            enableThirdHarmony = thirdOn
        ).toMutableList()

        if (thirdOn && generated.size == 2) {
            val thirdVoice = (melodyNote - 12).coerceIn(36, 108)
            if (!generated.contains(thirdVoice) && thirdVoice != melodyNote) {
                generated.add(thirdVoice)
            }
        }

        if (generated.isNotEmpty()) {
            activeHarmonyNotes[harmKey] = generated
            if (effectMode == com.example.RightHandHarmonyEffectMode.STRUM_RH) {
                // Right-Hand Strum: dispara as notas da harmonia com atraso progressivo de 12ms a 25ms entre cada camada
                val delayStepMs = MidiState.rightHandStrumDelayMs.coerceIn(12, 35).toLong()
                val futures = mutableListOf<java.util.concurrent.ScheduledFuture<*>>()
                generated.sorted().forEachIndexed { idx, harmNote ->
                    if (harmNote != melodyNote) {
                        val f = rhEffectScheduler.schedule({
                            com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, harmNote, (harmVel - idx * 3).coerceIn(1, 127))
                        }, (idx + 1) * delayStepMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                        futures.add(f)
                    }
                }
                activeRhEffectFutures[harmKey] = futures
            } else {
                generated.forEach { harmNote ->
                    if (harmNote != melodyNote) {
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, harmNote, harmVel)
                    }
                }
            }
        }
    }

    private fun triggerRightHandHarmonyOff(melodyNote: Int, targetCh: Int) {
        val harmKey = (targetCh shl 8) or (melodyNote and 0x7F)
        cancelRhEffectFutures(harmKey)
        activeHarmonyNotes.remove(harmKey)?.forEach { harmNote ->
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, harmNote, 0)
        }
    }

    fun start() {
        if (isStarted.getAndSet(true)) return

        MidiState.midiListeners.add { status, data1, data2 ->
            val command = status and 0xF0
            val channel = status and 0x0F
            val isNoteOn = command == 0x90 && data2 > 0
            val isNoteOff = command == 0x80 || (command == 0x90 && data2 == 0)
            val nowNs = System.nanoTime()

            if (isNoteOn || isNoteOff || command == 0xB0 || command == 0xE0 || command == 0xD0) {
                // Filtro RTOS de Deduplicação Multi-Canal de Teclado Físico (canais 0..3):
                // Conforme Yamaha PSR-S750 Data List (p. 72), quando Right 1 (CH 1), Right 2 (CH 2) ou Left (CH 3/4)
                // estão ativos no painel do teclado, pressionar uma única tecla física transmite NoteOn/NoteOff em
                // múltiplos canais simultaneamente. Trava a tecla física no primeiro canal durante TODO o tempo em que
                // estiver pressionada e libera no primeiro NoteOff, bloqueando o segundo NoteOff redundante!
                if ((isNoteOn || isNoteOff) && channel in 0..3) {
                    val safePitch = data1 and 0x7F
                    val chBit = 1 shl channel
                    if (isNoteOn) {
                        val prevMask = activePhysicalKeyChannelMask[safePitch]
                        val prevCh = activePhysicalKeyChannel[safePitch]
                        activePhysicalKeyChannelMask[safePitch] = prevMask or chBit
                        if (prevCh != -1 && prevCh != channel) {
                            return@add
                        }
                        activePhysicalKeyChannel[safePitch] = channel
                        activePhysicalKeyOnsetNs[safePitch] = nowNs
                    } else if (isNoteOff) {
                        val prevCh = activePhysicalKeyChannel[safePitch]
                        val nextMask = activePhysicalKeyChannelMask[safePitch] and chBit.inv()
                        activePhysicalKeyChannelMask[safePitch] = nextMask
                        val hasHeldMonitor = activeCreatorMonitoredNotes[safePitch] != -1
                        if (!hasHeldMonitor && (prevCh == -1 || (prevCh != channel && nextMask != 0))) {
                            // O NoteOff primário já foi processado ou veio de canal secundário enquanto a tecla segue presa no canal primário
                            return@add
                        }
                        if (prevCh == channel || nextMask == 0 || hasHeldMonitor) {
                            activePhysicalKeyChannel[safePitch] = -1
                            activePhysicalKeyChannelMask[safePitch] = 0
                        }
                    }
                }

                if (!com.example.MidiRhythmState.isRecording && (MidiState.isArrangerMode || MidiState.currentTab == "arranger") && (isNoteOn || isNoteOff)) {
                    val isFullKeyboardMode = MidiState.chordFingeringMode == ChordFingeringMode.FULL_KEYBOARD
                    // Ponto de Split físico no teclado (padrão Tecla 19 = F#2 = Nota MIDI 54 no PSR-S750 de 61 teclas):
                    // Nunca força channel == 2/3 acima de MidiState.splitPoint para a mão esquerda!
                    val isLeftHand = isFullKeyboardMode || (data1 <= MidiState.splitPoint)

                    if (isNoteOff) {
                        val wasRemoved = com.example.MidiRhythmState.removeActiveArrangerNoteThreadSafe(data1)
                        if (wasRemoved) {
                            val remainingNotes = com.example.MidiRhythmState.getActiveArrangerNotesSnapshot()
                            if (MidiState.isLeftSplitEnabled) {
                                updateBassSplitVoices(
                                    remainingNotes,
                                    velocity = 0,
                                    isNoteOffEvent = true,
                                    triggerNote = data1
                                )
                            }
                            if (remainingNotes.isEmpty()) {
                                pendingRouterChordFuture?.cancel(false)
                                chordLockedUntilAllReleased = false
                                lastRouterConfirmedNotes = emptySet()
                            } else if (lastRouterConfirmedNotes.isNotEmpty() && lastRouterConfirmedNotes.containsAll(remainingNotes)) {
                                // Soltando parcialmente o acorde que já havia sido confirmado: trava sem mudar o acorde
                                if (remainingNotes.size < 3) {
                                    pendingRouterChordFuture?.cancel(false)
                                    chordLockedUntilAllReleased = true
                                }
                            } else {
                                // Transição legato para um novo acorde próximo (onde uma tecla antiga foi solta depois que as novas teclas foram pressionadas):
                                // reavalia o novo conjunto de teclas ativas imediatamente!
                                chordLockedUntilAllReleased = false
                                scheduleRouterChordDetection(isFullKeyboardMode)
                            }
                        }
                    } else if (isNoteOn && isLeftHand) {
                        val isFixationLocked = MidiState.chordFixationPedalActive
                        if (!isFixationLocked) {
                            com.example.MidiRhythmState.addActiveArrangerNoteThreadSafe(data1)
                            val currentSnapshot = com.example.MidiRhythmState.getActiveArrangerNotesSnapshot()
                            chordLockedUntilAllReleased = false
                            if (MidiState.isLeftSplitEnabled) {
                                updateBassSplitVoices(
                                    currentSnapshot,
                                    velocity = data2,
                                    isNoteOffEvent = false,
                                    triggerNote = data1
                                )
                            }
                            scheduleRouterChordDetection(isFullKeyboardMode)
                        }
                    }
                }

                val isCreatorDirectMode = com.example.MidiRhythmState.isRecording ||
                    (!MidiState.isArrangerMode && MidiState.currentTab == "creator")
                val selectedTrack = if (isCreatorDirectMode) {
                    com.example.MidiRhythmState.tracks.getOrNull(com.example.MidiRhythmState.selectedTrackIndex)
                } else null
                val recCh = if (isCreatorDirectMode) {
                    overrideRightHandChannel ?: selectedTrack?.let { (it.channel - 1).coerceIn(0, 15) }
                } else null
                val selectedTrackSf = if (recCh != null) {
                    (selectedTrack ?: com.example.MidiRhythmState.tracks.firstOrNull { it.channel - 1 == recCh })?.soundFontVoice
                } else null
                if (recCh != null && selectedTrackSf != null && MidiState.soundFontSynth.getChannelVoice(recCh)?.id != selectedTrackSf.id) {
                    MidiState.soundFontSynth.setChannelVoice(recCh, selectedTrackSf)
                    MidiState.voiceManager?.setSoundFontMapping(recCh, selectedTrackSf)
                }
                val isYamahaOnlyEngine = MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE
                val isTrackSoundFont = !isYamahaOnlyEngine && recCh != null &&
                    (selectedTrackSf != null || com.example.domain.midi_core.MidiDispatcher.isSoundFontChannel(recCh))
                val isSoundFontMode = !isYamahaOnlyEngine && (
                    MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL ||
                        MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH ||
                        isTrackSoundFont
                    )

                if (recCh != null && isCreatorDirectMode) {
                    val safeRawPitch = data1 and 0x7F
                    val hasHeldMonitoredNote = isNoteOff && activeCreatorMonitoredNotes[safeRawPitch] != -1
                    if (com.example.MidiRhythmState.isChannelAllowedForRecording(channel) || hasHeldMonitoredNote) {
                        // Monitoramento ao vivo (Live Thru) 100% no mesmo destChannel da track sendo gravada/editada (sem passar pelo MultiVoice da Mão Direita)
                        val targetCh = recCh
                        val isTargetDrum = selectedTrack?.isDrumTrack == true || MidiState.soundFontSynth.isChannelDrum(targetCh) || targetCh == 8 || targetCh == 9
                        val isBass = selectedTrack?.channel == 11 || selectedTrack?.name?.contains("Bass", ignoreCase = true) == true
                        val monitoredNote = if ((isNoteOn || isNoteOff) && selectedTrack != null) {
                            val snapped = if (isBass && com.example.MidiRhythmState.autoCorrectRootC && !isTargetDrum) {
                                com.example.MidiRhythmState.snapToRootC(data1)
                            } else {
                                data1
                            }
                            snapped.coerceIn(0, 127)
                        } else {
                            data1
                        }
                        if (isNoteOn) {
                            if (canTriggerLiveNoteOn(targetCh, monitoredNote, nowNs)) {
                                val prevMon = activeCreatorMonitoredNotes[safeRawPitch]
                                if (prevMon != -1) {
                                    val prevCh = (prevMon ushr 8) and 0xFF
                                    val prevPitch = prevMon and 0x7F
                                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(prevCh, prevPitch, 0)
                                }
                                activeCreatorMonitoredNotes[safeRawPitch] = ((targetCh and 0xFF) shl 8) or (monitoredNote and 0x7F)
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, monitoredNote, data2)
                            }
                        } else if (isNoteOff) {
                            val prevMon = activeCreatorMonitoredNotes[safeRawPitch]
                            if (prevMon != -1) {
                                activeCreatorMonitoredNotes[safeRawPitch] = -1
                                val prevCh = (prevMon ushr 8) and 0xFF
                                val prevPitch = prevMon and 0x7F
                                if (prevCh in 0..17) lastLiveNoteOnNs[prevCh][prevPitch] = 0L
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(prevCh, prevPitch, data2)
                                if (prevCh != targetCh || prevPitch != monitoredNote) {
                                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, monitoredNote, data2)
                                }
                            } else {
                                if (targetCh in 0..17) lastLiveNoteOnNs[targetCh][monitoredNote and 0x7F] = 0L
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, monitoredNote, data2)
                            }
                            if (monitoredNote != data1) {
                                if (targetCh in 0..17) lastLiveNoteOnNs[targetCh][safeRawPitch] = 0L
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, data1, data2)
                            }
                        } else if (command == 0xB0 && (data1 == 64 || data1 == 66)) {
                            // Impede que pedal de Sustain/Sostenuto trave notas durante gravação no Criador
                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(targetCh, data1, 0)
                        } else if (command == 0xB0 &&
                            data1 != 0 && data1 != 6 && data1 != 7 && data1 != 10 && data1 != 32 && data1 != 38 &&
                            data1 !in 71..78 && data1 !in 91..95 && data1 !in 98..101 && data1 !in 120..127 &&
                            !(isTargetDrum && data1 == 1)
                        ) {
                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(targetCh, data1, data2)
                        } else if (command == 0xE0 && !isTargetDrum) {
                            com.example.domain.midi_core.MidiDispatcher.sendPitchBend(targetCh, data1, data2)
                        } else if (command == 0xD0) {
                            com.example.domain.midi_core.MidiDispatcher.sendChannelPressure(targetCh, data1)
                        }
                    }
                } else if (MidiState.currentTab == "nord" && !MidiState.isArrangerMode && !com.example.MidiRhythmState.isPlaying) {
                    val synthCh = com.example.domain.soundfont.synth.SoundFontSynthParamsManager.activeSelectedChannel.coerceIn(0, 15)
                    val isTargetDrum = MidiState.soundFontSynth.isChannelDrum(synthCh) || synthCh == 8 || synthCh == 9
                    if (isNoteOn) {
                        if (canTriggerLiveNoteOn(synthCh, data1, nowNs)) {
                            com.example.domain.midi_core.MidiDispatcher.sendNoteOn(synthCh, data1, data2)
                        }
                    } else if (isNoteOff) {
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(synthCh, data1, data2)
                    } else if (command == 0xB0 &&
                        data1 != 0 && data1 != 6 && data1 != 7 && data1 != 10 && data1 != 32 && data1 != 38 &&
                        data1 !in 71..78 && data1 !in 91..95 && data1 !in 98..101 && data1 !in 120..127 &&
                        !(isTargetDrum && data1 == 1)
                    ) {
                        com.example.domain.midi_core.MidiDispatcher.sendControlChange(synthCh, data1, data2)
                    } else if (command == 0xE0 && !isTargetDrum) {
                        com.example.domain.midi_core.MidiDispatcher.sendPitchBend(synthCh, data1, data2)
                    }
                } else {
                    val r1Ch = com.example.domain.models.VoiceEngine.CH_RIGHT1

                    val isArrangerActive = MidiState.isArrangerMode || MidiState.currentTab == "arranger" || MidiState.isMainArrangerPlaying
                    val isFullKeyboardMode = MidiState.chordFingeringMode == ChordFingeringMode.FULL_KEYBOARD
                    val isSplitActiveForKeyboard = isArrangerActive || MidiState.isLeftSplitEnabled || com.example.MidiRhythmState.isPlaying || MidiState.syncStartArmed
                    // Ponto de Split estrito na tecla física configurada (padrão Tecla 19 = F#2 = Nota 54 no PSR-S750):
                    val isLeftZoneKey = isArrangerActive && !isFullKeyboardMode && isSplitActiveForKeyboard && (data1 <= MidiState.splitPoint)

                    if (isNoteOff) {
                        activeLeftPhysicalKeys.remove(data1)
                        releaseRawNoteFromAllLiveChannels(data1, data2)
                    } else if (isLeftZoneKey && isNoteOn) {
                        activeLeftPhysicalKeys.add(data1)

                        for (slotIdx in 0..3) {
                            val slotCh = getMultiVoiceSlotChannel(slotIdx)
                            val assign = getMultiVoiceSlotAssignment(slotIdx)
                            if (assign != 1) continue
                            val slotState = com.example.domain.models.VoiceEngine.channels.getOrNull(slotCh)
                            val slotEnabled = slotState?.isEnabled == true && MidiState.isLeftSplitEnabled
                            if (!slotEnabled) continue
                            val slotSf = slotState?.takeIf { it.isSoundFontMode }?.soundFontVoice
                                ?: com.example.MidiState.voiceManager?.takeIf { it.isChannelSoundFont(slotCh) }?.channelSoundFontRemap?.get(slotCh)
                            if (slotSf != null && MidiState.soundFontSynth.getChannelVoice(slotCh)?.id != slotSf.id) {
                                MidiState.soundFontSynth.setChannelVoice(slotCh, slotSf)
                            }
                            val slotHasSf = !isYamahaOnlyEngine && (slotSf != null || com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(slotCh))
                            val slotCanPlay = slotHasSf || isSoundFontMode || enableLiveMidiEcho || com.example.MidiRhythmState.isLocalControlOff
                            if (slotCanPlay) {
                                if (canTriggerLiveNoteOn(slotCh, data1, nowNs)) {
                                    sendShiftedNoteOn(slotCh, data1, data2, 0)
                                }
                            }
                        }
                    } else if (isArrangerActive || channel in 0..3) {
                        for (slotIdx in 0..3) {
                            val slotCh = getMultiVoiceSlotChannel(slotIdx)
                            val assign = getMultiVoiceSlotAssignment(slotIdx)
                            val modeId = getMultiVoiceSlotModeId(slotIdx)
                            if (assign != 0 || modeId == 0) continue
                            val slotState = com.example.domain.models.VoiceEngine.channels.getOrNull(slotCh)
                            val slotEnabled = if (slotCh == r1Ch) slotState?.isEnabled != false else slotState?.isEnabled == true
                            if (!slotEnabled) continue
                            val slotSf = slotState?.takeIf { it.isSoundFontMode }?.soundFontVoice
                                ?: com.example.MidiState.voiceManager?.takeIf { it.isChannelSoundFont(slotCh) }?.channelSoundFontRemap?.get(slotCh)
                            if (!isYamahaOnlyEngine && slotSf != null && MidiState.soundFontSynth.getChannelVoice(slotCh)?.id != slotSf.id) {
                                MidiState.soundFontSynth.setChannelVoice(slotCh, slotSf)
                            }
                            val slotHasSf = !isYamahaOnlyEngine && (slotSf != null || com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(slotCh))
                            val isSlotDrum = MidiState.soundFontSynth.isChannelDrum(slotCh) || slotState?.msb == 127 || slotState?.msb == 126
                            // Em YAMAHA_HARDWARE com Local ON, o teclado físico já aplica o pedal Sustain/Modulation/PitchBend
                            // nativamente no Right 1; nunca reenviar CC#64 de volta por USB MIDI para evitar sustain travado!
                            val allowHardwareLiveEcho = enableLiveMidiEcho || com.example.MidiRhythmState.isLocalControlOff
                            if (slotHasSf || isSoundFontMode || allowHardwareLiveEcho) {
                                if (isNoteOn) {
                                    if (canTriggerLiveNoteOn(slotCh, data1, nowNs)) {
                                        sendShiftedNoteOn(slotCh, data1, data2, 0)
                                        if (!isSlotDrum && (data1 > MidiState.splitPoint || isFullKeyboardMode) && (slotCh == r1Ch || modeId == 2)) {
                                            val melodyNote = data1.coerceIn(0, 127)
                                            triggerRightHandHarmonyOn(melodyNote, data2, slotCh, forceLayerHarmony = (modeId == 2))
                                        }
                                    }
                                } else if (command == 0xB0 &&
                                    data1 != 0 && data1 != 6 && data1 != 7 && data1 != 10 && data1 != 32 && data1 != 38 &&
                                    data1 !in 71..78 && data1 !in 91..95 && data1 !in 98..101 && data1 !in 120..127 &&
                                    !(isSlotDrum && (data1 == 1 || data1 == 64 || data1 == 66)) &&
                                    (slotHasSf || allowHardwareLiveEcho)
                                ) {
                                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(slotCh, data1, data2)
                                } else if (command == 0xE0 && !isSlotDrum && (slotHasSf || allowHardwareLiveEcho)) {
                                    com.example.domain.midi_core.MidiDispatcher.sendPitchBend(slotCh, data1, data2)
                                } else if (command == 0xD0 && slotCh == r1Ch && allowHardwareLiveEcho) {
                                    com.example.domain.midi_core.MidiDispatcher.sendChannelPressure(slotCh, data1)
                                }
                            }
                        }
                    } else {
                        val isChannelSoundFont = !isYamahaOnlyEngine && com.example.domain.midi_core.MidiDispatcher.isSoundFontChannel(channel)
                        val allowHardwareLiveEcho = enableLiveMidiEcho || com.example.MidiRhythmState.isLocalControlOff
                        val shouldRouteToSynth = isSoundFontMode || isChannelSoundFont || allowHardwareLiveEcho
                        if (shouldRouteToSynth) {
                            val isTargetDrum = MidiState.soundFontSynth.isChannelDrum(channel) || channel == 8 || channel == 9
                            if (isNoteOn) {
                                if (canTriggerLiveNoteOn(channel, data1, nowNs)) {
                                    com.example.domain.midi_core.MidiDispatcher.sendNoteOn(channel, data1, data2)
                                }
                            } else if (isNoteOff) {
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(channel, data1, data2)
                            } else if (command == 0xB0 &&
                                data1 != 0 && data1 != 6 && data1 != 7 && data1 != 10 && data1 != 32 && data1 != 38 &&
                                data1 !in 71..78 && data1 !in 91..95 && data1 !in 98..101 && data1 !in 120..127 &&
                                !(isTargetDrum && (data1 == 1 || data1 == 64 || data1 == 66)) &&
                                (isChannelSoundFont || allowHardwareLiveEcho)
                            ) {
                                com.example.domain.midi_core.MidiDispatcher.sendControlChange(channel, data1, data2)
                            } else if (command == 0xE0 && !isTargetDrum && (isChannelSoundFont || allowHardwareLiveEcho)) {
                                com.example.domain.midi_core.MidiDispatcher.sendPitchBend(channel, data1, data2)
                            } else if (command == 0xD0 && allowHardwareLiveEcho) {
                                com.example.domain.midi_core.MidiDispatcher.sendChannelPressure(channel, data1)
                            }
                        }
                    }
                }
            }
        }
    }
}

