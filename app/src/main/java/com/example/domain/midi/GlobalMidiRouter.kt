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

    // Rastreia a nota transposta por octaveShift para cada ((canal shl 8) or notaOriginal) — zero Pair boxing!
    private val activeShiftedNotes = ConcurrentHashMap<Int, Int>()

    private fun packShiftKey(ch: Int, rawNote: Int): Int = ((ch and 0xFF) shl 8) or (rawNote and 0xFF)

    // Rastreia a nota de baixo monofônica (nota mais grave da mão esquerda) para canais em modo Bass/Split (OMB 11.0)
    private val activeBassSplitNotePerChannel = ConcurrentHashMap<Int, Int>()

    private fun getMultiVoiceSlotChannel(slotIdx: Int): Int = when (slotIdx) {
        0 -> com.example.domain.models.VoiceEngine.CH_RIGHT1
        1 -> com.example.domain.models.VoiceEngine.CH_RIGHT2
        2 -> com.example.domain.models.VoiceEngine.CH_LEFT
        else -> com.example.domain.models.VoiceEngine.CH_RIGHT3
    }

    private fun getMultiVoiceSlotAssignment(slotIdx: Int): Int = when (slotIdx) {
        0 -> MidiState.voice1Assignment
        1 -> MidiState.voice2Assignment
        2 -> MidiState.voice3Assignment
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
            if (assign != 2) {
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
            if (activeBassTarget == null) {
                // Todas as teclas da mão esquerda foram soltas:
                // Se o Chord Hold (Memória) estiver desligado OU o acompanhamento estiver parado, envia NoteOff limpo!
                if (!com.example.MidiRhythmState.isLeftHoldEnabled || !com.example.MidiRhythmState.isPlaying) {
                    activeBassSplitNotePerChannel.remove(ch)?.let { prev ->
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                    }
                }
            } else {
                val shifted = (activeBassTarget + (veState.octaveShift * 12)).coerceIn(0, 127)
                val prev = activeBassSplitNotePerChannel[ch]
                if (isNoteOffEvent) {
                    // REGRA CRÍTICA OMB 10/11: Em eventos NoteOff (soltando os dedos do acorde),
                    // NUNCA dispare um novo NoteOn nas notas restantes mais agudas!
                    // Apenas desligue a nota grave/dedilhada anterior caso ela tenha sido solta e o Left Hold esteja desligado.
                    val releasedShifted = triggerNote?.let { (it + (veState.octaveShift * 12)).coerceIn(0, 127) }
                    if (prev != null && (prev != shifted || prev == releasedShifted) && !com.example.MidiRhythmState.isLeftHoldEnabled) {
                        activeBassSplitNotePerChannel.remove(ch)
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                    }
                } else if (prev != shifted) {
                    if (prev != null) {
                        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
                    }
                    activeBassSplitNotePerChannel[ch] = shifted
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOn(ch, shifted, velocity.coerceIn(1, 127))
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

    private fun scheduleRouterChordDetection(isFullKeyboardMode: Boolean) {
        if (isThreeAdjacentSemitones(com.example.MidiRhythmState.activeArrangerNotes)) {
            pendingRouterChordFuture?.cancel(false)
            return
        }
        val canEvaluate = if (isFullKeyboardMode) {
            com.example.MidiRhythmState.activeArrangerNotes.size >= 3
        } else {
            !chordLockedUntilAllReleased && com.example.MidiRhythmState.activeArrangerNotes.isNotEmpty()
        }
        if (!canEvaluate) return

        pendingRouterChordFuture?.cancel(false)
        pendingRouterChordFuture = chordDebounceScheduler.schedule({
            val snapshot = com.example.MidiRhythmState.activeArrangerNotes.toList()
            if (isThreeAdjacentSemitones(snapshot)) return@schedule
            val stillValid = if (isFullKeyboardMode) {
                snapshot.size >= 3
            } else {
                !chordLockedUntilAllReleased && snapshot.isNotEmpty()
            }
            if (stillValid) {
                val newChord = com.example.ArrangerEngine.detectChord(
                    snapshot,
                    MidiState.chordFingeringMode
                )
                if (newChord != null) {
                    com.example.MidiRhythmState.detectedChord = newChord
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

    private fun sendShiftedNoteOn(targetCh: Int, rawNote: Int, velocity: Int, octaveShift: Int) {
        val curvedVelocity = MidiState.applyTouchVelocityCurve(velocity)
        val shifted = (rawNote + octaveShift * 12).coerceIn(0, 127)
        val key = packShiftKey(targetCh, rawNote)
        activeShiftedNotes.put(key, shifted)?.let { prevShifted ->
            if (prevShifted != shifted) {
                com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, prevShifted, 0)
            }
        }
        com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, shifted, curvedVelocity)
    }

    private fun sendShiftedNoteOff(targetCh: Int, rawNote: Int, velocity: Int, currentOctaveShift: Int) {
        val key = packShiftKey(targetCh, rawNote)
        val shifted = activeShiftedNotes.remove(key) ?: (rawNote + currentOctaveShift * 12).coerceIn(0, 127)
        com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, shifted, velocity)
    }

    fun resetLeftHandLatch() {
        chordLockedUntilAllReleased = false
        com.example.MidiRhythmState.activeArrangerNotes.clear()
        activeBassSplitNotePerChannel.forEach { (ch, prev) ->
            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(ch, prev, 0)
        }
        activeBassSplitNotePerChannel.clear()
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
                if (!com.example.MidiRhythmState.isRecording && (MidiState.isArrangerMode || MidiState.currentTab == "arranger") && (isNoteOn || isNoteOff)) {
                    val physicalNote = data1 - MidiState.keyboardTranspose
                    val isFullKeyboardMode = MidiState.chordFingeringMode == ChordFingeringMode.FULL_KEYBOARD
                    val isLeftHand = isFullKeyboardMode || channel == 2 || channel == 3 || physicalNote <= MidiState.splitPoint

                    if (isNoteOff) {
                        val idx = com.example.MidiRhythmState.activeArrangerNotes.indexOf(data1)
                        if (idx != -1) {
                            com.example.MidiRhythmState.activeArrangerNotes.removeAt(idx)
                            // Ao soltar teclas (NoteOff), NUNCA dispara novas notas no Bass/Split e NUNCA reavalia acorde!
                            pendingRouterChordFuture?.cancel(false)
                            updateBassSplitVoices(
                                com.example.MidiRhythmState.activeArrangerNotes.toList(),
                                velocity = 0,
                                isNoteOffEvent = true,
                                triggerNote = data1
                            )
                            chordLockedUntilAllReleased = com.example.MidiRhythmState.activeArrangerNotes.isNotEmpty()
                        }
                    } else if (isNoteOn && isLeftHand) {
                        val isFixationLocked = MidiState.chordFixationPedalActive
                        if (!isFixationLocked) {
                            val wasEmpty = com.example.MidiRhythmState.activeArrangerNotes.isEmpty()
                            if (!com.example.MidiRhythmState.activeArrangerNotes.contains(data1)) {
                                com.example.MidiRhythmState.activeArrangerNotes.add(data1)
                            }
                            if (wasEmpty || com.example.MidiRhythmState.activeArrangerNotes.size >= 3) {
                                chordLockedUntilAllReleased = false
                            }
                            updateBassSplitVoices(
                                com.example.MidiRhythmState.activeArrangerNotes.toList(),
                                velocity = data2,
                                isNoteOffEvent = false,
                                triggerNote = data1
                            )
                            if (chordLockedUntilAllReleased) {
                                val newBassPc = (data1 % 12 + 12) % 12
                                val curChord = com.example.MidiRhythmState.detectedChord
                                if (curChord != null) {
                                    com.example.MidiRhythmState.detectedChord = curChord.copy(bassKey = newBassPc)
                                }
                            } else {
                                scheduleRouterChordDetection(isFullKeyboardMode)
                            }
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
                val isTrackSoundFont = recCh != null && (selectedTrackSf != null || com.example.domain.midi_core.MidiDispatcher.isSoundFontChannel(recCh))
                val isSoundFontMode = MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.SOUNDFONT_INTERNAL ||
                    MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH ||
                    isTrackSoundFont

                if (recCh != null && isCreatorDirectMode) {
                    if (com.example.MidiRhythmState.isChannelAllowedForRecording(channel)) {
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
                                com.example.domain.midi_core.MidiDispatcher.sendNoteOn(targetCh, monitoredNote, data2)
                            }
                        } else if (isNoteOff) {
                            com.example.domain.midi_core.MidiDispatcher.sendNoteOff(targetCh, monitoredNote, data2)
                        } else if (command == 0xB0 &&
                            data1 != 0 && data1 != 6 && data1 != 7 && data1 != 10 && data1 != 32 && data1 != 38 &&
                            data1 !in 71..78 && data1 !in 91..95 && data1 !in 98..101 && data1 !in 120..127 &&
                            !(isTargetDrum && data1 == 1)
                        ) {
                            com.example.domain.midi_core.MidiDispatcher.sendControlChange(targetCh, data1, data2)
                        } else if (command == 0xE0 && !isTargetDrum) {
                            com.example.domain.midi_core.MidiDispatcher.sendPitchBend(targetCh, data1, data2)
                        } else if (command == 0xD0) {
                            MidiState.sendChannelPressure(targetCh, data1)
                        }
                    }
                } else if (MidiState.currentTab == "synth" && !MidiState.isArrangerMode && !com.example.MidiRhythmState.isPlaying) {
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
                    val physicalNote = data1 - MidiState.keyboardTranspose
                    val r1Ch = com.example.domain.models.VoiceEngine.CH_RIGHT1

                    val isArrangerActive = MidiState.isArrangerMode || MidiState.currentTab == "arranger"
                    val isFullKeyboardMode = MidiState.chordFingeringMode == ChordFingeringMode.FULL_KEYBOARD
                    val isLeftZoneKey = isArrangerActive && !isFullKeyboardMode && (channel == 2 || channel == 3 || physicalNote <= MidiState.splitPoint)

                    if (isLeftZoneKey && (isNoteOn || isNoteOff)) {
                        for (slotIdx in 0..3) {
                            val slotCh = getMultiVoiceSlotChannel(slotIdx)
                            val assign = getMultiVoiceSlotAssignment(slotIdx)
                            if (assign != 1) continue
                            val slotState = com.example.domain.models.VoiceEngine.channels.getOrNull(slotCh)
                            val slotEnabled = slotState?.isEnabled == true
                            if (!slotEnabled) continue
                            val slotOct = slotState?.octaveShift ?: 0
                            val slotSf = slotState?.takeIf { it.isSoundFontMode }?.soundFontVoice
                                ?: com.example.MidiState.voiceManager?.takeIf { it.isChannelSoundFont(slotCh) }?.channelSoundFontRemap?.get(slotCh)
                            if (slotSf != null && MidiState.soundFontSynth.getChannelVoice(slotCh)?.id != slotSf.id) {
                                MidiState.soundFontSynth.setChannelVoice(slotCh, slotSf)
                            }
                            val slotHasSf = slotSf != null || com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(slotCh)
                            val slotCanPlay = slotHasSf || isSoundFontMode || enableLiveMidiEcho || com.example.MidiRhythmState.isLocalControlOff
                            if (slotCanPlay) {
                                if (isNoteOn) {
                                    if (canTriggerLiveNoteOn(slotCh, data1, nowNs)) {
                                        sendShiftedNoteOn(slotCh, data1, data2, slotOct)
                                    }
                                } else {
                                    sendShiftedNoteOff(slotCh, data1, data2, slotOct)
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
                            val slotOct = slotState?.octaveShift ?: 0
                            val slotSf = slotState?.takeIf { it.isSoundFontMode }?.soundFontVoice
                                ?: com.example.MidiState.voiceManager?.takeIf { it.isChannelSoundFont(slotCh) }?.channelSoundFontRemap?.get(slotCh)
                            if (slotSf != null && MidiState.soundFontSynth.getChannelVoice(slotCh)?.id != slotSf.id) {
                                MidiState.soundFontSynth.setChannelVoice(slotCh, slotSf)
                            }
                            val slotHasSf = slotSf != null || com.example.domain.midi_core.MidiDispatcher.hasExplicitSoundFont(slotCh)
                            val isSlotDrum = MidiState.soundFontSynth.isChannelDrum(slotCh) || slotState?.msb == 127 || slotState?.msb == 126
                            if (slotHasSf || isSoundFontMode || enableLiveMidiEcho || com.example.MidiRhythmState.isLocalControlOff) {
                                if (isNoteOn) {
                                    if (canTriggerLiveNoteOn(slotCh, data1, nowNs)) {
                                        sendShiftedNoteOn(slotCh, data1, data2, slotOct)
                                        if (!isSlotDrum && (physicalNote > MidiState.splitPoint || isFullKeyboardMode) && (slotCh == r1Ch || modeId == 2)) {
                                            val melodyNote = (data1 + slotOct * 12).coerceIn(0, 127)
                                            triggerRightHandHarmonyOn(melodyNote, data2, slotCh, forceLayerHarmony = (modeId == 2))
                                        }
                                    }
                                } else if (isNoteOff) {
                                    sendShiftedNoteOff(slotCh, data1, data2, slotOct)
                                    if (slotCh == r1Ch || modeId == 2) {
                                        val melodyNote = (data1 + slotOct * 12).coerceIn(0, 127)
                                        triggerRightHandHarmonyOff(melodyNote, slotCh)
                                        triggerRightHandHarmonyOff(data1, slotCh)
                                    }
                                } else if (command == 0xB0 &&
                                    data1 != 0 && data1 != 6 && data1 != 7 && data1 != 10 && data1 != 32 && data1 != 38 &&
                                    data1 !in 71..78 && data1 !in 91..95 && data1 !in 98..101 && data1 !in 120..127 &&
                                    !(isSlotDrum && data1 == 1)
                                ) {
                                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(slotCh, data1, data2)
                                } else if (command == 0xE0 && !isSlotDrum) {
                                    com.example.domain.midi_core.MidiDispatcher.sendPitchBend(slotCh, data1, data2)
                                } else if (command == 0xD0 && slotCh == r1Ch) {
                                    MidiState.sendChannelPressure(slotCh, data1)
                                }
                            }
                        }

                        if (isNoteOff && (channel == 2 || channel == 3 || physicalNote <= MidiState.splitPoint)) {
                            for (slotIdx in 0..3) {
                                val slotCh = getMultiVoiceSlotChannel(slotIdx)
                                if (getMultiVoiceSlotAssignment(slotIdx) == 1) {
                                    val slotOct = com.example.domain.models.VoiceEngine.channels.getOrNull(slotCh)?.octaveShift ?: 0
                                    sendShiftedNoteOff(slotCh, data1, data2, slotOct)
                                }
                            }
                        }
                    } else {
                        val isChannelSoundFont = com.example.domain.midi_core.MidiDispatcher.isSoundFontChannel(channel)
                        val shouldRouteToSynth = isSoundFontMode || isChannelSoundFont || enableLiveMidiEcho || com.example.MidiRhythmState.isLocalControlOff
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
                                !(isTargetDrum && data1 == 1)
                            ) {
                                com.example.domain.midi_core.MidiDispatcher.sendControlChange(channel, data1, data2)
                            } else if (command == 0xE0 && !isTargetDrum) {
                                com.example.domain.midi_core.MidiDispatcher.sendPitchBend(channel, data1, data2)
                            } else if (command == 0xD0) {
                                MidiState.sendChannelPressure(channel, data1)
                            }
                        }
                    }
                }
            }
        }
    }
}

