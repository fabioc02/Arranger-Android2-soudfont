package com.example.domain.soundfont.synth

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.domain.audio.NativeAudioBridge
import com.example.domain.soundfont.model.SoundFontVoice
import org.json.JSONObject

data class ChannelSynthConfig(
    val customEnabled: Boolean = false,
    val presetName: String = "Original do SF2",
    // Envelope AHDSR
    val attackSec: Float = 0.003f,        // 0.0005 .. 3.0s
    val holdSec: Float = 0.0f,            // 0.0 .. 2.0s
    val decaySec: Float = 1.2f,           // 0.01 .. 15.0s
    val sustainLevel: Float = 1.0f,       // 0.0 .. 1.0
    val releaseSec: Float = 0.35f,       // 0.01 .. 8.0s
    // Filter (2-Pole State-Variable Resonant Filter in C++)
    val cutoffHz: Float = 18000f,         // 80 .. 18000 Hz
    val resonance: Float = 0.0f,          // 0.0 .. 0.92
    val filterType: Int = 0,              // 0 = LowPass, 1 = BandPass, 2 = HighPass
    val velToFilter: Float = 0.0f,        // 0.0 .. 1.0
    val filterEnvAmount: Float = 0.0f,    // -1.0 .. 1.0
    // Modulation (Vibrato LFO)
    val vibratoDepthCents: Float = 0.0f,  // 0.0 .. 100.0 cents
    val vibratoRateHz: Float = 5.5f,      // 0.5 .. 14.0 Hz
    val vibratoDelaySec: Float = 0.25f,   // 0.0 .. 2.0s
    // Pitch, Dynamics & Stereo/Drive
    val coarseTuneSemis: Int = 0,         // -24 .. +24 semitones
    val fineTuneCents: Int = 0,           // -100 .. +100 cents
    val velSensitivity: Float = 1.0f,     // 0.0 .. 2.0 (0 = fixed velocity, 1 = natural, 2 = ultra dynamic)
    val stereoWidth: Float = 1.0f,        // 0.0 (Mono) .. 2.0 (Wide Stereo)
    val driveGain: Float = 1.0f,          // 1.0 (Clean) .. 4.0 (Warm Saturation/Overdrive)
    // Channel FX Sends (0..127) — 0 by default so original SF2 sound is untouched
    val reverbSend: Int = 0,
    val chorusSend: Int = 0
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("customEnabled", customEnabled)
        put("presetName", presetName)
        put("attackSec", attackSec.toDouble())
        put("holdSec", holdSec.toDouble())
        put("decaySec", decaySec.toDouble())
        put("sustainLevel", sustainLevel.toDouble())
        put("releaseSec", releaseSec.toDouble())
        put("cutoffHz", cutoffHz.toDouble())
        put("resonance", resonance.toDouble())
        put("filterType", filterType)
        put("velToFilter", velToFilter.toDouble())
        put("filterEnvAmount", filterEnvAmount.toDouble())
        put("vibratoDepthCents", vibratoDepthCents.toDouble())
        put("vibratoRateHz", vibratoRateHz.toDouble())
        put("vibratoDelaySec", vibratoDelaySec.toDouble())
        put("coarseTuneSemis", coarseTuneSemis)
        put("fineTuneCents", fineTuneCents)
        put("velSensitivity", velSensitivity.toDouble())
        put("stereoWidth", stereoWidth.toDouble())
        put("driveGain", driveGain.toDouble())
        put("reverbSend", reverbSend)
        put("chorusSend", chorusSend)
    }

    companion object {
        fun fromJson(obj: JSONObject): ChannelSynthConfig {
            return ChannelSynthConfig(
                customEnabled = obj.optBoolean("customEnabled", false),
                presetName = obj.optString("presetName", "Custom"),
                attackSec = obj.optDouble("attackSec", 0.003).toFloat(),
                holdSec = obj.optDouble("holdSec", 0.0).toFloat(),
                decaySec = obj.optDouble("decaySec", 1.2).toFloat(),
                sustainLevel = obj.optDouble("sustainLevel", 1.0).toFloat(),
                releaseSec = obj.optDouble("releaseSec", 0.35).toFloat(),
                cutoffHz = obj.optDouble("cutoffHz", 18000.0).toFloat(),
                resonance = obj.optDouble("resonance", 0.0).toFloat(),
                filterType = obj.optInt("filterType", 0),
                velToFilter = obj.optDouble("velToFilter", 0.0).toFloat(),
                filterEnvAmount = obj.optDouble("filterEnvAmount", 0.0).toFloat(),
                vibratoDepthCents = obj.optDouble("vibratoDepthCents", 0.0).toFloat(),
                vibratoRateHz = obj.optDouble("vibratoRateHz", 5.5).toFloat(),
                vibratoDelaySec = obj.optDouble("vibratoDelaySec", 0.25).toFloat(),
                coarseTuneSemis = obj.optInt("coarseTuneSemis", 0),
                fineTuneCents = obj.optInt("fineTuneCents", 0),
                velSensitivity = obj.optDouble("velSensitivity", 1.0).toFloat(),
                stereoWidth = obj.optDouble("stereoWidth", 1.0).toFloat(),
                driveGain = obj.optDouble("driveGain", 1.0).toFloat(),
                reverbSend = obj.optInt("reverbSend", 0),
                chorusSend = obj.optInt("chorusSend", 0)
            )
        }
    }
}

data class SynthPresetTemplate(
    val id: String,
    val label: String,
    val category: String,
    val description: String,
    val config: ChannelSynthConfig
)

object SoundFontSynthParamsManager {
    private const val PREFS_NAME = "sf2_synth_params_prefs"
    private var prefs: SharedPreferences? = null
    private val mainHandler: android.os.Handler? = try {
        android.os.Looper.getMainLooper()?.let { android.os.Handler(it) }
    } catch (_: Throwable) {
        null
    }

    private fun runOnMain(block: () -> Unit) {
        val isMain = try {
            val mainLooper = android.os.Looper.getMainLooper()
            mainLooper == null || android.os.Looper.myLooper() == mainLooper
        } catch (_: Throwable) {
            true
        }
        if (isMain || mainHandler == null) {
            try { block() } catch (_: Throwable) {}
        } else {
            mainHandler.post {
                try { block() } catch (_: Throwable) {}
            }
        }
    }

    // Per-channel active configuration (0..16, where 16 is preview channel)
    val channelConfigs = mutableStateMapOf<Int, ChannelSynthConfig>()

    // Per-SoundFont voice.id saved configuration
    val voiceConfigs = mutableStateMapOf<String, ChannelSynthConfig>()

    // Auto-link changes to the active SoundFont file ID (disabled by default so new tracks/voices always play 100% original SF2)
    var autoBindToVoiceFile by mutableStateOf(false)

    // Currently selected MIDI channel in Synth SF2 editor (0..15)
    var activeSelectedChannel by mutableStateOf(0)

    // Master Reverb DSP parameters
    var masterReverbRoomSize by mutableFloatStateOf(0.84f)
    var masterReverbDamping by mutableFloatStateOf(0.28f)
    var masterReverbWetScale by mutableFloatStateOf(0.32f)

    // Master Chorus DSP parameters
    var masterChorusRateHz by mutableFloatStateOf(0.85f)
    var masterChorusDepthMs by mutableFloatStateOf(3.2f)
    var masterChorusFeedback by mutableFloatStateOf(0.22f)
    var masterChorusWetScale by mutableFloatStateOf(0.42f)

    val studioTemplates: List<SynthPresetTemplate> = listOf(
        SynthPresetTemplate(
            id = "bypass",
            label = "🔄 Original SF2",
            category = "Bypass",
            description = "Usa os parâmetros crus originais gravados no arquivo SoundFont.",
            config = ChannelSynthConfig(
                customEnabled = false,
                presetName = "Original do SF2",
                reverbSend = 0,
                chorusSend = 0
            )
        ),
        SynthPresetTemplate(
            id = "acoustic_piano",
            label = "🎹 Piano Acústico",
            category = "Pianos",
            description = "Ataque imediato percussivo, decay longo natural de corda percutida, filtro sensível à velocidade e ambiência de sala.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Piano Acústico Natural",
                attackSec = 0.002f,
                holdSec = 0.06f,
                decaySec = 5.2f,
                sustainLevel = 0.12f,
                releaseSec = 0.48f,
                cutoffHz = 4200f,
                resonance = 0.08f,
                filterType = 0,
                velToFilter = 0.68f,
                filterEnvAmount = 0.35f,
                vibratoDepthCents = 0f,
                vibratoRateHz = 5.0f,
                vibratoDelaySec = 0.4f,
                velSensitivity = 1.15f,
                stereoWidth = 1.25f,
                driveGain = 1.05f,
                reverbSend = 52,
                chorusSend = 8
            )
        ),
        SynthPresetTemplate(
            id = "epiano_rhodes",
            label = "🎹 E.Piano / Rhodes",
            category = "Pianos",
            description = "Timbre aveludado com sino suave no toque forte, chorus estéreo espacial e saturação quente.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "E.Piano / Rhodes Quente",
                attackSec = 0.003f,
                holdSec = 0.04f,
                decaySec = 4.0f,
                sustainLevel = 0.22f,
                releaseSec = 0.42f,
                cutoffHz = 2800f,
                resonance = 0.14f,
                filterType = 0,
                velToFilter = 0.72f,
                filterEnvAmount = 0.40f,
                vibratoDepthCents = 8.0f,
                vibratoRateHz = 4.6f,
                vibratoDelaySec = 0.25f,
                velSensitivity = 1.2f,
                stereoWidth = 1.45f,
                driveGain = 1.22f,
                reverbSend = 56,
                chorusSend = 58
            )
        ),
        SynthPresetTemplate(
            id = "strings_legato",
            label = "🎻 Cordas Sinfônicas",
            category = "Cordas",
            description = "Ataque de arco suave (bowing), sustain cheio, release orquestral longo e vibrato expressivo com atraso.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Cordas Sinfônicas (Legato)",
                attackSec = 0.24f,
                holdSec = 0.0f,
                decaySec = 2.5f,
                sustainLevel = 0.88f,
                releaseSec = 0.95f,
                cutoffHz = 5800f,
                resonance = 0.10f,
                filterType = 0,
                velToFilter = 0.42f,
                filterEnvAmount = 0.22f,
                vibratoDepthCents = 14.0f,
                vibratoRateHz = 5.6f,
                vibratoDelaySec = 0.38f,
                velSensitivity = 0.95f,
                stereoWidth = 1.55f,
                driveGain = 1.04f,
                reverbSend = 78,
                chorusSend = 38
            )
        ),
        SynthPresetTemplate(
            id = "strings_marcato",
            label = "🎻 Cordas Marcato",
            category = "Cordas",
            description = "Ataque firme de arcada rápida com filtro dinâmico e sustentação encorpada.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Cordas Marcato / Attack",
                attackSec = 0.035f,
                holdSec = 0.05f,
                decaySec = 1.8f,
                sustainLevel = 0.76f,
                releaseSec = 0.55f,
                cutoffHz = 6400f,
                resonance = 0.14f,
                filterType = 0,
                velToFilter = 0.55f,
                filterEnvAmount = 0.30f,
                vibratoDepthCents = 11.0f,
                vibratoRateHz = 5.8f,
                vibratoDelaySec = 0.30f,
                velSensitivity = 1.1f,
                stereoWidth = 1.40f,
                driveGain = 1.08f,
                reverbSend = 68,
                chorusSend = 28
            )
        ),
        SynthPresetTemplate(
            id = "acoustic_guitar",
            label = "🎸 Violão Nylon / Aço",
            category = "Violões",
            description = "Puxada de corda cristalina (pluck), queda natural do som após o toque e brilho controlado pela velocidade.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Violão Nylon / Aço Realista",
                attackSec = 0.002f,
                holdSec = 0.03f,
                decaySec = 2.65f,
                sustainLevel = 0.08f,
                releaseSec = 0.36f,
                cutoffHz = 4600f,
                resonance = 0.16f,
                filterType = 0,
                velToFilter = 0.65f,
                filterEnvAmount = 0.45f,
                vibratoDepthCents = 5.0f,
                vibratoRateHz = 5.2f,
                vibratoDelaySec = 0.35f,
                velSensitivity = 1.18f,
                stereoWidth = 1.20f,
                driveGain = 1.06f,
                reverbSend = 48,
                chorusSend = 14
            )
        ),
        SynthPresetTemplate(
            id = "clean_guitar",
            label = "🎸 Guitarra Clean Chorus",
            category = "Guitarras",
            description = "Timbre estalado estilo Jazz/Pop com Chorus estéreo cristalino e decaimento natural de captador single/humbucker.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Guitarra Clean Chorus",
                attackSec = 0.002f,
                holdSec = 0.04f,
                decaySec = 3.2f,
                sustainLevel = 0.25f,
                releaseSec = 0.34f,
                cutoffHz = 5200f,
                resonance = 0.22f,
                filterType = 0,
                velToFilter = 0.60f,
                filterEnvAmount = 0.35f,
                vibratoDepthCents = 7.0f,
                vibratoRateHz = 5.0f,
                vibratoDelaySec = 0.28f,
                velSensitivity = 1.12f,
                stereoWidth = 1.50f,
                driveGain = 1.18f,
                reverbSend = 54,
                chorusSend = 66
            )
        ),
        SynthPresetTemplate(
            id = "overdrive_guitar",
            label = "🎸 Guitarra Solo / Drive",
            category = "Guitarras",
            description = "Saturação harmônica (Drive), sustentação longa de amplificador valvulado, filtro encorpado e vibrato no sustain.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Guitarra Overdrive / Lead",
                attackSec = 0.004f,
                holdSec = 0.06f,
                decaySec = 4.2f,
                sustainLevel = 0.68f,
                releaseSec = 0.38f,
                cutoffHz = 3600f,
                resonance = 0.28f,
                filterType = 0,
                velToFilter = 0.50f,
                filterEnvAmount = 0.28f,
                vibratoDepthCents = 18.0f,
                vibratoRateHz = 5.8f,
                vibratoDelaySec = 0.32f,
                velSensitivity = 1.05f,
                stereoWidth = 1.30f,
                driveGain = 2.45f,
                reverbSend = 62,
                chorusSend = 32
            )
        ),
        SynthPresetTemplate(
            id = "bass_punch",
            label = "🎸 Baixo Groove / Punch",
            category = "Baixos",
            description = "Graves firmes e definidos no centro estéreo, envelope de filtro percussivo e corte rápido ao soltar a nota.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Baixo Punch / Groove",
                attackSec = 0.002f,
                holdSec = 0.03f,
                decaySec = 1.65f,
                sustainLevel = 0.35f,
                releaseSec = 0.14f,
                cutoffHz = 1650f,
                resonance = 0.24f,
                filterType = 0,
                velToFilter = 0.65f,
                filterEnvAmount = 0.52f,
                vibratoDepthCents = 0.0f,
                vibratoRateHz = 5.0f,
                vibratoDelaySec = 0.5f,
                velSensitivity = 1.10f,
                stereoWidth = 0.35f,
                driveGain = 1.30f,
                reverbSend = 12,
                chorusSend = 0
            )
        ),
        SynthPresetTemplate(
            id = "warm_pad",
            label = "🎺 Warm Pad / Brass",
            category = "Pads & Metais",
            description = "Fundo preenchido com filtro passa-baixas aveludado, abertura gradual do filtro e super estéreo.",
            config = ChannelSynthConfig(
                customEnabled = true,
                presetName = "Pad / Warm Synth",
                attackSec = 0.38f,
                holdSec = 0.10f,
                decaySec = 3.0f,
                sustainLevel = 0.85f,
                releaseSec = 1.35f,
                cutoffHz = 2400f,
                resonance = 0.22f,
                filterType = 0,
                velToFilter = 0.45f,
                filterEnvAmount = 0.38f,
                vibratoDepthCents = 12.0f,
                vibratoRateHz = 4.8f,
                vibratoDelaySec = 0.25f,
                velSensitivity = 0.90f,
                stereoWidth = 1.75f,
                driveGain = 1.12f,
                reverbSend = 88,
                chorusSend = 72
            )
        )
    )

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            // Clear any old persisted synth overrides so SoundFonts always start 100% original unless manually adjusted
            prefs?.edit()?.clear()?.apply()
        }
        channelConfigs.clear()
        voiceConfigs.clear()
        for (ch in 0..16) {
            NativeAudioBridge.resetChannelSynthParams(ch)
            NativeAudioBridge.controlChange(ch, 64, 0)
            NativeAudioBridge.controlChange(ch, 91, 0)
            NativeAudioBridge.controlChange(ch, 93, 0)
        }
    }

    fun getChannelConfig(channel: Int): ChannelSynthConfig {
        val ch = channel.coerceIn(0, 16)
        return channelConfigs[ch] ?: ChannelSynthConfig()
    }

    fun getVoiceConfig(voiceId: String): ChannelSynthConfig? {
        return voiceConfigs[voiceId]
    }

    fun configToMidiCCs(config: ChannelSynthConfig): Map<Int, Int> {
        if (!config.customEnabled) {
            return mapOf(
                91 to config.reverbSend.coerceIn(0, 127),
                93 to config.chorusSend.coerceIn(0, 127)
            )
        }
        val cutoffNorm = (kotlin.math.ln((config.cutoffHz.coerceIn(80f, 18000f) / 80f).toDouble()) / kotlin.math.ln(225.0)).toFloat().coerceIn(0f, 1f)
        val resNorm = (config.resonance.coerceIn(0f, 0.92f) / 0.92f).coerceIn(0f, 1f)
        val attNorm = (kotlin.math.ln((config.attackSec.coerceIn(0.001f, 3.0f) / 0.001f).toDouble()) / kotlin.math.ln(3000.0)).toFloat().coerceIn(0f, 1f)
        val decNorm = (kotlin.math.ln((config.decaySec.coerceIn(0.02f, 10.0f) / 0.02f).toDouble()) / kotlin.math.ln(500.0)).toFloat().coerceIn(0f, 1f)
        val relNorm = (kotlin.math.ln((config.releaseSec.coerceIn(0.01f, 6.0f) / 0.01f).toDouble()) / kotlin.math.ln(600.0)).toFloat().coerceIn(0f, 1f)
        val vibRateNorm = ((config.vibratoRateHz.coerceIn(0.5f, 14.0f) - 0.5f) / 13.5f).coerceIn(0f, 1f)
        val vibDepthNorm = (config.vibratoDepthCents.coerceIn(0f, 100f) / 100f).coerceIn(0f, 1f)
        val vibDelayNorm = (config.vibratoDelaySec.coerceIn(0f, 2.0f) / 2.0f).coerceIn(0f, 1f)

        return mapOf(
            74 to (cutoffNorm * 127f).toInt().coerceIn(0, 127),
            71 to (resNorm * 127f).toInt().coerceIn(0, 127),
            73 to (attNorm * 127f).toInt().coerceIn(0, 127),
            75 to (decNorm * 127f).toInt().coerceIn(0, 127),
            72 to (relNorm * 127f).toInt().coerceIn(0, 127),
            76 to (vibRateNorm * 127f).toInt().coerceIn(0, 127),
            77 to (vibDepthNorm * 127f).toInt().coerceIn(0, 127),
            78 to (vibDelayNorm * 127f).toInt().coerceIn(0, 127),
            91 to config.reverbSend.coerceIn(0, 127),
            93 to config.chorusSend.coerceIn(0, 127)
        )
    }

    fun updateChannelConfig(
        channel: Int,
        config: ChannelSynthConfig,
        activeVoice: SoundFontVoice? = null,
        saveToVoiceProfile: Boolean = autoBindToVoiceFile
    ) {
        val ch = channel.coerceIn(0, 16)
        applyConfigToNativeChannel(ch, config)
        if (ch != 16) {
            applyConfigToNativeChannel(16, config)
        }
        runOnMain {
            channelConfigs[ch] = config
            if (saveToVoiceProfile && activeVoice != null) {
                voiceConfigs[activeVoice.id] = config
            }
            if (ch != 16) {
                channelConfigs[16] = config
            }
            saveToPrefs()
        }
        // Sync to active RhythmTrack in Style Creator so parameters are recorded/saved into the style
        if (ch in 0..15) {
            try {
                val ccs = configToMidiCCs(config)
                val targetTick = if (com.example.MidiRhythmState.isRecording) {
                    val total = com.example.MidiRhythmState.getTotalTicks()
                    if (total > 0) (com.example.MidiRhythmState.currentTick % total) else 0
                } else 0

                val synthCcNums = setOf(64, 71, 72, 73, 74, 75, 76, 77, 78, 91, 93)
                val allSectionTracks = com.example.MidiRhythmState.sectionTracks.values.flatten()
                allSectionTracks.filter { it.channel - 1 == ch }.forEach { track ->
                    track.reverb = config.reverbSend.coerceIn(0, 127)
                    track.chorus = config.chorusSend.coerceIn(0, 127)
                    // Remove old conflicting synth/sustain CCs so previous settings don't override new envelope
                    track.ccEvents = track.ccEvents.filter { it.cc !in synthCcNums }
                    if (config.customEnabled) {
                        for ((ccNum, ccVal) in ccs) {
                            track.addCC(com.example.RecordedCC(targetTick, ccNum, ccVal))
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun onVoiceAssignedToChannel(channel: Int, voice: SoundFontVoice?) {
        val ch = channel.coerceIn(0, 16)
        // Always start newly assigned SoundFonts in 100% pure original SF2 bypass mode (no automatic synth/sustain/reverb override!)
        // Only apply custom synth parameters if the user manually adjusts them afterwards in the Synth SF2 screen.
        val originalCfg = ChannelSynthConfig(
            customEnabled = false,
            presetName = "Original do SF2",
            reverbSend = 0,
            chorusSend = 0
        )
        runOnMain {
            channelConfigs[ch] = originalCfg
        }
        NativeAudioBridge.resetChannelSynthParams(ch)
        NativeAudioBridge.controlChange(ch, 64, 0) // Ensure Sustain Pedal is OFF
        NativeAudioBridge.controlChange(ch, 91, 0)
        NativeAudioBridge.controlChange(ch, 93, 0)
    }

    fun applyConfigToNativeChannel(channel: Int, config: ChannelSynthConfig) {
        val ch = channel.coerceIn(0, 16)
        NativeAudioBridge.setChannelSynthParams(
            channel = ch,
            customEnabled = config.customEnabled,
            attackSec = config.attackSec,
            holdSec = config.holdSec,
            decaySec = config.decaySec,
            sustainLevel = config.sustainLevel,
            releaseSec = config.releaseSec,
            cutoffHz = config.cutoffHz,
            resonance = config.resonance,
            filterType = config.filterType,
            velToFilter = config.velToFilter,
            filterEnvAmount = config.filterEnvAmount,
            vibratoDepthCents = config.vibratoDepthCents,
            vibratoRateHz = config.vibratoRateHz,
            vibratoDelaySec = config.vibratoDelaySec,
            coarseTuneSemis = config.coarseTuneSemis,
            fineTuneCents = config.fineTuneCents,
            velSensitivity = config.velSensitivity,
            stereoWidth = config.stereoWidth,
            driveGain = config.driveGain
        )
        NativeAudioBridge.controlChange(ch, 91, config.reverbSend.coerceIn(0, 127))
        NativeAudioBridge.controlChange(ch, 93, config.chorusSend.coerceIn(0, 127))
    }

    fun updateMasterReverb(roomSize: Float, damping: Float, wetScale: Float) {
        val r = roomSize.coerceIn(0.1f, 0.98f)
        val d = damping.coerceIn(0.05f, 0.9f)
        val w = wetScale.coerceIn(0.0f, 1.0f)
        NativeAudioBridge.setMasterReverbParams(r, d, w)
        runOnMain {
            masterReverbRoomSize = r
            masterReverbDamping = d
            masterReverbWetScale = w
            saveToPrefs()
        }
    }

    fun updateMasterChorus(rateHz: Float, depthMs: Float, feedback: Float, wetScale: Float) {
        val r = rateHz.coerceIn(0.1f, 5.0f)
        val d = depthMs.coerceIn(0.2f, 8.0f)
        val f = feedback.coerceIn(0.0f, 0.85f)
        val w = wetScale.coerceIn(0.0f, 1.0f)
        NativeAudioBridge.setMasterChorusParams(r, d, f, w)
        runOnMain {
            masterChorusRateHz = r
            masterChorusDepthMs = d
            masterChorusFeedback = f
            masterChorusWetScale = w
            saveToPrefs()
        }
    }

    fun resetChannel(channel: Int, activeVoice: SoundFontVoice? = null) {
        val ch = channel.coerceIn(0, 16)
        val defaultCfg = ChannelSynthConfig(customEnabled = false, presetName = "Original do SF2")
        updateChannelConfig(ch, defaultCfg, activeVoice, saveToVoiceProfile = true)
        NativeAudioBridge.resetChannelSynthParams(ch)
        NativeAudioBridge.controlChange(ch, 64, 0) // Force Sustain Pedal OFF
        NativeAudioBridge.allNotesOff(ch)
        if (ch != 16) {
            NativeAudioBridge.resetChannelSynthParams(16)
            NativeAudioBridge.controlChange(16, 64, 0)
            NativeAudioBridge.allNotesOff(16)
        }
    }

    fun applyDryNoSustainToChannel(channel: Int, activeVoice: SoundFontVoice? = null) {
        val ch = channel.coerceIn(0, 16)
        val dryCfg = (channelConfigs[ch] ?: ChannelSynthConfig()).copy(
            customEnabled = true,
            attackSec = 0.001f,
            holdSec = 0.01f,
            decaySec = 0.14f,
            sustainLevel = 0.0f,
            releaseSec = 0.06f,
            reverbSend = 0,
            presetName = "Seco (Sem Sustain)"
        )
        updateChannelConfig(ch, dryCfg, activeVoice, saveToVoiceProfile = true)
        NativeAudioBridge.controlChange(ch, 64, 0)
        NativeAudioBridge.allNotesOff(ch)
    }

    fun syncChannelToNative(channel: Int) {
        val ch = channel.coerceIn(0, 16)
        val cfg = channelConfigs[ch]
        if (cfg != null) {
            applyConfigToNativeChannel(ch, cfg)
        }
    }

    fun syncAllToNative() {
        for (ch in 0..16) {
            val cfg = channelConfigs[ch]
            if (cfg != null) {
                applyConfigToNativeChannel(ch, cfg)
            }
        }
        NativeAudioBridge.setMasterReverbParams(masterReverbRoomSize, masterReverbDamping, masterReverbWetScale)
        NativeAudioBridge.setMasterChorusParams(masterChorusRateHz, masterChorusDepthMs, masterChorusFeedback, masterChorusWetScale)
    }

    private fun saveToPrefs() {
        val p = prefs ?: return
        try {
            val root = JSONObject()
            val chObj = JSONObject()
            for ((ch, cfg) in channelConfigs) {
                chObj.put(ch.toString(), cfg.toJson())
            }
            root.put("channels", chObj)

            val vObj = JSONObject()
            for ((vid, cfg) in voiceConfigs) {
                vObj.put(vid, cfg.toJson())
            }
            root.put("voices", vObj)
            root.put("autoBindToVoiceFile", autoBindToVoiceFile)

            root.put("reverbRoomSize", masterReverbRoomSize.toDouble())
            root.put("reverbDamping", masterReverbDamping.toDouble())
            root.put("reverbWetScale", masterReverbWetScale.toDouble())

            root.put("chorusRateHz", masterChorusRateHz.toDouble())
            root.put("chorusDepthMs", masterChorusDepthMs.toDouble())
            root.put("chorusFeedback", masterChorusFeedback.toDouble())
            root.put("chorusWetScale", masterChorusWetScale.toDouble())

            p.edit().putString("synth_state_v1", root.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadFromPrefs() {
        val p = prefs ?: return
        val raw = p.getString("synth_state_v1", null) ?: return
        try {
            val root = JSONObject(raw)
            autoBindToVoiceFile = root.optBoolean("autoBindToVoiceFile", true)
            masterReverbRoomSize = root.optDouble("reverbRoomSize", 0.84).toFloat()
            masterReverbDamping = root.optDouble("reverbDamping", 0.28).toFloat()
            masterReverbWetScale = root.optDouble("reverbWetScale", 0.32).toFloat()

            masterChorusRateHz = root.optDouble("chorusRateHz", 0.85).toFloat()
            masterChorusDepthMs = root.optDouble("chorusDepthMs", 3.2).toFloat()
            masterChorusFeedback = root.optDouble("chorusFeedback", 0.22).toFloat()
            masterChorusWetScale = root.optDouble("chorusWetScale", 0.42).toFloat()

            val chObj = root.optJSONObject("channels")
            if (chObj != null) {
                val keys = chObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val ch = k.toIntOrNull() ?: continue
                    val cfgJson = chObj.optJSONObject(k) ?: continue
                    channelConfigs[ch] = ChannelSynthConfig.fromJson(cfgJson)
                }
            }

            val vObj = root.optJSONObject("voices")
            if (vObj != null) {
                val keys = vObj.keys()
                while (keys.hasNext()) {
                    val vid = keys.next()
                    val cfgJson = vObj.optJSONObject(vid) ?: continue
                    voiceConfigs[vid] = ChannelSynthConfig.fromJson(cfgJson)
                }
            }
        } catch (_: Exception) {
        }
    }
}
