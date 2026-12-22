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
        val engine = com.example.MidiState.soundOutputEngine
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL) {
            return true
        }
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
            return engine == SoundOutputEngine.SOUNDFONT_INTERNAL ||
                (engine == SoundOutputEngine.HYBRID_BOTH && com.example.MidiState.soundFontSynth.isChannelSoundFont(channel))
        }
        if (engine == SoundOutputEngine.YAMAHA_HARDWARE) {
            return false
        }
        val ve = com.example.domain.models.VoiceEngine.channels.getOrNull(channel)
        if (ve != null && !ve.isEnabled) {
            return false
        }
        return hasExplicitSoundFont(channel)
    }

    fun hasExplicitSoundFont(channel: Int): Boolean {
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL ||
            channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
            return com.example.MidiState.soundFontSynth.isChannelSoundFont(channel)
        }
        if (com.example.MidiState.soundFontSynth.isChannelSoundFont(channel)) return true
        if (com.example.MidiState.voiceManager?.isChannelSoundFont(channel) == true) return true
        val ve = com.example.domain.models.VoiceEngine.channels.getOrNull(channel)
        if (ve != null && ve.isSoundFontMode && ve.soundFontVoice != null) return true
        return hasTrackSoundFont(channel)
    }

    private fun shouldSendToInternal(channel: Int, hasSf: Boolean, engine: SoundOutputEngine): Boolean {
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL) {
            return true
        }
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) {
            return engine == SoundOutputEngine.SOUNDFONT_INTERNAL ||
                (engine == SoundOutputEngine.HYBRID_BOTH && hasSf)
        }
        return when (engine) {
            SoundOutputEngine.YAMAHA_HARDWARE -> false
            SoundOutputEngine.HYBRID_BOTH -> hasSf
            SoundOutputEngine.SOUNDFONT_INTERNAL -> hasSf
        }
    }

    private fun shouldSendControllerToHardware(channel: Int, hasSf: Boolean, engine: SoundOutputEngine): Boolean {
        if (channel !in 0..15) return false
        return when (engine) {
            SoundOutputEngine.SOUNDFONT_INTERNAL -> false
            SoundOutputEngine.YAMAHA_HARDWARE -> true
            SoundOutputEngine.HYBRID_BOTH -> !hasSf
        }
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

    private fun shouldSendNoteToHardware(channel: Int, hasSf: Boolean, engine: SoundOutputEngine): Boolean {
        if (engine == SoundOutputEngine.SOUNDFONT_INTERNAL) {
            return false
        }
        if (channel in 0..3 && !com.example.MidiRhythmState.isLocalControlOff && !com.example.domain.midi.GlobalMidiRouter.enableLiveMidiEcho) {
            // Quando Local Control está ON no Yamaha PSR-S750, as teclas físicas já soam nativamente no teclado
            // pelo Canal 1 (Right 1). Reenviar NoteOn/NoteOff de volta pelos canais 0..3 via USB MIDI gera
            // transmissão duplicada em dois canais e trava notas no hardware!
            return false
        }
        return when (engine) {
            SoundOutputEngine.SOUNDFONT_INTERNAL -> false
            SoundOutputEngine.YAMAHA_HARDWARE -> true
            SoundOutputEngine.HYBRID_BOTH -> !hasSf
        }
    }

    fun sendNoteOn(channel: Int, note: Int, velocity: Int, targetTimeNs: Long = 0L) {
        if (channel in 0..15 && com.example.domain.models.VoiceEngine.channels.getOrNull(channel)?.isEnabled == false) {
            return
        }
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL) {
            dispatchInternalNoteOn(channel, note, velocity)
            return
        }
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)
        if (shouldSendToInternal(channel, hasSf, engine)) {
            dispatchInternalNoteOn(channel, note, velocity)
        }
        if (shouldSendNoteToHardware(channel, hasSf, engine)) {
            val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
            com.example.MidiState.sendNoteOn(hwCh, note, velocity, targetTimeNs)
        }
    }

    fun sendNoteOff(channel: Int, note: Int, velocity: Int, targetTimeNs: Long = 0L) {
        if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.PREVIEW_CHANNEL) {
            dispatchInternalNoteOff(channel, note)
            return
        }
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)
        val hasActiveVoice = com.example.MidiState.soundFontSynth.hasActiveVoiceOnChannel(channel)
        if (com.example.MidiState.oboeAudioBackend.isNativeActive || hasActiveVoice || shouldSendToInternal(channel, hasSf, engine)) {
            dispatchInternalNoteOff(channel, note)
        }
        val hwCh = if (channel == com.example.domain.soundfont.synth.SoundFontSynthEngine.METRONOME_CHANNEL) 9 else channel
        val isHwNoteActive = hwCh in 0..15 && com.example.MidiState.safetyManager.isNoteActive(hwCh, note)
        if (isHwNoteActive || shouldSendNoteToHardware(channel, hasSf, engine)) {
            com.example.MidiState.sendNoteOff(hwCh, note, velocity, targetTimeNs)
        }
    }

    fun sendControlChange(channel: Int, cc: Int, value: Int, targetTimeNs: Long = 0L) {
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)

        if (shouldSendControllerToHardware(channel, hasSf, engine)) {
            com.example.MidiState.sendControlChange(channel, cc, value, targetTimeNs)
        }
        val isSafetyReleaseCc = (cc == 64 && value == 0) || (cc == 66 && value == 0) || cc == 120 || cc == 123
        if (shouldSendToInternal(channel, hasSf, engine) ||
            (isSafetyReleaseCc && (com.example.MidiState.oboeAudioBackend.isNativeActive || com.example.MidiState.soundFontSynth.hasActiveVoiceOnChannel(channel)))
        ) {
            dispatchInternalControlChange(channel, cc, value)
        }
    }

    fun sendProgramChange(channel: Int, bankMsb: Int, bankLsb: Int, program: Int) {
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)

        if (shouldSendControllerToHardware(channel, hasSf, engine)) {
            com.example.MidiState.sendProgramChange(channel, bankMsb, bankLsb, program)
        }
        if (shouldSendToInternal(channel, hasSf, engine)) {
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

        if (shouldSendControllerToHardware(channel, hasSf, engine)) {
            com.example.MidiState.sendPitchBend(channel, lsb, msb, targetTimeNs)
        }
        if (shouldSendToInternal(channel, hasSf, engine)) {
            com.example.MidiState.soundFontSynth.pitchBend(channel, bendVal)
        }
    }

    fun sendChannelPressure(channel: Int, pressure: Int, targetTimeNs: Long = 0L) {
        val engine = com.example.MidiState.soundOutputEngine
        val hasSf = hasExplicitSoundFont(channel)
        if (shouldSendControllerToHardware(channel, hasSf, engine)) {
            com.example.MidiState.sendChannelPressure(channel, pressure, targetTimeNs)
        }
    }

    fun sendSysEx(data: ByteArray) {
        val engine = com.example.MidiState.soundOutputEngine
        if (engine != SoundOutputEngine.SOUNDFONT_INTERNAL) {
            com.example.MidiState.sendSysEx(data)
        }
        if (engine != SoundOutputEngine.YAMAHA_HARDWARE) {
            com.example.MidiState.soundFontSynth.sysEx(data)
        }
    }
}
