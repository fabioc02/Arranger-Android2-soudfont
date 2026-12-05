package com.example.domain.midi_core

import com.example.domain.soundfont.model.SoundOutputEngine

/**
 * MIDI DISPATCHER CORE
 * Centralized routing hub supporting Yamaha PSR-S750 hardware and C++ Oboe / SoundFont synthesizer.
 */
object MidiDispatcher {

    private fun hasTrackSoundFont(channel: Int): Boolean {
        val tracks = com.example.MidiRhythmState.tracks
        for (i in 0 until tracks.size) {
            val t = tracks[i]
            if (t.channel - 1 == channel && t.soundFontVoice != null) return true
        }
        return false
    }

    fun isSoundFontChannel(channel: Int): Boolean {
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL ||
            channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
            return com.example.MidiState.soundFontSynth.isChannelSoundFont(channel) ||
                com.example.MidiState.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE
        }
        val ve = com.example.domain.models.VoiceEngine.channels.getOrNull(channel)
        if (ve != null && !ve.isEnabled) {
            return false
        }
        if (com.example.MidiState.soundFontSynth.isChannelSoundFont(channel)) return true
        if (com.example.MidiState.voiceManager?.isChannelSoundFont(channel) == true) return true
        if (ve != null && ve.isEnabled && ve.isSoundFontMode && ve.soundFontVoice != null) return true
        if (hasTrackSoundFont(channel)) return true
        return false
    }

    fun hasExplicitSoundFont(channel: Int): Boolean {
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL ||
            channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
            return com.example.MidiState.soundFontSynth.isChannelSoundFont(channel)
        }
        val ve = com.example.domain.models.VoiceEngine.channels.getOrNull(channel)
        if (ve != null && !ve.isEnabled) {
            return false
        }
        if (com.example.MidiState.soundFontSynth.isChannelSoundFont(channel)) return true
        if (com.example.MidiState.voiceManager?.isChannelSoundFont(channel) == true) return true
        if (ve != null && ve.isEnabled && ve.isSoundFontMode && ve.soundFontVoice != null) return true
        return hasTrackSoundFont(channel)
    }

    private fun dispatchInternalNoteOn(channel: Int, note: Int, velocity: Int) {
        // O(1) fast path: channel voice already bound in SoundFontSynthEngine
        if (!com.example.MidiState.soundFontSynth.isChannelSoundFont(channel) && channel in 0..15) {
            var sf = com.example.domain.models.VoiceEngine.channels.getOrNull(channel)?.let { ve ->
                if (ve.isEnabled && ve.isSoundFontMode) ve.soundFontVoice else null
            } ?: com.example.MidiState.voiceManager?.let { vm ->
                if (vm.isChannelSoundFont(channel)) vm.channelSoundFontRemap[channel] else null
            }
            if (sf == null) {
                val tracks = com.example.MidiRhythmState.tracks
                for (i in 0 until tracks.size) {
                    val t = tracks[i]
                    if (t.channel - 1 == channel) {
                        sf = t.soundFontVoice
                        break
                    }
                }
            }
            if (sf != null) {
                com.example.MidiState.soundFontSynth.setChannelVoice(channel, sf)
            }
        }
        // Always route through soundFontSynth.noteOn so it verifies C++ zone sync (syncedChannelKeys)
        // and immediately delegates to NativeAudioBridge.noteOn in O(1) when Oboe is active!
        com.example.MidiState.soundFontSynth.noteOn(channel, note, velocity)
    }

    private fun dispatchInternalNoteOff(channel: Int, note: Int) {
        if (com.example.MidiState.oboeAudioBackend.isNativeActive) {
            com.example.domain.audio.NativeAudioBridge.noteOff(channel, note)
        } else {
            com.example.MidiState.soundFontSynth.noteOff(channel, note)
        }
    }

    private fun dispatchInternalControlChange(channel: Int, cc: Int, value: Int) {
        // soundFontSynth.controlChange already forwards once to NativeAudioBridge (avoid duplicate queue entries!)
        com.example.MidiState.soundFontSynth.controlChange(channel, cc, value)
    }

    fun sendNoteOn(channel: Int, note: Int, velocity: Int, targetTimeNs: Long = 0L) {
        if (channel in 0..15 && com.example.domain.models.VoiceEngine.channels.getOrNull(channel)?.isEnabled == false) {
            return
        }
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL) {
            dispatchInternalNoteOn(channel, note, velocity)
            return
        }
        val hasSf = hasExplicitSoundFont(channel)
        when (com.example.MidiState.soundOutputEngine) {
            SoundOutputEngine.SOUNDFONT_INTERNAL -> {
                if (hasSf || channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
                    dispatchInternalNoteOn(channel, note, velocity)
                } else {
                    // Canal configurado para voz do PSR-S750 (sem SoundFont endereçado):
                    // transmite via USB MIDI para o teclado físico (essencial com Local OFF ativo no app)!
                    val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
                    com.example.MidiState.sendNoteOn(hwCh, note, velocity, targetTimeNs)
                }
            }
            SoundOutputEngine.YAMAHA_HARDWARE -> {
                if (hasSf) {
                    dispatchInternalNoteOn(channel, note, velocity)
                }
                if (!hasSf || com.example.MidiState.midiInputPorts.isNotEmpty()) {
                    val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
                    com.example.MidiState.sendNoteOn(hwCh, note, velocity, targetTimeNs)
                }
            }
            SoundOutputEngine.HYBRID_BOTH -> {
                if (hasSf) {
                    dispatchInternalNoteOn(channel, note, velocity)
                }
                if (!hasSf || com.example.MidiState.midiInputPorts.isNotEmpty()) {
                    val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
                    com.example.MidiState.sendNoteOn(hwCh, note, velocity, targetTimeNs)
                }
            }
        }
    }

    fun sendNoteOff(channel: Int, note: Int, velocity: Int, targetTimeNs: Long = 0L) {
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL) {
            dispatchInternalNoteOff(channel, note)
            return
        }
        val hasSf = hasExplicitSoundFont(channel)
        when (com.example.MidiState.soundOutputEngine) {
            SoundOutputEngine.SOUNDFONT_INTERNAL -> {
                if (hasSf || channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
                    dispatchInternalNoteOff(channel, note)
                } else {
                    val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
                    com.example.MidiState.sendNoteOff(hwCh, note, velocity, targetTimeNs)
                }
            }
            SoundOutputEngine.YAMAHA_HARDWARE -> {
                if (hasSf) {
                    dispatchInternalNoteOff(channel, note)
                }
                if (!hasSf || com.example.MidiState.midiInputPorts.isNotEmpty()) {
                    val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
                    com.example.MidiState.sendNoteOff(hwCh, note, velocity, targetTimeNs)
                }
            }
            SoundOutputEngine.HYBRID_BOTH -> {
                if (hasSf) {
                    dispatchInternalNoteOff(channel, note)
                }
                if (!hasSf || com.example.MidiState.midiInputPorts.isNotEmpty()) {
                    val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
                    com.example.MidiState.sendNoteOff(hwCh, note, velocity, targetTimeNs)
                }
            }
        }
    }

    fun sendControlChange(channel: Int, cc: Int, value: Int, targetTimeNs: Long = 0L) {
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)

        if (channel in 0..15 && (engine != SoundOutputEngine.SOUNDFONT_INTERNAL || !hasSf)) {
            com.example.MidiState.sendControlChange(channel, cc, value, targetTimeNs)
        }
        if (engine != SoundOutputEngine.YAMAHA_HARDWARE || hasSf) {
            dispatchInternalControlChange(channel, cc, value)
        }
    }

    fun sendProgramChange(channel: Int, bankMsb: Int, bankLsb: Int, program: Int) {
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)

        if (channel in 0..15 && (engine != SoundOutputEngine.SOUNDFONT_INTERNAL || !hasSf)) {
            com.example.MidiState.sendProgramChange(channel, bankMsb, bankLsb, program)
        }
        if (engine != SoundOutputEngine.YAMAHA_HARDWARE || hasSf) {
            com.example.MidiState.soundFontSynth.bankSelect(channel, bankMsb)
            com.example.MidiState.soundFontSynth.programChange(channel, program)
            com.example.domain.audio.NativeAudioBridge.programChange(channel, program)
        }
    }

    fun sendPitchBend(channel: Int, lsb: Int, msb: Int, targetTimeNs: Long = 0L) {
        // Never allow Pitch Bend on drum channels
        if (com.example.MidiState.soundFontSynth.isChannelDrum(channel) ||
            channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL
        ) {
            return
        }
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)
        val bendVal = (msb shl 7) or lsb

        if (channel in 0..15 && (engine != SoundOutputEngine.SOUNDFONT_INTERNAL || !hasSf)) {
            com.example.MidiState.sendPitchBend(channel, lsb, msb, targetTimeNs)
        }
        if (engine != SoundOutputEngine.YAMAHA_HARDWARE || hasSf) {
            com.example.MidiState.soundFontSynth.pitchBend(channel, bendVal)
        }
    }

    fun sendSysEx(data: ByteArray) {
        com.example.MidiState.sendSysEx(data)
        if (com.example.MidiState.soundOutputEngine != SoundOutputEngine.YAMAHA_HARDWARE) {
            com.example.MidiState.soundFontSynth.sysEx(data)
        }
    }
}
