package com.example.domain.models

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.MidiState

class ChannelVoiceState(val channel: Int) {
    var msb by mutableStateOf(0)
    var lsb by mutableStateOf(113)
    var pc by mutableStateOf(0)
    var voiceName by mutableStateOf("GrandPiano")
    var volume by mutableStateOf(100)
    var pan by mutableStateOf(64)
    var reverb by mutableStateOf(0)
    var chorus by mutableStateOf(0)
    var dsp by mutableStateOf(0)
    var octaveShift by mutableStateOf(0) // -3 .. +3 oitavas individuais por parte
    var semitoneShift by mutableStateOf(0) // -12 .. +12 semitons individuais por parte
    val totalSemitoneShift: Int
        get() = (octaveShift * 12) + semitoneShift
    var isEnabled by mutableStateOf(true)

    // Interchangeable mode (PSR-S750 hardware vs SoundFonts)
    var isSoundFontMode by mutableStateOf(false)
    var soundFontVoice by mutableStateOf<com.example.domain.soundfont.model.SoundFontVoice?>(null)

    fun sendVoiceConfigToDevice() {
        if (channel == VoiceEngine.CH_LEFT) {
            MidiState.isLeftSplitEnabled = isEnabled
            if (isEnabled && MidiState.voice3Assignment != 1 && MidiState.voice3Assignment != 2) {
                MidiState.voice3Assignment = 1
            }
        }
        if (!isEnabled) return
        if (isSoundFontMode) {
            val sf = soundFontVoice
            if (sf != null) {
                if (MidiState.voiceManager != null) {
                    MidiState.voiceManager?.setSoundFontMapping(channel, sf)
                } else {
                    MidiState.soundFontSynth.setChannelVoice(channel, sf)
                }
                MidiState.soundFontSynth.controlChange(channel, 7, volume)
                MidiState.soundFontSynth.controlChange(channel, 10, pan)
                MidiState.soundFontSynth.controlChange(channel, 91, reverb)
                MidiState.soundFontSynth.controlChange(channel, 93, chorus)
                MidiState.soundFontSynth.controlChange(channel, 94, dsp)
            } else {
                MidiState.voiceManager?.setVoiceMode(channel, com.example.domain.arranger.ChannelVoiceMode.SOUNDFONT)
            }
        } else {
            MidiState.voiceManager?.setVoiceMode(channel, com.example.domain.arranger.ChannelVoiceMode.YAMAHA_HARDWARE)
            MidiState.soundFontSynth.setChannelVoice(channel, null)
            MidiState.sendProgramChange(channel, msb, lsb, pc)
            MidiState.sendControlChange(channel, 7, volume)
            MidiState.sendControlChange(channel, 11, 127)
            MidiState.sendControlChange(channel, 10, pan)
            MidiState.sendControlChange(channel, 91, reverb)
            MidiState.sendControlChange(channel, 93, chorus)
            MidiState.sendControlChange(channel, 94, dsp)
        }
    }

    fun sendControlChange(cc: Int, value: Int) {
        if (isSoundFontMode && soundFontVoice != null) {
            MidiState.soundFontSynth.controlChange(channel, cc, value)
            com.example.domain.audio.NativeAudioBridge.controlChange(channel, cc, value)
        }
        MidiState.sendControlChange(channel, cc, value)
    }
}

object VoiceEngine {
    val channels = Array(16) { ChannelVoiceState(it) }

    // Variables for standard parts (configurable)
    var CH_RIGHT1 by mutableStateOf(0) // Channel 1 (0-based, V1 Upper 1)
    var CH_RIGHT2 by mutableStateOf(1) // Channel 2 (0-based, V2 Upper 2)
    var CH_LEFT by mutableStateOf(2)   // Channel 3 (0-based, V3 Lower Pad +1/+2oct)
    var CH_RIGHT3 by mutableStateOf(3) // Channel 4 (0-based, V4 Piano Attack Transient / 4th Layer OMB10)

    init {
        // Init default voices for PSR-S750 Live Keyboard Parts (Channels 1..4)
        channels[CH_RIGHT1].msb = 0
        channels[CH_RIGHT1].lsb = 113
        channels[CH_RIGHT1].pc = 0 // GrandPiano
        channels[CH_RIGHT1].voiceName = "GrandPiano"

        channels[CH_RIGHT2].msb = 0
        channels[CH_RIGHT2].lsb = 114
        channels[CH_RIGHT2].pc = 0 // WarmGrand
        channels[CH_RIGHT2].voiceName = "WarmGrand"
        channels[CH_RIGHT2].isEnabled = false // Layer 2 off by default until enabled

        channels[CH_LEFT].msb = 0
        channels[CH_LEFT].lsb = 112
        channels[CH_LEFT].pc = 32 // AcousticBass
        channels[CH_LEFT].voiceName = "AcousticBass"
        channels[CH_LEFT].isEnabled = false // Left Split off by default (Full Keyboard mode like PSR-S750)

        channels[CH_RIGHT3].msb = 0
        channels[CH_RIGHT3].lsb = 0
        channels[CH_RIGHT3].pc = 0 // Acoustic Grand Piano (V4 Transient)
        channels[CH_RIGHT3].voiceName = "Acoustic Grand Piano"
        channels[CH_RIGHT3].volume = 50
        channels[CH_RIGHT3].isEnabled = false // Layer 4 off by default until a 4-voice MultiVoice is selected

        // Unused channels 5..8 disabled by default so they never send spurious GrandPiano PC
        for (ch in 4..7) {
            channels[ch].isEnabled = false
        }

        // Standard Yamaha accompaniment defaults for Channels 9..16 (indices 8..15)
        channels[8].apply { msb = 127; lsb = 0; pc = 0; voiceName = "StandardKit1"; volume = 125 }
        channels[9].apply { msb = 127; lsb = 0; pc = 0; voiceName = "StandardKit1"; volume = 125 }
        channels[10].apply { msb = 0; lsb = 112; pc = 33; voiceName = "FingerBass"; volume = 125 }
        channels[11].apply { msb = 0; lsb = 112; pc = 0; voiceName = "GrandPiano"; volume = 122 }
        channels[12].apply { msb = 0; lsb = 112; pc = 27; voiceName = "CleanGuitar"; volume = 122 }
        channels[13].apply { msb = 0; lsb = 112; pc = 88; voiceName = "Fantasy"; volume = 120 }
        channels[14].apply { msb = 0; lsb = 112; pc = 61; voiceName = "BrassSection"; volume = 122 }
        channels[15].apply { msb = 0; lsb = 112; pc = 48; voiceName = "Strings"; volume = 122 }
    }

    fun syncFromVoiceManager(vm: com.example.domain.arranger.VoiceManager) {
        for (ch in 0..15) {
            val state = channels[ch]
            val sf = vm.channelSoundFontRemap[ch]
            val mode = vm.channelVoiceMode[ch]
            if (mode == com.example.domain.arranger.ChannelVoiceMode.SOUNDFONT) {
                state.isSoundFontMode = true
                if (sf != null) {
                    state.soundFontVoice = sf
                    state.voiceName = sf.name
                    state.isEnabled = true
                    if (ch == CH_LEFT) {
                        MidiState.isLeftSplitEnabled = true
                    }
                }
            } else {
                state.isSoundFontMode = false
                if (ch == CH_LEFT) {
                    state.isEnabled = false
                    MidiState.isLeftSplitEnabled = false
                } else if (ch == CH_RIGHT2 || ch == CH_RIGHT3) {
                    state.isEnabled = false
                }
                vm.channelRemap[ch]?.let { yv ->
                    state.voiceName = yv.name
                    state.msb = yv.msb
                    state.lsb = yv.lsb
                    state.pc = yv.pc
                }
            }
            vm.channelVolumes[ch]?.let { state.volume = it }
            vm.channelPans[ch]?.let { state.pan = it }
            vm.channelReverbs[ch]?.let { state.reverb = it }
            vm.channelChoruses[ch]?.let { state.chorus = it }
        }
    }

    /**
     * Envia os timbres das 4 partes ao vivo (Right 1, Right 2, Left, Right 3 = canais 0..3).
     */
    fun sendLivePartsToDevice() {
        for (ch in 0..3) {
            channels[ch].sendVoiceConfigToDevice()
        }
    }

    /**
     * Sincroniza os canais de acompanhamento (8..15 = MIDI Ch 9..16) a partir das tracks do ritmo
     * e envia tanto as partes ao vivo (0..3) quanto as tracks do ritmo sem NUNCA sobrescrever
     * o Baixo ou Acordes com GrandPiano padrão.
     */
    fun sendAllToDevice() {
        sendLivePartsToDevice()
        val rhythmTracks = com.example.MidiRhythmState.tracks
        if (rhythmTracks.isNotEmpty()) {
            rhythmTracks.forEach { trk ->
                com.example.MidiRhythmState.applyTrackVoice(trk, force = true)
            }
        } else {
            for (ch in 8..15) {
                channels[ch].sendVoiceConfigToDevice()
            }
        }
    }

    fun mutePanelParts() {
        // Safe no-op: PSR-S750 ignores CC 122 for keyboard parts, and sending CC 7/11 = 0
        // chokes synthesizer envelopes causing squawking/distorted transients.
    }

    fun restorePanelParts() {
        // Restore standard full expression and configured volumes
        for (i in 0..3) {
            MidiState.sendControlChange(i, 7, channels[i].volume)
            MidiState.sendControlChange(i, 11, 127)
        }
    }
}
