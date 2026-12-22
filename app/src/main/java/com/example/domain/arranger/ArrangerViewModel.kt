package com.example.domain.arranger

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.domain.models.StyFile
import com.example.domain.models.StyleSection

import com.example.domain.midi_core.MidiMappingManager
import com.example.domain.arranger.VoiceManager

import com.example.domain.midi_core.MidiAction
import com.example.MidiState

import com.example.domain.models.Chord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class ArrangerViewModel(application: Application) : AndroidViewModel(application) {
    val state = ArrangerCoreState()
    
    val engine = ArrangerEngine(state, ppq = 1920) // Using default standard PPQ

    
    val midiMappingManager = MidiMappingManager(application)
    val voiceManager = VoiceManager(application)



    private val _currentTick = MutableStateFlow(0)
    val currentTick: StateFlow<Int> = _currentTick

    private val _currentBeat = MutableStateFlow(0)
    val currentBeat: StateFlow<Int> = _currentBeat
    
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying
    
    private val _currentSection = MutableStateFlow(StyleSection.MainA)
    val currentSection: StateFlow<StyleSection> = _currentSection

    private val _currentChord = MutableStateFlow<Chord?>(null)
    val currentChord: StateFlow<Chord?> = _currentChord
    
    private val _bpm = MutableStateFlow(120f)
    val bpm: StateFlow<Float> = _bpm

    
    
    private val _metronomeEnabled = MutableStateFlow(false)
    val metronomeEnabled: StateFlow<Boolean> = _metronomeEnabled

    private val _autoFillEnabled = MutableStateFlow(false)
    val autoFillEnabled: StateFlow<Boolean> = _autoFillEnabled

    private val rawMidiListener: (ByteArray) -> Unit = { msg ->
        val isArranger = MidiState.currentTab == "arranger"
        val isCreator = MidiState.currentTab == "creator"
        val isMidiSettings = MidiState.currentTab == "midi"

        if (isArranger || isCreator || isMidiSettings) {
            val action = midiMappingManager.onRawMidiMessage(msg)
            if (action != null) {
                if (isArranger) {
                    executeMidiAction(action)
                } else if (isCreator) {
                    com.example.MidiRhythmState.executeMidiAction(action)
                }
            }
        }
    }

    private val activeChordKeyChannel = IntArray(128) { -1 }
    private val activeChordKeyChannelMask = IntArray(128) { 0 }

    private val noteMidiListener: (Int, Int, Int) -> Unit = { status, data1, data2 ->
        if ((MidiState.currentTab == "arranger" || MidiState.isArrangerMode) && !com.example.MidiRhythmState.isRecording) {
            val command = status and 0xF0
            val channel = status and 0x0F
            val isNoteOn = command == 0x90 && data2 > 0
            val isNoteOff = command == 0x80 || (command == 0x90 && data2 == 0)

            if ((isNoteOn || isNoteOff) && (channel in 0..3)) {
                val safePitch = data1 and 0x7F
                val chBit = 1 shl channel
                val isFullKeyboard = MidiState.chordFingeringMode == com.example.domain.models.ChordFingeringMode.FULL_KEYBOARD
                val isLeftHand = isFullKeyboard || data1 <= MidiState.splitPoint
                if (isNoteOn && isLeftHand) {
                    val prevCh = activeChordKeyChannel[safePitch]
                    activeChordKeyChannelMask[safePitch] = activeChordKeyChannelMask[safePitch] or chBit
                    if (prevCh == -1 || prevCh == channel) {
                        activeChordKeyChannel[safePitch] = channel
                        state.splitPoint = MidiState.splitPoint
                        engine.chordDetector.processNoteOn(data1, data2, channel)
                    }
                } else if (isNoteOff) {
                    val prevCh = activeChordKeyChannel[safePitch]
                    val nextMask = activeChordKeyChannelMask[safePitch] and chBit.inv()
                    activeChordKeyChannelMask[safePitch] = nextMask
                    if (prevCh != -1 && (prevCh == channel || nextMask == 0)) {
                        activeChordKeyChannel[safePitch] = -1
                        activeChordKeyChannelMask[safePitch] = 0
                        state.splitPoint = MidiState.splitPoint
                        engine.chordDetector.processNoteOff(data1, channel)
                    }
                }
            }
        }
    }

    init {
        engine.voiceManager = voiceManager
        com.example.MidiState.voiceManager = voiceManager
        com.example.domain.metronome.MetronomeConfig.init(application)
        state.metronomeEnabled.set(com.example.domain.metronome.MetronomeConfig.enabled)
        state.autoFillEnabled.set(false) // Garante Auto Fill desativado ao iniciar

        MidiState.rawMidiListeners.add(rawMidiListener)
        MidiState.midiListeners.add(noteMidiListener)

        viewModelScope.launch {
            voiceManager.applyLoadedMappingsToEngine()
            var lastWasPlaying = false
            while (true) {
                val creatorPlaying = com.example.MidiRhythmState.isPlaying
                val playing = state.isPlaying.get() || creatorPlaying
                if (playing || lastWasPlaying) {
                    val tick = if (creatorPlaying) com.example.MidiRhythmState.currentTick else state.currentTick.get()
                    _currentTick.value = tick
                    val beat = (tick / 1920).coerceAtLeast(0)
                    if (_currentBeat.value != beat) {
                        _currentBeat.value = beat
                    }
                }
                lastWasPlaying = playing
                _isPlaying.value = playing
                if (creatorPlaying) {
                    val mappedSec = when (com.example.MidiRhythmState.currentSection) {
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
                    _currentSection.value = mappedSec
                    val creatorDetected = com.example.MidiRhythmState.detectedChord
                    val mainDetectedChord = state.currentChord.get()
                    if (creatorDetected != null && creatorDetected != mainDetectedChord) {
                        state.currentChord.set(creatorDetected)
                        state.currentBassNote = creatorDetected.bassKey
                    }
                    _currentChord.value = creatorDetected ?: mainDetectedChord
                    _bpm.value = com.example.MidiRhythmState.bpm
                } else {
                    _currentSection.value = state.currentSection.get()
                    _currentChord.value = state.currentChord.get() ?: com.example.MidiRhythmState.detectedChord
                    _bpm.value = state.bpm
                }
                _metronomeEnabled.value = state.metronomeEnabled.get() || com.example.domain.metronome.MetronomeConfig.enabled
                _autoFillEnabled.value = state.autoFillEnabled.get()
                kotlinx.coroutines.delay(66) // ~15 fps lightweight telemetry (isolated from full-screen UI)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        MidiState.rawMidiListeners.remove(rawMidiListener)
        MidiState.midiListeners.remove(noteMidiListener)
        engine.stop()
    }

    fun toggleMetronome() {
        val current = state.metronomeEnabled.get() || com.example.domain.metronome.MetronomeConfig.enabled
        val newVal = !current
        state.metronomeEnabled.set(newVal)
        com.example.domain.metronome.MetronomeConfig.enabled = newVal
        com.example.domain.metronome.MetronomeConfig.save(getApplication())
        _metronomeEnabled.value = newVal
    }

    fun setMetronomeEnabled(enabled: Boolean) {
        state.metronomeEnabled.set(enabled)
        com.example.domain.metronome.MetronomeConfig.enabled = enabled
        com.example.domain.metronome.MetronomeConfig.save(getApplication())
        _metronomeEnabled.value = enabled
    }

    fun toggleAutoFill() {
        val next = !state.autoFillEnabled.get()
        state.autoFillEnabled.set(next)
        _autoFillEnabled.value = next
    }

    private fun executeMidiAction(action: MidiAction) {
        when (action) {
            MidiAction.START_STOP -> if (state.isPlaying.get() || com.example.MidiRhythmState.isPlaying) stop() else play()
            MidiAction.START -> play()
            MidiAction.STOP -> stop()
            MidiAction.MAIN_A -> setSection(StyleSection.MainA)
            MidiAction.MAIN_B -> setSection(StyleSection.MainB)
            MidiAction.MAIN_C -> setSection(StyleSection.MainC)
            MidiAction.MAIN_D -> setSection(StyleSection.MainD)
            MidiAction.FILL_A -> setSection(StyleSection.FillInAA)
            MidiAction.FILL_B -> setSection(StyleSection.FillInBB)
            MidiAction.FILL_C -> setSection(StyleSection.FillInCC)
            MidiAction.FILL_D -> setSection(StyleSection.FillInDD)
            MidiAction.BREAK -> setSection(StyleSection.Break)
            MidiAction.AUTO_FILL -> toggleAutoFill()
            MidiAction.INTRO_A -> setSection(StyleSection.IntroA)
            MidiAction.INTRO_B -> setSection(StyleSection.IntroB)
            MidiAction.INTRO_C -> setSection(StyleSection.IntroC)
            MidiAction.ENDING_A -> setSection(StyleSection.EndingA)
            MidiAction.ENDING_B -> setSection(StyleSection.EndingB)
            MidiAction.ENDING_C -> setSection(StyleSection.EndingC)
        }
    }

    fun play() {
        engine.start()
    }
    
    fun stop() {
        if (com.example.MidiRhythmState.isPlaying) {
            com.example.MidiRhythmState.isPlaying = false
            com.example.MidiRhythmState.isPaused = false
            com.example.MidiRhythmState.currentTick = 0
            com.example.MidiRhythmState.uiTick = 0
            com.example.MidiRhythmState.syncPlaybackEngine()
        }
        engine.stop()
    }
    
    fun setBpm(newBpm: Float) {
        if (com.example.MidiRhythmState.isPlaying) {
            com.example.MidiRhythmState.bpm = newBpm
        }
        engine.sendCommand(ArrangerCommand.UpdateBpm(newBpm))
    }
    
    fun setSection(section: StyleSection) {
        if (com.example.MidiRhythmState.isPlaying) {
            val creatorSec = when (section) {
                StyleSection.IntroA -> com.example.StyleSection.INTRO_A
                StyleSection.IntroB -> com.example.StyleSection.INTRO_B
                StyleSection.IntroC -> com.example.StyleSection.INTRO_C
                StyleSection.MainA -> com.example.StyleSection.MAIN_A
                StyleSection.MainB -> com.example.StyleSection.MAIN_B
                StyleSection.MainC -> com.example.StyleSection.MAIN_C
                StyleSection.MainD -> com.example.StyleSection.MAIN_D
                StyleSection.FillInAA -> com.example.StyleSection.FILL_A
                StyleSection.FillInBB -> com.example.StyleSection.FILL_B
                StyleSection.FillInCC -> com.example.StyleSection.FILL_C
                StyleSection.FillInDD -> com.example.StyleSection.FILL_D
                StyleSection.FillInBA, StyleSection.Break -> com.example.StyleSection.BREAK
                StyleSection.EndingA -> com.example.StyleSection.ENDING_A
                StyleSection.EndingB -> com.example.StyleSection.ENDING_B
                StyleSection.EndingC -> com.example.StyleSection.ENDING_C
                else -> com.example.StyleSection.MAIN_A
            }
            com.example.MidiRhythmState.switchSection(creatorSec)
            return
        }
        engine.sendCommand(ArrangerCommand.ChangeSection(section))
    }
    
    fun loadStyle(styFile: StyFile) {
        engine.sendCommand(ArrangerCommand.LoadStyle(styFile))
    }
    
    fun autoFill() {
        toggleAutoFill()
    }
    
    fun pressLeftNote(note: Int) {
        engine.chordDetector.processNoteOn(note, 100, channel = 2)
        if (com.example.MidiRhythmState.isPlaying) {
            val detected = state.currentChord.get()
            if (detected != null) {
                com.example.MidiRhythmState.updateDetectedChordThreadSafe(detected)
            }
        }
    }
    
    fun releaseLeftNote(note: Int) {
        engine.chordDetector.processNoteOff(note, channel = 2)
        if (com.example.MidiRhythmState.isPlaying) {
            val detected = state.currentChord.get()
            if (detected != null) {
                com.example.MidiRhythmState.updateDetectedChordThreadSafe(detected)
            }
        }
    }
    
    fun setLeftHold(enabled: Boolean) {
        engine.sendCommand(ArrangerCommand.ToggleLeftHold(enabled))
    }
}
