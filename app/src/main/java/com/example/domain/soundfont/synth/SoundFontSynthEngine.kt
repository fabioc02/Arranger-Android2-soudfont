package com.example.domain.soundfont.synth

import com.example.MidiState
import com.example.domain.audio.SynthBackend
import com.example.domain.audio.SynthStatistics
import com.example.domain.soundfont.dsp.MasterSoftLimiter
import com.example.domain.soundfont.dsp.StereoChorus
import com.example.domain.soundfont.dsp.StereoReverb
import com.example.domain.soundfont.model.InstrumentZone
import com.example.domain.soundfont.model.LoopMode
import com.example.domain.soundfont.model.SampleBuffer
import com.example.domain.soundfont.model.SoundFontPreset
import com.example.domain.soundfont.model.StereoChannel
import com.example.domain.soundfont.repository.OnDemandSoundFontRepository
import kotlinx.coroutines.launch

/**
 * High-performance polyphonic SoundFont (SF2 & SFZ) software synthesizer engine.
 * Supports:
 * - Real stereo voice pairs (Left & Right samples)
 * - Linear interpolation resampling
 * - Loop points
 * - ADSR amplitude envelope
 * - Yamaha XG Drum Tuning (pitchCoarse, pitchFine, level, pan)
 * - DSP Effects (Stereo Reverb, Stereo Chorus, Soft Limiter)
 */
class SoundFontSynthEngine(
    val repository: OnDemandSoundFontRepository,
    maxPolyphony: Int = 128
) : SynthBackend {

    var polyphonyLimit: Int = maxPolyphony.coerceIn(16, 128)
        set(value) {
            field = value.coerceIn(16, 128)
            for (i in field until voices.size) {
                voices[i].stop()
            }
        }

    fun setPolyphony(limit: Int) {
        polyphonyLimit = limit
    }

    private var sampleRate = 48000
    private var sampleRateF = 48000f

    private enum class EnvState {
        IDLE, ATTACK, DECAY, SUSTAIN, RELEASE
    }

    private class Voice {
        var active = false
        var channel = 0
        var note = 0
        var velocity = 0
        var sampleBuffer: SampleBuffer? = null

        var samplePos = 0.0
        var baseStepRate = 1.0
        var stepRate = 1.0
        var isSustainedByPedal = false

        var isLooped = false
        var loopStart = 0
        var loopEnd = 0

        var gainL = 0.90f
        var gainR = 0.90f
        var reverbSend = 0.0f
        var chorusSend = 0.0f

        var envState = EnvState.IDLE
        var envLevel = 0.0f
        var attackStep = 0.01f
        var decayStep = 0.005f
        var sustainLevel = 1.0f
        var releaseStep = 0.005f

        fun release() {
            if (active && envState != EnvState.RELEASE && envState != EnvState.IDLE) {
                envState = EnvState.RELEASE
            }
        }

        fun stop() {
            active = false
            envState = EnvState.IDLE
            sampleBuffer = null
            isSustainedByPedal = false
        }
    }

    private val voices = Array(128) { Voice() }

    // MIDI Channel States (16 channels)
    private class ChannelState {
        var bankMsb: Int = 0
        var bankLsb: Int = 0
        var program: Int = 0
        var volume: Float = 1.0f // CC 7 defaults to full scale (100%)
        var pan: Float = 0.0f // CC 10: -1.0f to +1.0f
        var expression: Float = 1.0f // CC 11
        var modulation: Float = 0.0f // CC 1: 0.0f to 1.0f
        var sustainPedal: Boolean = false // CC 64
        var reverbSend: Float = 0.0f // CC 91 (0 by default so original SF2 sound is untouched)
        var chorusSend: Float = 0.0f // CC 93
        var dspSend: Float = 0.0f // CC 94
        var pitchBendSemitones: Float = 0.0f
        var currentVibratoOffset: Float = 0.0f
        var isDrumChannel: Boolean = false
        var roundRobinEnabled: Boolean = false
        var activePreset: SoundFontPreset? = null
        var assignedSoundFontVoice: com.example.domain.soundfont.model.SoundFontVoice? = null
    }

    companion object {
        const val PREVIEW_CHANNEL = 16
        const val METRONOME_CHANNEL = 17
    }

    private val channels = Array(18) { ch ->
        ChannelState().apply {
            isDrumChannel = (ch == 9 || ch == 8 || ch == METRONOME_CHANNEL)
            roundRobinEnabled = isDrumChannel
        }
    }

    private fun resolveChannel(channel: Int): Int = when (channel) {
        PREVIEW_CHANNEL -> PREVIEW_CHANNEL
        METRONOME_CHANNEL -> METRONOME_CHANNEL
        else -> channel and 0x0F
    }

    private val synthScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
    private var activePreviewJob: kotlinx.coroutines.Job? = null
    private val channelLoadJobs = arrayOfNulls<kotlinx.coroutines.Job>(18)
    private val syncedChannelKeys = java.util.concurrent.atomic.AtomicReferenceArray<String?>(18)
    private val nativeSyncLock = Any()

    private fun syncPresetToNative(ch: Int, preset: SoundFontPreset?, voiceKey: String, isDrum: Boolean) {
        if (!com.example.domain.audio.NativeAudioBridge.isLoaded) return
        synchronized(nativeSyncLock) {
            if (preset == null) {
                syncedChannelKeys.set(ch, null)
                com.example.domain.audio.NativeAudioBridge.clearChannelZones(ch)
                com.example.domain.audio.NativeAudioBridge.pruneUnusedSamples()
                return
            }

            val assignedVoice = channels[ch].assignedSoundFontVoice
            val hasLoadedZones = preset.zones.any { it.sampleBuffer?.isValid == true }
            if (assignedVoice != null && assignedVoice.fileType == com.example.domain.soundfont.model.SoundFontType.NORD && !hasLoadedZones) {
                if (ch != PREVIEW_CHANNEL && syncedChannelKeys.get(ch) == voiceKey) return
                val ok = com.example.domain.audio.NativeAudioBridge.loadNordFileToChannel(ch, assignedVoice.filePath)
                syncedChannelKeys.set(ch, if (ok) voiceKey else null)
                return
            }

            if (ch != PREVIEW_CHANNEL && syncedChannelKeys.get(ch) == voiceKey && hasLoadedZones) {
                return
            }

            val keyHash = ((voiceKey.hashCode() and 0x7FFF) shl 16)
            // 1. Register sample buffers first (while current channel audio continues playing uninterrupted!)
            for ((zoneIdx, zone) in preset.zones.withIndex()) {
                val buf = zone.sampleBuffer
                if (buf != null && buf.isValid) {
                    val sampleIdxPart = if (buf.id > 0) (buf.id and 0xFFFF) else ((zoneIdx + 1) and 0xFFFF)
                    val uniqueSampleId = keyHash or sampleIdxPart
                    val stereoType = when (buf.stereoChannel) {
                        StereoChannel.LEFT -> 1
                        StereoChannel.RIGHT -> 2
                        else -> 0
                    }
                    if (buf.filePath != null && buf.sampleCount > 0 && buf.data.isEmpty()) {
                        com.example.domain.audio.NativeAudioBridge.registerSampleFromFile(
                            sampleId = uniqueSampleId,
                            filePath = buf.filePath,
                            byteOffset = buf.fileByteOffset,
                            lengthSamples = buf.sampleCount,
                            stereoType = stereoType,
                            sampleRate = buf.sampleRate,
                            rootKey = zone.effectiveRootKey,
                            tuningCents = buf.tuningCents,
                            loopStart = buf.loopStart,
                            loopEnd = buf.loopEnd,
                            isLooped = buf.isLooped
                        )
                    } else if (buf.data.isNotEmpty()) {
                        com.example.domain.audio.NativeAudioBridge.registerSample(
                            sampleId = uniqueSampleId,
                            pcmData = buf.data,
                            stereoType = stereoType,
                            sampleRate = buf.sampleRate,
                            rootKey = zone.effectiveRootKey,
                            tuningCents = buf.tuningCents,
                            loopStart = buf.loopStart,
                            loopEnd = buf.loopEnd,
                            isLooped = buf.isLooped
                        )
                    }
                }
            }

            // 2. Stage all zones in background C++ vector and commit atomically in O(1) without audio dropouts
            com.example.domain.audio.NativeAudioBridge.beginChannelZones(ch)
            var addedZones = 0
            for ((zoneIdx, zone) in preset.zones.withIndex()) {
                val buf = zone.sampleBuffer
                if (buf != null && buf.isValid) {
                    val sampleIdxPart = if (buf.id > 0) (buf.id and 0xFFFF) else ((zoneIdx + 1) and 0xFFFF)
                    val uniqueSampleId = keyHash or sampleIdxPart
                    val loopModeInt = when (zone.loopMode) {
                        LoopMode.CONTINUOUS_LOOP -> 1
                        LoopMode.LOOP_DURING_RELEASE -> 2
                        else -> 0
                    }
                    com.example.domain.audio.NativeAudioBridge.addChannelZone(
                        channel = ch,
                        lowKey = zone.lowKey,
                        highKey = zone.highKey,
                        lowVel = zone.lowVel,
                        highVel = zone.highVel,
                        rootKey = zone.effectiveRootKey,
                        fineTune = zone.fineTuneCents,
                        coarseTune = zone.coarseTuneSemitones,
                        pan = zone.pan,
                        sampleId = uniqueSampleId,
                        loopMode = loopModeInt,
                        attackSec = zone.attackSec,
                        decaySec = zone.decaySec,
                        sustainLevel = zone.sustainLevel,
                        releaseSec = zone.releaseSec,
                        isDrum = isDrum,
                        attenuationDb = zone.attenuationDb,
                        filterCutoffHz = zone.filterCutoffHz,
                        exclusiveClass = zone.exclusiveClass
                    )
                    addedZones++
                }
            }
            com.example.domain.audio.NativeAudioBridge.commitChannelZones(ch, isDrum)

            // 3. Prune any orphaned samples from previous presets
            com.example.domain.audio.NativeAudioBridge.pruneUnusedSamples()
            syncedChannelKeys.set(ch, if (addedZones > 0) voiceKey else null)
        }
    }

    /**
     * Dedicated isolated audition player.
     * Plays through isolated PREVIEW_CHANNEL without mutating or interfering with active rhythm tracks.
     * Safely evicts previous preview sample memory so browsing 70+ SoundFonts never causes OOM or crashes.
     */
    fun auditionVoice(
        voice: com.example.domain.soundfont.model.SoundFontVoice,
        note: Int = 60,
        velocity: Int = 105,
        durationMs: Long = 420
    ) {
        activePreviewJob?.cancel()
        activePreviewJob = synthScope.launch {
            try {
                // Cancel any lingering preview note
                noteOff(PREVIEW_CHANNEL, note)
                com.example.domain.audio.NativeAudioBridge.noteOff(PREVIEW_CHANNEL, note)

                val preset = repository.loadPreviewVoice(voice) ?: return@launch
                val previewChState = channels[PREVIEW_CHANNEL]
                previewChState.assignedSoundFontVoice = voice
                previewChState.activePreset = preset
                previewChState.volume = 1.0f
                previewChState.expression = 1.0f
                val isDrum = voice.category.contains("bateria", ignoreCase = true) || voice.category.contains("drum", ignoreCase = true)
                previewChState.isDrumChannel = isDrum

                syncPresetToNative(PREVIEW_CHANNEL, preset, voice.id, isDrum)
                SoundFontSynthParamsManager.onVoiceAssignedToChannel(PREVIEW_CHANNEL, voice)
                com.example.domain.audio.NativeAudioBridge.controlChange(PREVIEW_CHANNEL, 7, 127)
                com.example.domain.audio.NativeAudioBridge.controlChange(PREVIEW_CHANNEL, 11, 127)

                if (com.example.MidiState.oboeAudioBackend.isNativeActive) {
                    com.example.domain.audio.NativeAudioBridge.noteOn(PREVIEW_CHANNEL, note, velocity)
                    kotlinx.coroutines.delay(durationMs)
                    com.example.domain.audio.NativeAudioBridge.noteOff(PREVIEW_CHANNEL, note)
                } else {
                    noteOn(PREVIEW_CHANNEL, note, velocity)
                    kotlinx.coroutines.delay(durationMs)
                    noteOff(PREVIEW_CHANNEL, note)
                }
                // Wait for release tail, then free PREVIEW_CHANNEL native zones so 76.5 MB preview files don't stay in RAM
                kotlinx.coroutines.delay(800L)
                synchronized(nativeSyncLock) {
                    syncedChannelKeys.set(PREVIEW_CHANNEL, null)
                    channels[PREVIEW_CHANNEL].activePreset = null
                    com.example.domain.audio.NativeAudioBridge.clearChannelZones(PREVIEW_CHANNEL)
                    com.example.domain.audio.NativeAudioBridge.pruneUnusedSamples()
                }
            } catch (t: Throwable) {
                // Ignore cancel/interruption
            }
        }
    }

    fun isChannelDrum(channel: Int): Boolean {
        val ch = resolveChannel(channel)
        return channels[ch].isDrumChannel
    }

    /**
     * Directly binds a channel to a specific SoundFont instrument.
     * Executes heavy file/sample loading asynchronously on Dispatchers.IO so selecting 51.9 MB or 76.5 MB
     * SoundFonts never blocks the Android Main UI thread or triggers an ANR crash.
     */
    fun setChannelVoice(channel: Int, voice: com.example.domain.soundfont.model.SoundFontVoice?) {
        val ch = resolveChannel(channel)
        if (voice != null) {
            val catLower = voice.category.lowercase()
            val nameLower = voice.name.lowercase()
            val isExplicitDrum = voice.bank >= 120 ||
                catLower.contains("bateria") || catLower.contains("drum") || catLower.contains("percuss") ||
                nameLower.contains("drum") || nameLower.contains("kit") || nameLower.contains("bateria") ||
                nameLower.contains("percuss")
            val isExplicitMelodic = catLower.contains("piano") || catLower.contains("baixo") || catLower.contains("bass") ||
                catLower.contains("viol") || catLower.contains("guitar") || catLower.contains("corda") ||
                catLower.contains("string") || catLower.contains("sanfona") || catLower.contains("acordeon") ||
                catLower.contains("accord") || catLower.contains("metal") || catLower.contains("brass") ||
                catLower.contains("sopro") || catLower.contains("wind") || catLower.contains("flute") ||
                catLower.contains("sax") || catLower.contains("synth") || catLower.contains("pad") ||
                catLower.contains("org") || nameLower.startsWith("smp_") || nameLower.startsWith("pno_")
            val isDrum = (ch == METRONOME_CHANNEL) || isExplicitDrum || ((ch == 9 || ch == 8) && !isExplicitMelodic)

            // Fast path: if this exact voice is already loaded/synced or currently loading on this channel, return in O(1)
            // without triggering Compose UI recompositions or redundant JNI ringbuffer commands during style playback!
            if (channels[ch].assignedSoundFontVoice?.id == voice.id &&
                ((channels[ch].activePreset != null && syncedChannelKeys.get(ch) == voice.id) ||
                    channelLoadJobs[ch]?.isActive == true)
            ) {
                return
            }

            channelLoadJobs[ch]?.cancel()
            channels[ch].assignedSoundFontVoice = voice
            channels[ch].isDrumChannel = isDrum
            channels[ch].roundRobinEnabled = isDrum
            com.example.domain.audio.NativeAudioBridge.setChannelDrumMode(ch, isDrum)
            com.example.domain.audio.NativeAudioBridge.setChannelRoundRobinEnabled(ch, isDrum)
            com.example.MidiState.setHardwareChannelRoundRobin(ch, isDrum)
            channels[ch].sustainPedal = false
            channels[ch].reverbSend = 0f
            channels[ch].chorusSend = 0f
            channels[ch].dspSend = 0f
            SoundFontSynthParamsManager.onVoiceAssignedToChannel(ch, voice)

            val job = synthScope.launch {
                try {
                    val file = java.io.File(voice.filePath)
                    if (!file.exists()) {
                        if (channels[ch].assignedSoundFontVoice?.id == voice.id) {
                            channels[ch].assignedSoundFontVoice = null
                            channels[ch].activePreset = null
                            syncPresetToNative(ch, null, "", isDrum)
                        }
                        return@launch
                    }
                    val meta = repository.getCatalogMetadata(voice.filePath)
                    val loadedPreset = if (meta != null) {
                        repository.getOrLoadPreset(meta, voice.bank, voice.program)
                    } else {
                        null
                    }
                    if (channels[ch].assignedSoundFontVoice?.id != voice.id) {
                        return@launch
                    }
                    if (loadedPreset != null) {
                        channels[ch].activePreset = loadedPreset
                        syncPresetToNative(ch, loadedPreset, voice.id, isDrum)
                        SoundFontSynthParamsManager.syncChannelToNative(ch)
                        com.example.domain.audio.NativeAudioBridge.controlChange(ch, 64, 0)
                        val revInt = (channels[ch].reverbSend * 127f).toInt().coerceIn(0, 127)
                        val choInt = (channels[ch].chorusSend * 127f).toInt().coerceIn(0, 127)
                        com.example.domain.audio.NativeAudioBridge.controlChange(ch, 91, revInt)
                        com.example.domain.audio.NativeAudioBridge.controlChange(ch, 93, choInt)
                        val volInt = (channels[ch].volume * 127f).toInt().coerceIn(1, 127)
                        val expInt = (channels[ch].expression * 127f).toInt().coerceIn(1, 127)
                        com.example.domain.audio.NativeAudioBridge.controlChange(ch, 7, volInt)
                        com.example.domain.audio.NativeAudioBridge.controlChange(ch, 11, expInt)
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    // Never clear C++ zones when a previous redundant load job is cancelled!
                    throw ce
                } catch (t: Throwable) {
                    android.util.Log.e("SoundFontSynthEngine", "Error setting voice ${voice.name} on ch $ch: ${t.message}")
                    if (channels[ch].assignedSoundFontVoice?.id == voice.id && channels[ch].activePreset == null) {
                        syncPresetToNative(ch, null, "", isDrum)
                    }
                }
            }
            channelLoadJobs[ch] = job
        } else {
            val hadSfOrPreset = channels[ch].assignedSoundFontVoice != null || channels[ch].activePreset != null
            channelLoadJobs[ch]?.cancel()
            channels[ch].assignedSoundFontVoice = null
            channels[ch].activePreset = null
            channels[ch].program = -1
            if (hadSfOrPreset) {
                channelLoadJobs[ch] = synthScope.launch {
                    syncPresetToNative(ch, null, "", channels[ch].isDrumChannel)
                }
            }
        }
    }

    fun getChannelVoice(channel: Int): com.example.domain.soundfont.model.SoundFontVoice? {
        return channels[resolveChannel(channel)].assignedSoundFontVoice
    }

    fun isChannelSoundFont(channel: Int): Boolean {
        return channels[resolveChannel(channel)].assignedSoundFontVoice != null
    }

    fun hasActiveVoiceOnChannel(channel: Int): Boolean {
        val ch = resolveChannel(channel)
        for (i in 0 until polyphonyLimit) {
            val v = voices[i]
            if (v.active && v.channel == ch) return true
        }
        return false
    }

    // DSP Effects
    private var reverb = StereoReverb(sampleRate)
    private var chorus = StereoChorus(sampleRate)

    // Intermediate render buffers (allocated once, zero garbage collection)
    private var internalBufferL = FloatArray(1024)
    private var internalBufferR = FloatArray(1024)
    private var revSendL = FloatArray(1024)
    private var revSendR = FloatArray(1024)
    private var choSendL = FloatArray(1024)
    private var choSendR = FloatArray(1024)

    override fun initialize(sampleRate: Int, framesPerBuffer: Int) {
        this.sampleRate = sampleRate
        this.sampleRateF = sampleRate.toFloat()
        reverb = StereoReverb(sampleRate)
        chorus = StereoChorus(sampleRate)

        val needed = (framesPerBuffer + 64).coerceAtLeast(1024)
        if (internalBufferL.size < needed) {
            internalBufferL = FloatArray(needed)
            internalBufferR = FloatArray(needed)
            revSendL = FloatArray(needed)
            revSendR = FloatArray(needed)
            choSendL = FloatArray(needed)
            choSendR = FloatArray(needed)
        }
    }

    override fun shutdown() {
        panic()
    }

    override fun loadSoundFont(path: String): Int {
        val file = java.io.File(path)
        val meta = repository.registerSoundFont(file)
        return if (meta != null) 1 else -1
    }

    override fun unloadSoundFont(id: Int) {}

    override fun bankSelect(channel: Int, bank: Int) {
        val ch = channel and 0x0F
        channels[ch].bankMsb = bank
    }

    override fun programChange(channel: Int, program: Int) {
        val ch = channel and 0x0F
        val prevProg = channels[ch].program
        channels[ch].program = program
        if (channels[ch].assignedSoundFontVoice == null) {
            if (prevProg != program) {
                updateChannelPreset(ch)
            }
        }
    }

    private fun updateChannelPreset(ch: Int) {
        val state = channels[ch]
        val bank = state.bankMsb
        val prog = state.program
        val match = repository.findPresetForChannel(ch, bank, prog)
        state.activePreset = match
        if (match != null) {
            val key = "ch_preset_${ch}_${bank}_${prog}"
            if (syncedChannelKeys.get(ch) != key) {
                channelLoadJobs[ch]?.cancel()
                channelLoadJobs[ch] = synthScope.launch {
                    syncPresetToNative(ch, match, key, state.isDrumChannel)
                }
            }
        } else if (syncedChannelKeys.get(ch) != null) {
            syncedChannelKeys.set(ch, null)
            channelLoadJobs[ch]?.cancel()
            channelLoadJobs[ch] = synthScope.launch {
                com.example.domain.audio.NativeAudioBridge.clearChannelZones(ch)
                com.example.domain.audio.NativeAudioBridge.pruneUnusedSamples()
            }
        }
    }

    override fun noteOn(channel: Int, note: Int, velocity: Int) {
        if (velocity == 0) {
            noteOff(channel, note)
            return
        }

        val ch = resolveChannel(channel)
        val nativeActive = com.example.MidiState.oboeAudioBackend.isNativeActive

        // Ultra-fast embedded O(1) path: channel is already synced into native C++ Oboe RAM
        // Zero zone iteration, zero heap allocation, zero locks.
        if (nativeActive && syncedChannelKeys.get(ch) != null) {
            com.example.domain.audio.NativeAudioBridge.noteOn(ch, note, velocity)
            return
        }

        val state = channels[ch]
        var preset = state.activePreset
        val isNordVoice = state.assignedSoundFontVoice?.fileType == com.example.domain.soundfont.model.SoundFontType.NORD
        val hasLoadedSamples = isNordVoice || (preset != null && preset.zones.any { it.sampleBuffer?.isValid == true })
        if ((preset == null || !hasLoadedSamples) && state.assignedSoundFontVoice != null) {
            val activeJob = channelLoadJobs[ch]
            if (activeJob == null || !activeJob.isActive) {
                val voice = state.assignedSoundFontVoice!!
                channelLoadJobs[ch] = synthScope.launch {
                    val meta = repository.getCatalogMetadata(voice.filePath)
                    if (meta != null) {
                        val loaded = repository.getOrLoadPreset(meta, voice.bank, voice.program)
                        state.activePreset = loaded
                        syncPresetToNative(ch, loaded, voice.id, state.isDrumChannel)
                    }
                }
            }
            if (nativeActive) {
                return
            }
        }
        if (preset == null) {
            preset = repository.findPresetForChannel(ch, state.bankMsb, state.program)
        }
        if (preset != null && syncedChannelKeys.get(ch) == null && (channelLoadJobs[ch] == null || !channelLoadJobs[ch]!!.isActive)) {
            val vKey = state.assignedSoundFontVoice?.id ?: "ch_preset_${ch}_${state.bankMsb}_${state.program}"
            synthScope.launch {
                syncPresetToNative(ch, preset, vKey, state.isDrumChannel)
            }
        }

        if (nativeActive) {
            com.example.domain.audio.NativeAudioBridge.noteOn(ch, note, velocity)
            return
        }

        // Hi-Hat Exclusive Class (Choke Group): Closed/Pedal Hi-Hat (42, 44) chokes Open Hi-Hat (46) in 8ms
        if (state.isDrumChannel && (note == 42 || note == 44)) {
            val fastChokeRate = (1.0f / (0.008f * sampleRateF)).coerceIn(0.0001f, 1.0f)
            for (i in 0 until polyphonyLimit) {
                val v = voices[i]
                if (v.active && v.channel == ch && v.note == 46) {
                    v.envState = EnvState.RELEASE
                    if (v.releaseStep < fastChokeRate) {
                        v.releaseStep = fastChokeRate
                    }
                }
            }
        }

        // Strict Monophonic Bass Choke on Accompaniment Bass (MIDI CH 11 / 0-based channel 10):
        // Prevents bass SoundFonts with long release tails from overlapping/muddying during rapid left-hand chord arpeggios.
        if (ch == 10 && !state.isDrumChannel) {
            val fastChokeRate = (1.0f / (0.008f * sampleRateF)).coerceIn(0.0001f, 1.0f)
            for (i in 0 until polyphonyLimit) {
                val v = voices[i]
                if (v.active && v.channel == 10) {
                    v.isSustainedByPedal = false
                    v.envState = EnvState.RELEASE
                    if (v.releaseStep < fastChokeRate) {
                        v.releaseStep = fastChokeRate
                    }
                }
            }
        }

        // 1. Check for Yamaha Drum Key tuning & 4x Round-Robin on drum channel (pure .SF2 zone selection, zero external DSP pitch/pan/gain distortion)
        var drumPitchOffsetSemitones = 0f
        var drumLevelGain = 1.0f
        var drumPanOffset = 0f
        var lookupVelocity = velocity
        val gainVelocity = velocity

        if (state.isDrumChannel) {
            val drumParam = MidiState.liveDrumParams[note]
            if (drumParam != null) {
                // pitchCoarse: 64 = center, pitchFine: 64 = center
                val coarse = drumParam.pitchCoarse - 64
                val fine = drumParam.pitchFine - 64
                drumPitchOffsetSemitones = coarse + (fine / 100.0f)
                drumLevelGain = drumParam.level / 127.0f
                drumPanOffset = (drumParam.pan - 64) / 64.0f
            }
            if (drumRoundRobinEnabled && state.roundRobinEnabled) {
                val has16PointZones = preset?.zones?.any {
                    note in it.lowKey..it.highKey && (it.highVel - it.lowVel) in 12..20
                } == true
                lookupVelocity = selectSf2RoundRobinVelocity(ch, note, velocity, has16PointZones)
            }
        }

        var matchingZones = preset?.findMatchingZones(note, lookupVelocity) ?: emptyList()
        if (matchingZones.isEmpty() && lookupVelocity != gainVelocity) {
            matchingZones = preset?.findMatchingZones(note, gainVelocity) ?: emptyList()
        }

        if (matchingZones.isEmpty()) {
            return
        }

        // Allocate voice for each matching zone (uses gainVelocity so 100% of original MIDI velocity punch is preserved!)
        for (zone in matchingZones) {
            val sample = zone.sampleBuffer
            val zoneAttenGain = if (zone.attenuationDb > 0.01f) {
                Math.pow(10.0, -zone.attenuationDb / 20.0).toFloat()
            } else {
                1.0f
            }
            allocateVoice(
                ch = ch,
                note = note,
                velocity = gainVelocity,
                zone = zone,
                sample = sample,
                drumPitchOffset = drumPitchOffsetSemitones,
                drumLevelGain = drumLevelGain * zoneAttenGain,
                drumPanOffset = drumPanOffset
            )
        }
    }

    private val drumRrStep = Array(18) { ByteArray(128) }
    var drumRoundRobinEnabled: Boolean = true
        private set

    fun setDrumRoundRobin(enabled: Boolean) {
        drumRoundRobinEnabled = enabled
        com.example.domain.audio.NativeAudioBridge.setDrumRoundRobinEnabled(enabled)
    }

    fun setChannelRoundRobin(channel: Int, enabled: Boolean) {
        val ch = resolveChannel(channel)
        channels[ch].roundRobinEnabled = enabled
        com.example.domain.audio.NativeAudioBridge.setChannelRoundRobinEnabled(ch, enabled)
        com.example.MidiState.setHardwareChannelRoundRobin(ch, enabled)
    }

    fun isChannelRoundRobin(channel: Int): Boolean {
        return channels[resolveChannel(channel)].roundRobinEnabled
    }

    fun setChannelDrumMode(channel: Int, isDrum: Boolean) {
        val ch = resolveChannel(channel)
        channels[ch].isDrumChannel = isDrum
        com.example.domain.audio.NativeAudioBridge.setChannelDrumMode(ch, isDrum)
    }

    fun resetDrumRoundRobin() {
        for (c in drumRrStep.indices) {
            drumRrStep[c].fill(0)
        }
        com.example.domain.audio.NativeAudioBridge.resetDrumRoundRobin()
        com.example.MidiState.resetHardwareDrumRoundRobin()
    }

    /**
     * Seletor oficial de Round-Robin para kits .SF2 (seleciona as 4 sub-faixas fisicas do chunk pdta sem alterar pitch/filtro/pan/volume no DSP):
     * - Camada Suave (vel 1..64): lookupVelocity = 8 + rr * 16 (8, 24, 40, 56 -> zonas 1..16, 17..32, 33..48, 49..64)
     * - Camada Forte (vel 65..127): lookupVelocity = 72 + rr * 16 (72, 88, 104, 120 -> zonas 65..80, 81..96, 97..112, 113..127)
     */
    fun selectSf2RoundRobinVelocity(ch: Int, note: Int, vel: Int, has16PointZones: Boolean = true): Int {
        if (vel <= 0) return vel
        val safeCh = ch.coerceIn(0, 17)
        val safeNote = note.coerceIn(0, 127)
        val rr = (drumRrStep[safeCh][safeNote].toInt() + 1) and 3
        drumRrStep[safeCh][safeNote] = rr.toByte()
        return if (has16PointZones) {
            if (vel <= 64) (8 + rr * 16) else (72 + rr * 16)
        } else {
            val base = if (vel <= 64) (1 + ((vel - 1) / 16) * 16) else (65 + ((vel - 65) / 16) * 16)
            (base + rr * 4 + 2).coerceIn(1, 127)
        }
    }

    private fun allocateVoice(
        ch: Int,
        note: Int,
        velocity: Int,
        zone: InstrumentZone?,
        sample: SampleBuffer?,
        drumPitchOffset: Float,
        drumLevelGain: Float,
        drumPanOffset: Float
    ) {
        val state = channels[ch]

        // Find free voice or steal oldest in release within polyphonyLimit
        var voice: Voice? = null
        for (i in 0 until polyphonyLimit) {
            if (!voices[i].active) {
                voice = voices[i]
                break
            }
        }
        if (voice == null) {
            var minRelLevel = Float.MAX_VALUE
            for (i in 0 until polyphonyLimit) {
                val v = voices[i]
                if (v.active && v.envState == EnvState.RELEASE && v.envLevel < minRelLevel) {
                    minRelLevel = v.envLevel
                    voice = v
                }
            }
        }
        if (voice == null) {
            var minLevel = Float.MAX_VALUE
            var lowestVoice = voices[0]
            for (i in 0 until polyphonyLimit) {
                if (voices[i].envLevel < minLevel) {
                    minLevel = voices[i].envLevel
                    lowestVoice = voices[i]
                }
            }
            voice = lowestVoice
        }

        voice.active = true
        voice.channel = ch
        voice.note = note
        voice.velocity = velocity
        voice.sampleBuffer = sample
        voice.samplePos = 0.0

        val rootKey = zone?.effectiveRootKey ?: sample?.rootKey ?: note
        val fineTuneCents = (zone?.fineTuneCents ?: 0) + (sample?.tuningCents ?: 0)
        val coarseTune = zone?.coarseTuneSemitones ?: 0

        val totalPitchOffset = (note - rootKey) + coarseTune + (fineTuneCents / 100.0f) + drumPitchOffset
        val sampleNativeRate = sample?.sampleRate?.toDouble() ?: 44100.0
        val baseRatio = Math.pow(2.0, totalPitchOffset / 12.0)
        voice.baseStepRate = (sampleNativeRate / sampleRateF) * baseRatio
        val totalBend = if (state.isDrumChannel || ch == 8 || ch == 9 || ch == METRONOME_CHANNEL) {
            0.0f
        } else {
            state.pitchBendSemitones + state.currentVibratoOffset
        }
        voice.stepRate = voice.baseStepRate * Math.pow(2.0, totalBend / 12.0)

        voice.isLooped = !state.isDrumChannel && ((zone?.loopMode == LoopMode.CONTINUOUS_LOOP) || (sample?.isLooped == true))
        voice.loopStart = sample?.loopStart ?: 0
        voice.loopEnd = sample?.loopEnd ?: (sample?.data?.size ?: 0)

        // Calculate stereo gains
        val zonePan = zone?.pan ?: 0.0f
        val netPan = (state.pan + zonePan + drumPanOffset).coerceIn(-1.0f, 1.0f)
        val volVelGain = (velocity / 127.0f) * state.volume * state.expression * drumLevelGain

        // Equal-power stereo panning with unity center gain and line-level boost
        val panAngle = (netPan + 1.0f) * (Math.PI / 4.0) // 0 to pi/2
        val lineLevelBoost = 2.25f
        voice.gainL = (Math.cos(panAngle) * volVelGain * lineLevelBoost).toFloat()
        voice.gainR = (Math.sin(panAngle) * volVelGain * lineLevelBoost).toFloat()

        // Boost for single-channel stereo sample (if Left-only or Right-only)
        if (sample?.stereoChannel == StereoChannel.LEFT) {
            voice.gainL *= 1.4f
            voice.gainR *= 0.1f
        } else if (sample?.stereoChannel == StereoChannel.RIGHT) {
            voice.gainL *= 0.1f
            voice.gainR *= 1.4f
        }

        voice.reverbSend = state.reverbSend + (state.dspSend * 0.4f)
        voice.chorusSend = state.chorusSend + (state.dspSend * 0.3f)

        // Envelope setup
        val attackSec = zone?.attackSec ?: 0.002f
        val decaySec = zone?.decaySec ?: 0.1f
        voice.sustainLevel = zone?.sustainLevel ?: 1.0f
        val rawReleaseSec = zone?.releaseSec ?: 0.25f
        val releaseSec = if (ch == 10 && !state.isDrumChannel) rawReleaseSec.coerceAtMost(0.16f) else rawReleaseSec

        voice.attackStep = (1.0f / (attackSec * sampleRateF)).coerceIn(0.0001f, 1.0f)
        voice.decayStep = (1.0f / (decaySec * sampleRateF)).coerceIn(0.00001f, 1.0f)
        voice.releaseStep = (1.0f / (releaseSec * sampleRateF)).coerceIn(0.00001f, 1.0f)

        voice.envState = EnvState.ATTACK
        voice.envLevel = 0.0f
    }

    override fun noteOff(channel: Int, note: Int) {
        val ch = resolveChannel(channel)
        if (com.example.MidiState.oboeAudioBackend.isNativeActive) {
            com.example.domain.audio.NativeAudioBridge.noteOff(ch, note)
            return
        }
        val state = channels[ch]
        for (i in 0 until polyphonyLimit) {
            val v = voices[i]
            if (v.active && v.channel == ch && v.note == note) {
                if (state.sustainPedal && ch != 10) {
                    v.isSustainedByPedal = true
                } else {
                    v.isSustainedByPedal = false
                    v.release()
                }
            }
        }
    }

    override fun pitchBend(channel: Int, value: Int) {
        val ch = resolveChannel(channel)
        val state = channels[ch]
        if (state.isDrumChannel || ch == METRONOME_CHANNEL) {
            state.pitchBendSemitones = 0f
            return
        }
        val semitones = ((value - 8192) / 8192.0f) * 2.0f
        state.pitchBendSemitones = semitones
        if (com.example.MidiState.oboeAudioBackend.isNativeActive) {
            com.example.domain.audio.NativeAudioBridge.pitchBend(ch, value)
            return
        }
        com.example.domain.audio.NativeAudioBridge.pitchBend(ch, value)

        // Real-time pitch update for all currently active voices on this channel (Kotlin fallback only)
        val totalBend = semitones + state.currentVibratoOffset
        val ratio = Math.pow(2.0, totalBend / 12.0)
        for (i in 0 until polyphonyLimit) {
            val v = voices[i]
            if (v.active && v.channel == ch) {
                v.stepRate = v.baseStepRate * ratio
            }
        }
    }

    override fun controlChange(channel: Int, controller: Int, value: Int) {
        val ch = resolveChannel(channel)
        com.example.domain.audio.NativeAudioBridge.controlChange(ch, controller, value)
        val state = channels[ch]
        val nativeActive = com.example.MidiState.oboeAudioBackend.isNativeActive
        when (controller) {
            1 -> state.modulation = value / 127.0f
            7 -> state.volume = value / 127.0f // Volume
            10 -> state.pan = ((value - 64) / 64.0f).coerceIn(-1.0f, 1.0f) // Pan
            11 -> state.expression = value / 127.0f // Expression
            64 -> {
                state.sustainPedal = (ch != 10) && (value >= 64)
                if (!state.sustainPedal && !nativeActive) {
                    for (i in 0 until polyphonyLimit) {
                        val v = voices[i]
                        if (v.active && v.channel == ch && v.isSustainedByPedal) {
                            v.isSustainedByPedal = false
                            v.release()
                        }
                    }
                }
            }
            91 -> state.reverbSend = value / 127.0f // Reverb Send
            93 -> state.chorusSend = value / 127.0f // Chorus Send
            94 -> state.dspSend = value / 127.0f // DSP Send
            120, 123 -> if (!nativeActive) panic() // Native C++ already handles CC 120/123 per-channel
        }
    }

    override fun afterTouch(channel: Int, note: Int, value: Int) {}
    override fun channelPressure(channel: Int, value: Int) {}
    override fun sysEx(data: ByteArray) {
        // Yamaha XG SysEx Parser for Drum Setup if received directly
        if (data.size >= 9 && data[0] == 0xF0.toByte() && data[1] == 0x43.toByte() && data[2] == 0x10.toByte() && data[3] == 0x4C.toByte()) {
            val highAddr = data[4].toInt() and 0xFF
            val midAddr = data[5].toInt() and 0xFF // drum key (pitch, level, pan, etc.)
            val lowAddr = data[6].toInt() and 0xFF
            val value = data[7].toInt() and 0xFF
            // Sync with live drum setup
            if (highAddr in 0x30..0x3F) {
                val drumKey = lowAddr
                val param = MidiState.liveDrumParams.getOrPut(drumKey) { com.example.DrumKeyParams() }
                when (midAddr) {
                    2 -> param.pitchCoarse = value
                    3 -> param.pitchFine = value
                    4 -> param.level = value
                    6 -> param.pan = value
                    7 -> param.reverb = value
                    8 -> param.chorus = value
                }
            }
        }
    }

    private var lfoPhase = 0.0

    override fun render(buffer: FloatArray, offset: Int, frameCount: Int) {
        // Clear working buffers
        internalBufferL.fill(0f, 0, frameCount)
        internalBufferR.fill(0f, 0, frameCount)
        revSendL.fill(0f, 0, frameCount)
        revSendR.fill(0f, 0, frameCount)
        choSendL.fill(0f, 0, frameCount)
        choSendR.fill(0f, 0, frameCount)

        // Advance modulation LFO at 5.5 Hz vibrato rate
        val lfoDelta = (5.5 / sampleRateF) * frameCount
        lfoPhase = (lfoPhase + lfoDelta) % 1.0
        val lfoSine = Math.sin(lfoPhase * 2.0 * Math.PI).toFloat()

        for (c in 0 until 16) {
            val chState = channels[c]
            chState.currentVibratoOffset = if (chState.modulation > 0.001f) lfoSine * chState.modulation * 0.5f else 0.0f
        }

        // Render active voices up to polyphonyLimit
        for (i in 0 until polyphonyLimit) {
            val voice = voices[i]
            if (!voice.active) continue
            val chState = channels[voice.channel]
            val isVoiceDrum = chState.isDrumChannel || voice.channel == 8 || voice.channel == 9 || voice.channel == METRONOME_CHANNEL
            if (!isVoiceDrum && chState.modulation > 0.001f) {
                val totalBend = chState.pitchBendSemitones + chState.currentVibratoOffset
                voice.stepRate = voice.baseStepRate * Math.pow(2.0, totalBend / 12.0)
            }
            renderVoice(voice, frameCount)
        }

        // Apply Chorus Effect
        chorus.process(choSendL, choSendR, internalBufferL, internalBufferR, frameCount, 1.0f)

        // Apply Reverb Effect
        reverb.process(revSendL, revSendR, internalBufferL, internalBufferR, frameCount, 1.0f)

        // Interleave Left and Right channels into destination buffer
        for (i in 0 until frameCount) {
            buffer[offset + i * 2] = internalBufferL[i]
            buffer[offset + i * 2 + 1] = internalBufferR[i]
        }

        // Apply transparent Master Soft Limiter
        MasterSoftLimiter.process(buffer, offset, frameCount, 2)
    }

    private fun renderVoice(voice: Voice, frameCount: Int) {
        val sampleBuf = voice.sampleBuffer
        val pcm = sampleBuf?.data

        for (i in 0 until frameCount) {
            // Update ADSR amplitude envelope
            when (voice.envState) {
                EnvState.ATTACK -> {
                    voice.envLevel += voice.attackStep
                    if (voice.envLevel >= 1.0f) {
                        voice.envLevel = 1.0f
                        voice.envState = EnvState.DECAY
                    }
                }
                EnvState.DECAY -> {
                    voice.envLevel -= voice.decayStep
                    if (voice.envLevel <= voice.sustainLevel) {
                        voice.envLevel = voice.sustainLevel
                        voice.envState = EnvState.SUSTAIN
                    }
                }
                EnvState.SUSTAIN -> {
                    // Constant level until noteOff
                }
                EnvState.RELEASE -> {
                    voice.envLevel -= voice.releaseStep
                    if (voice.envLevel <= 0.0001f) {
                        voice.stop()
                        return
                    }
                }
                EnvState.IDLE -> {
                    voice.stop()
                    return
                }
            }

            // Sample Resampling / Interpolation with guaranteed boundary safety
            var rawSample = 0.0f
            val sampleData = pcm
            if (sampleData != null && sampleData.isNotEmpty()) {
                val pcmSize = sampleData.size
                val pos = voice.samplePos
                val i0 = pos.toInt()

                if (voice.isLooped && voice.loopEnd > voice.loopStart) {
                    if (pos >= voice.loopEnd) {
                        val loopLen = voice.loopEnd - voice.loopStart
                        if (loopLen > 0) {
                            voice.samplePos = voice.loopStart + ((pos - voice.loopEnd) % loopLen)
                        } else {
                            voice.stop()
                            return
                        }
                    }
                } else if (i0 >= pcmSize - 1 || i0 < 0) {
                    voice.stop()
                    return
                }

                val currPos = voice.samplePos
                val currI0 = currPos.toInt().coerceIn(0, pcmSize - 1)
                val frac = (currPos - currI0).toFloat().coerceIn(0f, 1f)
                val currI1 = (currI0 + 1).coerceAtMost(pcmSize - 1)

                // Linear interpolation guaranteed bounded
                rawSample = sampleData[currI0] + frac * (sampleData[currI1] - sampleData[currI0])
                voice.samplePos += voice.stepRate
            } else {
                voice.stop()
                return
            }

            val ampSample = rawSample * voice.envLevel
            val sL = ampSample * voice.gainL
            val sR = ampSample * voice.gainR

            internalBufferL[i] += sL
            internalBufferR[i] += sR

            if (voice.reverbSend > 0.001f) {
                revSendL[i] += sL * voice.reverbSend
                revSendR[i] += sR * voice.reverbSend
            }
            if (voice.chorusSend > 0.001f) {
                choSendL[i] += sL * voice.chorusSend
                choSendR[i] += sR * voice.chorusSend
            }
        }
    }

    override fun panic() {
        reset()
        reverb.clear()
        chorus.clear()
    }

    override fun reset() {
        for (v in voices) {
            v.stop()
        }
    }

    fun setReverbType(name: String, msb: Int = 0, lsb: Int = 0) {
        when {
            name.contains("Hall", ignoreCase = true) -> {
                reverb.roomSize = 0.88f
                reverb.damp = 0.20f
                reverb.wetLevel = 0.42f
            }
            name.contains("Room", ignoreCase = true) -> {
                reverb.roomSize = 0.60f
                reverb.damp = 0.45f
                reverb.wetLevel = 0.30f
            }
            name.contains("Stage", ignoreCase = true) -> {
                reverb.roomSize = 0.75f
                reverb.damp = 0.30f
                reverb.wetLevel = 0.38f
            }
            name.contains("Plate", ignoreCase = true) -> {
                reverb.roomSize = 0.92f
                reverb.damp = 0.12f
                reverb.wetLevel = 0.45f
            }
            name.contains("No Effect", ignoreCase = true) -> {
                reverb.wetLevel = 0.0f
            }
        }
    }

    fun setChorusType(name: String, msb: Int = 0, lsb: Int = 0) {
        when {
            name.contains("Flanger", ignoreCase = true) -> {
                chorus.rateHz = 0.35f
                chorus.depthMs = 2.0f
                chorus.feedback = 0.55f
                chorus.wetMix = 0.50f
            }
            name.contains("Symphonic", ignoreCase = true) || name.contains("Celeste", ignoreCase = true) -> {
                chorus.rateHz = 1.15f
                chorus.depthMs = 4.5f
                chorus.feedback = 0.15f
                chorus.wetMix = 0.45f
            }
            name.contains("Chorus", ignoreCase = true) -> {
                chorus.rateHz = 0.85f
                chorus.depthMs = 3.2f
                chorus.feedback = 0.25f
                chorus.wetMix = 0.40f
            }
            name.contains("No Effect", ignoreCase = true) -> {
                chorus.wetMix = 0.0f
            }
        }
    }

    override fun getStatistics(): SynthStatistics {
        var activeCount = 0
        for (i in 0 until polyphonyLimit) {
            if (voices[i].active) activeCount++
        }
        return SynthStatistics(
            activeVoices = activeCount,
            cpuUsage = (activeCount / polyphonyLimit.toFloat()) * 100f,
            memoryUsage = (repository.getLoadedCount() * 11500000L)
        )
    }
}
