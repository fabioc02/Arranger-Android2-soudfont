package com.example.domain.arranger

import com.example.domain.models.Chord
import com.example.domain.models.ChordFingeringMode
import java.util.concurrent.ConcurrentSkipListSet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * CHORD DETECTOR CORE
 * Motor determinístico de reconhecimento de acordes (34 tipos SFF1) e 7 modos de Fingering OMB10.
 * Inclui Janela Anti-Glitch de 25ms (CHORD_DEBOUNCE_NS = 25_000_000L) extraída do One Man Band 10:
 * quando o músico bate um acorde de 3 ou 4 dedos, aguarda 25ms após a última tecla antes de fechar
 * o acorde definitivo, evitando falsos acordes intermediários no primeiro milissegundo!
 */
class ChordDetectorCore(private val state: ArrangerCoreState) {

    companion object {
        const val CHORD_DEBOUNCE_MS = 45L
        const val CHORD_DEBOUNCE_NS = 45_000_000L

        private val debounceScheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "OMB10-ChordDebounce").apply { isDaemon = true }
        }
    }

    // Notas físicas pressionadas no momento
    private val pressedKeys = ConcurrentSkipListSet<Int>()

    // Notas retidas (usadas para calcular o acorde atual, útil no LEFT HOLD)
    private val heldKeys = ConcurrentSkipListSet<Int>()

    // Conjunto de notas que formavam o último acorde confirmado (impede re-disparo ao tirar os dedos!)
    private val lastConfirmedChordNotes = ConcurrentSkipListSet<Int>()
    private val lastConfirmedPitchClasses = ConcurrentSkipListSet<Int>()

    // Callback opcional acionado assim que o acorde estabiliza (após janela de 45ms)
    var onChordChanged: ((Chord, Int) -> Unit)? = null

    // Callbacks OMB 11.0 (Sync Stop, Sync Start, Touch Sensitive Variations e 3-Adjacent-Notes Trigger)
    var onLeftHandFirstKeyDown: ((velocity: Int, isIsolatedLeftZone: Boolean) -> Unit)? = null
    var onAllLeftKeysReleased: (() -> Unit)? = null
    var onThreeAdjacentNotesTrigger: ((lowestPitchClass: Int) -> Unit)? = null

    // Permite desativar o debounce em testes unitários síncronos se necessário
    @Volatile
    var enableDebounceWindow: Boolean = true

    @Volatile
    private var chordLockedUntilAllReleased = false

    @Volatile
    var isLegatoBassRunActive: Boolean = false
        private set

    @Volatile
    private var lastConfirmedTimeNs: Long = 0L

    @Volatile
    private var lastKeyChangeNs: Long = 0L

    @Volatile
    private var pendingChordEvaluation: Boolean = false

    @Volatile
    private var scheduledFuture: ScheduledFuture<*>? = null

    /**
     * Verifica se as teclas pressionadas formam exatamente um gatilho de 3 semitons cromáticos adjacentes
     * (n, n+1 e n+2, ex: C2+C#2+D2 ou F2+F#2+G2). Retorna a classe de altura (0..11) da menor nota, ou -1.
     */
    fun detectThreeAdjacentSemitones(notes: Collection<Int>): Int {
        if (com.example.MidiState.threeAdjacentTriggerMode == com.example.ThreeAdjacentNotesMode.OFF) return -1
        if (notes.size < 3) return -1
        val sorted = notes.sorted()
        for (i in 0..(sorted.size - 3)) {
            val n0 = sorted[i]
            val n1 = sorted[i + 1]
            val n2 = sorted[i + 2]
            if (n1 == n0 + 1 && n2 == n0 + 2 && n2 <= state.splitPoint) {
                return (n0 % 12 + 12) % 12
            }
        }
        return -1
    }

    fun processNoteOn(note: Int, velocity: Int, channel: Int = 0) {
        if (com.example.MidiState.chordFixationPedalActive) {
            return
        }

        val physicalNote = note - com.example.MidiState.keyboardTranspose
        val isFullKeyboard = com.example.MidiState.chordFingeringMode == ChordFingeringMode.FULL_KEYBOARD
        val isIsolatedLeft = channel == 2 || channel == 3 || physicalNote <= state.splitPoint
        val isLeftHand = isFullKeyboard || isIsolatedLeft
        if (isLeftHand) {
            if (velocity > 0) {
                val nowNs = System.nanoTime()
                val wasEmpty = pressedKeys.isEmpty()
                if (wasEmpty) {
                    chordLockedUntilAllReleased = false
                    isLegatoBassRunActive = false
                    heldKeys.clear()
                }
                pressedKeys.add(note)

                val newlyPressedCount = if (lastConfirmedChordNotes.isEmpty()) {
                    pressedKeys.size
                } else {
                    pressedKeys.count { !lastConfirmedChordNotes.contains(it) }
                }

                // Dedilhado na mão esquerda sem soltar o último dedo (Bass Run / Legato Bass Walk):
                // Se o músico já tinha um acorde confirmado e:
                // 1) Soltou 1 ou 2 dedos mantendo pelo menos 1 dedo preso (chordLockedUntilAllReleased == true) e bateu 1 tecla de dedilhado, OU
                // 2) Manteve a tríade segurada (>60ms após confirmação) e bateu 1 nota grave de passagem abaixo do acorde:
                val minConfirmed = lastConfirmedChordNotes.minOrNull() ?: 127
                val isBassWalkUnderHeldTriad = !wasEmpty &&
                    !chordLockedUntilAllReleased &&
                    lastConfirmedChordNotes.size >= 3 &&
                    pressedKeys.containsAll(lastConfirmedChordNotes) &&
                    newlyPressedCount == 1 &&
                    note < minConfirmed &&
                    (nowNs - lastConfirmedTimeNs) > 60_000_000L

                if (com.example.MidiState.leftHandBassWalkRetriggerEnabled &&
                    ((chordLockedUntilAllReleased && !(pressedKeys.size >= 3 && newlyPressedCount >= 2)) || isBassWalkUnderHeldTriad)
                ) {
                    isLegatoBassRunActive = true
                    val newBassPc = (note % 12 + 12) % 12
                    val currentChord = state.currentChord.get()
                    val updatedChord = currentChord.copy(bassKey = newBassPc)
                    val prevBass = state.currentBassNote
                    state.currentBassNote = newBassPc
                    state.currentChord.set(updatedChord)
                    com.example.MidiRhythmState.detectedChord = updatedChord
                    if (state.leftHoldEnabled.get()) {
                        heldKeys.add(note)
                    } else {
                        heldKeys.clear()
                        heldKeys.addAll(pressedKeys)
                    }
                    if (prevBass != newBassPc) {
                        onChordChanged?.invoke(updatedChord, newBassPc)
                    }
                    return
                }

                chordLockedUntilAllReleased = false
                isLegatoBassRunActive = false
                if (state.leftHoldEnabled.get()) {
                    heldKeys.add(note)
                } else {
                    heldKeys.clear()
                    heldKeys.addAll(pressedKeys)
                }
                if (wasEmpty) {
                    onLeftHandFirstKeyDown?.invoke(velocity.coerceIn(1, 127), isIsolatedLeft)
                }
                scheduleDebouncedEvaluation()
            } else {
                processNoteOff(note, channel)
            }
        }
    }

    fun processNoteOff(note: Int, channel: Int = 0) {
        val physicalNote = note - com.example.MidiState.keyboardTranspose
        val isFullKeyboard = com.example.MidiState.chordFingeringMode == ChordFingeringMode.FULL_KEYBOARD
        val isLeftHand = isFullKeyboard || channel == 2 || channel == 3 || physicalNote <= state.splitPoint || pressedKeys.contains(note)
        if (isLeftHand) {
            val wasRemoved = pressedKeys.remove(note)
            if (wasRemoved) {
                if (!state.leftHoldEnabled.get()) {
                    heldKeys.remove(note)
                }
                // REGRA CRÍTICA OMB 10 / 11:
                // Eventos NoteOff na zona da mão esquerda NUNCA devem re-disparar detecção de acorde
                // nem acionar Retrigger (RTR) quando os dedos estão sendo levantados das teclas!
                if (pressedKeys.isEmpty()) {
                    chordLockedUntilAllReleased = false
                    isLegatoBassRunActive = false
                    pendingChordEvaluation = false
                    scheduledFuture?.cancel(false)
                    lastConfirmedChordNotes.clear()
                    lastConfirmedPitchClasses.clear()
                    if (!state.leftHoldEnabled.get()) {
                        heldKeys.clear()
                    }
                    onAllLeftKeysReleased?.invoke()
                } else {
                    // Ao levantar qualquer dedo de um acorde já ativo, trava a harmonia atual até que
                    // todas as teclas sejam soltas OU um novo acorde completo seja pressionado,
                    // permitindo dedilhado legato no baixo (Bass Run) com os dedos livres!
                    chordLockedUntilAllReleased = true
                    if (lastConfirmedChordNotes.containsAll(pressedKeys) ||
                        pressedKeys.all { lastConfirmedPitchClasses.contains((it % 12 + 12) % 12) }
                    ) {
                        pendingChordEvaluation = false
                        scheduledFuture?.cancel(false)
                    }
                }
            }
        }
    }

    fun clearLeftHold() {
        chordLockedUntilAllReleased = false
        if (!state.leftHoldEnabled.get()) {
            heldKeys.clear()
            heldKeys.addAll(pressedKeys)
            if (pressedKeys.isNotEmpty()) {
                evaluateChordNow()
            }
        }
    }

    private fun scheduleDebouncedEvaluation() {
        val nowNs = System.nanoTime()
        lastKeyChangeNs = nowNs
        pendingChordEvaluation = true

        if (!enableDebounceWindow || onChordChanged == null) {
            pendingChordEvaluation = false
            evaluateChordNow()
            return
        }

        scheduledFuture?.cancel(false)
        scheduledFuture = debounceScheduler.schedule({
            flushPendingChordIfReady(System.nanoTime(), forceImmediate = true)
        }, CHORD_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * Chamado a cada tick do ArrangerEngine (e pelo timer de 45ms quando parado) para confirmar
     * o acorde exatamente após a janela de 45ms sem falsos gatilhos intermediários.
     */
    @Synchronized
    fun flushPendingChordIfReady(nowNs: Long = System.nanoTime(), forceImmediate: Boolean = false): Boolean {
        if (!pendingChordEvaluation) return false
        if (!forceImmediate && enableDebounceWindow && (nowNs - lastKeyChangeNs) < CHORD_DEBOUNCE_NS) {
            return false
        }
        pendingChordEvaluation = false
        return evaluateChordNow()
    }

    private val analyzer = com.example.domain.chord.ChordAnalyzer()

    @Synchronized
    fun evaluateChordNow(): Boolean {
        val keys = if (pressedKeys.isNotEmpty()) pressedKeys.toList() else heldKeys.toList()
        if (keys.isEmpty()) return false
        lastConfirmedChordNotes.clear()
        lastConfirmedChordNotes.addAll(keys)
        lastConfirmedPitchClasses.clear()
        keys.forEach { lastConfirmedPitchClasses.add((it % 12 + 12) % 12) }
        lastConfirmedTimeNs = System.nanoTime()

        // Gatilho de 3 Semitons Adjacentes (OMB 11.0):
        // Se o músico pressionar simultaneamente 3 teclas cromáticas vizinhas na mão esquerda (n, n+1, n+2),
        // mantém o acorde atual intacto e dispara a ação configurada (Fill-In ou Ending)!
        val adjacentTriggerPc = detectThreeAdjacentSemitones(pressedKeys)
        if (adjacentTriggerPc >= 0) {
            chordLockedUntilAllReleased = true
            onThreeAdjacentNotesTrigger?.invoke(adjacentTriggerPc)
            return false
        }

        // Confirm Restart (Proteção pós-Ending nos modos Full Keyboard e Guitar Mode):
        if (com.example.MidiState.confirmRestartProtected) {
            val allInLeftZone = keys.all { (it - com.example.MidiState.keyboardTranspose) <= state.splitPoint }
            if (allInLeftZone && keys.size >= 3) {
                com.example.MidiState.confirmRestartProtected = false
            } else {
                return false
            }
        }

        val mode = com.example.MidiState.chordFingeringMode
        val chord = analyzer.detectChord(keys, mode) ?: return false

        val effectiveBass = if (mode == ChordFingeringMode.FINGERED_ON_BASS || mode == ChordFingeringMode.FULL_KEYBOARD) {
            chord.bassKey
        } else {
            chord.rootKey
        }

        val previousChord = state.currentChord.get()
        val previousBass = state.currentBassNote

        state.currentBassNote = effectiveBass
        state.currentChord.set(chord)
        com.example.MidiRhythmState.detectedChord = chord

        if (previousChord != chord || previousBass != effectiveBass) {
            onChordChanged?.invoke(chord, effectiveBass)
            return true
        }
        return false
    }
}

