package com.example.domain.preset

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.MidiRhythmState
import com.example.MidiState
import com.example.domain.arranger.ChannelVoiceMode
import com.example.domain.midi_core.MidiDispatcher
import com.example.domain.models.VoiceEngine
import com.example.domain.models.YamahaVoice
import com.example.domain.soundfont.model.SoundFontType
import com.example.domain.soundfont.model.SoundFontVoice
import com.example.domain.soundfont.model.SoundOutputEngine
import com.example.domain.soundfont.synth.ChannelSynthConfig
import com.example.domain.soundfont.synth.SoundFontSynthParamsManager
import org.json.JSONObject
import java.io.File

data class ChannelPresetEntry(
    val channel: Int,
    val isEnabled: Boolean = true,
    val isSoundFontMode: Boolean = false,
    val soundFontVoice: SoundFontVoice? = null,
    val yamahaName: String = "GrandPiano",
    val msb: Int = 0,
    val lsb: Int = 112,
    val pc: Int = 0,
    val volume: Int = 100,
    val pan: Int = 64,
    val reverb: Int = 0,
    val chorus: Int = 0,
    val dsp: Int = 0,
    val isDrumTrack: Boolean = (channel == 8 || channel == 9),
    val roundRobinEnabled: Boolean = (channel == 8 || channel == 9),
    val drumParams: Map<Int, com.example.DrumKeyParams> = emptyMap(),
    val synthConfig: ChannelSynthConfig = ChannelSynthConfig()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("channel", channel)
        put("isEnabled", isEnabled)
        put("isSoundFontMode", isSoundFontMode)
        put("yamahaName", yamahaName)
        put("msb", msb)
        put("lsb", lsb)
        put("pc", pc)
        put("volume", volume)
        put("pan", pan)
        put("reverb", reverb)
        put("chorus", chorus)
        put("dsp", dsp)
        put("isDrumTrack", isDrumTrack)
        put("roundRobinEnabled", roundRobinEnabled)
        put("synthConfig", synthConfig.toJson())
        if (drumParams.isNotEmpty()) {
            val dpObj = JSONObject()
            drumParams.forEach { (k, p) ->
                val pObj = JSONObject()
                pObj.put("pitchCoarse", p.pitchCoarse)
                pObj.put("pitchFine", p.pitchFine)
                pObj.put("level", p.level)
                pObj.put("pan", p.pan)
                pObj.put("reverb", p.reverb)
                pObj.put("chorus", p.chorus)
                dpObj.put(k.toString(), pObj)
            }
            put("drumParams", dpObj)
        }
        if (soundFontVoice != null) {
            put("sf_id", soundFontVoice.id)
            put("sf_name", soundFontVoice.name)
            put("sf_cat", soundFontVoice.category)
            put("sf_path", soundFontVoice.filePath)
            put("sf_type", soundFontVoice.fileType.name)
            put("sf_bank", soundFontVoice.bank)
            put("sf_prog", soundFontVoice.program)
            put("sf_stereo", soundFontVoice.isStereo)
            put("sf_size", soundFontVoice.fileSizeFormatted)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): ChannelPresetEntry {
            val ch = obj.optInt("channel", 0)
            val sfPath = obj.optString("sf_path", "")
            val sfName = obj.optString("sf_name", "")
            val sfVoice = if (sfPath.isNotBlank() && sfName.isNotBlank()) {
                val sfTypeStr = obj.optString("sf_type", SoundFontType.SF2.name)
                val sfType = when (sfTypeStr) {
                    SoundFontType.SFZ.name -> SoundFontType.SFZ
                    SoundFontType.NORD.name -> SoundFontType.NORD
                    else -> SoundFontType.SF2
                }
                SoundFontVoice(
                    id = obj.optString("sf_id", "$sfPath:0:0"),
                    name = sfName,
                    category = obj.optString("sf_cat", "Outros"),
                    filePath = sfPath,
                    fileType = sfType,
                    bank = obj.optInt("sf_bank", 0),
                    program = obj.optInt("sf_prog", 0),
                    isStereo = obj.optBoolean("sf_stereo", true),
                    fileSizeFormatted = obj.optString("sf_size", "")
                )
            } else null

            val synthJson = obj.optJSONObject("synthConfig")
            val synthCfg = if (synthJson != null) ChannelSynthConfig.fromJson(synthJson) else ChannelSynthConfig()

            val drumParamsMap = mutableMapOf<Int, com.example.DrumKeyParams>()
            val dpObj = obj.optJSONObject("drumParams")
            if (dpObj != null) {
                val dpKeys = dpObj.keys()
                while (dpKeys.hasNext()) {
                    val kStr = dpKeys.next()
                    val kInt = kStr.toIntOrNull() ?: continue
                    val pObj = dpObj.optJSONObject(kStr) ?: continue
                    drumParamsMap[kInt] = com.example.DrumKeyParams(
                        pitchCoarse = pObj.optInt("pitchCoarse", 64),
                        pitchFine = pObj.optInt("pitchFine", 64),
                        level = pObj.optInt("level", 127),
                        pan = pObj.optInt("pan", 64),
                        reverb = pObj.optInt("reverb", 0),
                        chorus = pObj.optInt("chorus", 0)
                    )
                }
            }

            val defaultDrum = (ch == 8 || ch == 9)
            val isDrum = obj.optBoolean("isDrumTrack", defaultDrum)
            val rrEnabled = obj.optBoolean("roundRobinEnabled", isDrum)

            return ChannelPresetEntry(
                channel = ch,
                isEnabled = obj.optBoolean("isEnabled", ch != 1),
                isSoundFontMode = obj.optBoolean("isSoundFontMode", sfVoice != null),
                soundFontVoice = sfVoice,
                yamahaName = obj.optString("yamahaName", "GrandPiano"),
                msb = obj.optInt("msb", 0),
                lsb = obj.optInt("lsb", 112),
                pc = obj.optInt("pc", 0),
                volume = obj.optInt("volume", 100),
                pan = obj.optInt("pan", 64),
                reverb = obj.optInt("reverb", 0),
                chorus = obj.optInt("chorus", 0),
                dsp = obj.optInt("dsp", 0),
                isDrumTrack = isDrum,
                roundRobinEnabled = rrEnabled,
                drumParams = drumParamsMap,
                synthConfig = synthCfg
            )
        }
    }
}

data class UserSetupSnapshot(
    val name: String,
    val linkedStyleName: String? = null,
    val bpm: Float? = null,
    val channels: Map<Int, ChannelPresetEntry> = emptyMap(),
    val reverbRoomSize: Float = 0.84f,
    val reverbDamping: Float = 0.28f,
    val reverbWetScale: Float = 0.32f,
    val chorusRateHz: Float = 0.85f,
    val chorusDepthMs: Float = 3.2f,
    val chorusFeedback: Float = 0.22f,
    val chorusWetScale: Float = 0.42f,
    val savedAtMs: Long = System.currentTimeMillis(),
    val arrangerEngineName: String? = null,
    val korgWrapAroundEnabled: Boolean? = null,
    val korgWrapAroundKey: Int? = null,
    val korgBassToLowest: Boolean? = null,
    val korgNttTablesEnabled: Boolean? = null,
    val korgNttModeName: String? = null,
    val korgCloseVoicingEnabled: Boolean? = null,
    val korgOctaveBassEnabled: Boolean? = null,
    val korgFullCv6Enabled: Boolean? = null,
    val korgMidMeasureRetriggerEnabled: Boolean? = null,
    val ketronRiffModeEnabled: Boolean? = null,
    val ketronBassToLowest: Boolean? = null,
    val rolandBassInversionEnabled: Boolean? = null,
    val rolandCloseVoicingEnabled: Boolean? = null,
    val humanizer5AxisEnabled: Boolean? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        if (linkedStyleName != null) put("linkedStyleName", linkedStyleName)
        if (bpm != null) put("bpm", bpm.toDouble())
        put("reverbRoomSize", reverbRoomSize.toDouble())
        put("reverbDamping", reverbDamping.toDouble())
        put("reverbWetScale", reverbWetScale.toDouble())
        put("chorusRateHz", chorusRateHz.toDouble())
        put("chorusDepthMs", chorusDepthMs.toDouble())
        put("chorusFeedback", chorusFeedback.toDouble())
        put("chorusWetScale", chorusWetScale.toDouble())
        put("savedAtMs", savedAtMs)
        if (arrangerEngineName != null) put("arrangerEngineName", arrangerEngineName)
        if (korgWrapAroundEnabled != null) put("korgWrapAroundEnabled", korgWrapAroundEnabled)
        if (korgWrapAroundKey != null) put("korgWrapAroundKey", korgWrapAroundKey)
        if (korgBassToLowest != null) put("korgBassToLowest", korgBassToLowest)
        if (korgNttTablesEnabled != null) put("korgNttTablesEnabled", korgNttTablesEnabled)
        if (korgNttModeName != null) put("korgNttModeName", korgNttModeName)
        if (korgCloseVoicingEnabled != null) put("korgCloseVoicingEnabled", korgCloseVoicingEnabled)
        if (korgOctaveBassEnabled != null) put("korgOctaveBassEnabled", korgOctaveBassEnabled)
        if (korgFullCv6Enabled != null) put("korgFullCv6Enabled", korgFullCv6Enabled)
        if (korgMidMeasureRetriggerEnabled != null) put("korgMidMeasureRetriggerEnabled", korgMidMeasureRetriggerEnabled)
        if (ketronRiffModeEnabled != null) put("ketronRiffModeEnabled", ketronRiffModeEnabled)
        if (ketronBassToLowest != null) put("ketronBassToLowest", ketronBassToLowest)
        if (rolandBassInversionEnabled != null) put("rolandBassInversionEnabled", rolandBassInversionEnabled)
        if (rolandCloseVoicingEnabled != null) put("rolandCloseVoicingEnabled", rolandCloseVoicingEnabled)
        if (humanizer5AxisEnabled != null) put("humanizer5AxisEnabled", humanizer5AxisEnabled)
        val chObj = JSONObject()
        for ((ch, entry) in channels) {
            chObj.put(ch.toString(), entry.toJson())
        }
        put("channels", chObj)
    }

    companion object {
        fun fromJson(obj: JSONObject): UserSetupSnapshot {
            val chMap = mutableMapOf<Int, ChannelPresetEntry>()
            val chObj = obj.optJSONObject("channels")
            if (chObj != null) {
                val keys = chObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val ch = k.toIntOrNull() ?: continue
                    val entryJson = chObj.optJSONObject(k) ?: continue
                    chMap[ch] = ChannelPresetEntry.fromJson(entryJson)
                }
            }
            return UserSetupSnapshot(
                name = obj.optString("name", "Preset"),
                linkedStyleName = obj.optString("linkedStyleName", "").takeIf { it.isNotBlank() },
                bpm = if (obj.has("bpm")) obj.optDouble("bpm", 120.0).toFloat() else null,
                channels = chMap,
                reverbRoomSize = obj.optDouble("reverbRoomSize", 0.84).toFloat(),
                reverbDamping = obj.optDouble("reverbDamping", 0.28).toFloat(),
                reverbWetScale = obj.optDouble("reverbWetScale", 0.32).toFloat(),
                chorusRateHz = obj.optDouble("chorusRateHz", 0.85).toFloat(),
                chorusDepthMs = obj.optDouble("chorusDepthMs", 3.2).toFloat(),
                chorusFeedback = obj.optDouble("chorusFeedback", 0.22).toFloat(),
                chorusWetScale = obj.optDouble("chorusWetScale", 0.42).toFloat(),
                savedAtMs = obj.optLong("savedAtMs", 0L),
                arrangerEngineName = obj.optString("arrangerEngineName", "").takeIf { it.isNotBlank() },
                korgWrapAroundEnabled = if (obj.has("korgWrapAroundEnabled")) obj.optBoolean("korgWrapAroundEnabled") else null,
                korgWrapAroundKey = if (obj.has("korgWrapAroundKey")) obj.optInt("korgWrapAroundKey", 7) else null,
                korgBassToLowest = if (obj.has("korgBassToLowest")) obj.optBoolean("korgBassToLowest") else null,
                korgNttTablesEnabled = if (obj.has("korgNttTablesEnabled")) obj.optBoolean("korgNttTablesEnabled") else null,
                korgNttModeName = obj.optString("korgNttModeName", "").takeIf { it.isNotBlank() },
                korgCloseVoicingEnabled = if (obj.has("korgCloseVoicingEnabled")) obj.optBoolean("korgCloseVoicingEnabled") else null,
                korgOctaveBassEnabled = if (obj.has("korgOctaveBassEnabled")) obj.optBoolean("korgOctaveBassEnabled") else null,
                korgFullCv6Enabled = if (obj.has("korgFullCv6Enabled")) obj.optBoolean("korgFullCv6Enabled") else null,
                korgMidMeasureRetriggerEnabled = if (obj.has("korgMidMeasureRetriggerEnabled")) obj.optBoolean("korgMidMeasureRetriggerEnabled") else null,
                ketronRiffModeEnabled = if (obj.has("ketronRiffModeEnabled")) obj.optBoolean("ketronRiffModeEnabled") else null,
                ketronBassToLowest = if (obj.has("ketronBassToLowest")) obj.optBoolean("ketronBassToLowest") else null,
                rolandBassInversionEnabled = if (obj.has("rolandBassInversionEnabled")) obj.optBoolean("rolandBassInversionEnabled") else null,
                rolandCloseVoicingEnabled = if (obj.has("rolandCloseVoicingEnabled")) obj.optBoolean("rolandCloseVoicingEnabled") else null,
                humanizer5AxisEnabled = if (obj.has("humanizer5AxisEnabled")) obj.optBoolean("humanizer5AxisEnabled") else null
            )
        }
    }
}

/**
 * Manages User Registration Memory Banks (Banks A, B, C, D x 8 Slots = 32 Presets)
 * AND automatic non-destructive per-Style (.STY) performance profiles.
 * Saves Right 1, Right 2, Left, all Style Rhythm channels (CH 9-16), Volumes, Pans,
 * and all real-time SoundFont synthesis parameters (Cutoff, Resonance, ADSR, Vibrato, Drive)
 * without overwriting the original .sty file.
 */
object UserPresetBankManager {
    private const val PREFS_NAME = "user_preset_banks_v1"
    private var prefs: SharedPreferences? = null

    val bankNames = listOf("Banco A", "Banco B", "Banco C", "Banco D")
    var selectedBankIndex by mutableIntStateOf(0)
    var activeSlotIndex by mutableIntStateOf(-1)
    var activeStyleProfileName by mutableStateOf<String?>(null)

    // Key: "bankIndex:slotIndex" -> UserSetupSnapshot
    val bankPresets = mutableStateMapOf<String, UserSetupSnapshot>()

    // Key: normalized style filename (e.g. "forro.sty") -> UserSetupSnapshot
    val styleProfiles = mutableStateMapOf<String, UserSetupSnapshot>()

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            loadFromPrefs()
        }
    }

    private fun normalizeStyleKey(styleName: String): String {
        return try {
            val base = styleName.trim().lowercase().substringAfterLast('/')
                .removeSuffix(".sty")
                .replace(Regex("\\(\\d+\\)$"), "") // strip Android Downloads (1), (2) suffix
                .trim()
            val deaccented = java.text.Normalizer.normalize(base, java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
            deaccented.replace(Regex("[^a-z0-9]"), "")
        } catch (_: Throwable) {
            styleName.trim().lowercase().substringAfterLast('/').removeSuffix(".sty")
        }
    }

    fun getSlotPreset(bankIndex: Int, slotIndex: Int): UserSetupSnapshot? {
        return bankPresets["$bankIndex:$slotIndex"]
    }

    fun hasStyleProfile(styleName: String): Boolean {
        val key = normalizeStyleKey(styleName)
        val rawKey = styleName.trim().lowercase().substringAfterLast('/')
        return (key.isNotBlank() && styleProfiles.containsKey(key)) ||
            (rawKey.isNotBlank() && styleProfiles.containsKey(rawKey))
    }

    fun captureCurrentSnapshot(
        name: String,
        linkedStyleName: String? = null,
        bpm: Float? = null
    ): UserSetupSnapshot {
        val vm = MidiState.voiceManager
        val chMap = mutableMapOf<Int, ChannelPresetEntry>()
        val allCreatorTracks = MidiRhythmState.sectionTracks.values.flatten()

        for (ch in 0..15) {
            val ve = VoiceEngine.channels[ch]
            val currentSecTrack = MidiRhythmState.tracks.firstOrNull { it.channel - 1 == ch }
            val anySecTrackWithSf = allCreatorTracks.firstOrNull { it.channel - 1 == ch && it.soundFontVoice != null }
            val creatorTrack = if (currentSecTrack?.soundFontVoice != null) currentSecTrack else (anySecTrackWithSf ?: currentSecTrack)

            val sfFromCreator = creatorTrack?.soundFontVoice
            val sfFromSynth = MidiState.soundFontSynth.getChannelVoice(ch)
            val sfFromVm = vm?.let { if (it.isChannelSoundFont(ch)) it.channelSoundFontRemap[ch] else null }
            val sfFromVe = if (ve.isSoundFontMode) ve.soundFontVoice else null

            // Prefer creatorTrack's assigned SoundFont for rhythm channels (8..15), and VoiceEngine/Synth for live channels (0..3)
            val effectiveSf = if (ch in 8..15) {
                sfFromCreator ?: sfFromSynth ?: sfFromVm ?: sfFromVe
            } else {
                sfFromVe ?: sfFromSynth ?: sfFromVm ?: sfFromCreator
            }
            val isSfMode = effectiveSf != null

            val yVoice = vm?.channelRemap?.get(ch)
            val vol = if (ch in 8..15 && creatorTrack != null) creatorTrack.volume else (vm?.channelVolumes?.get(ch) ?: ve.volume)
            val pan = if (ch in 8..15 && creatorTrack != null) creatorTrack.pan else (vm?.channelPans?.get(ch) ?: ve.pan)
            val rev = if (ch in 8..15 && creatorTrack != null) creatorTrack.reverb else (vm?.channelReverbs?.get(ch) ?: ve.reverb)
            val cho = if (ch in 8..15 && creatorTrack != null) creatorTrack.chorus else (vm?.channelChoruses?.get(ch) ?: ve.chorus)
            val dspVal = if (ch in 8..15 && creatorTrack != null) creatorTrack.dsp else ve.dsp
            val synthCfg = SoundFontSynthParamsManager.getChannelConfig(ch)

            val isDrum = creatorTrack?.isDrumTrack ?: (ch == 8 || ch == 9)
            val rrEnabled = creatorTrack?.roundRobinEnabled ?: isDrum
            val mergedDrumParams = LinkedHashMap<Int, com.example.DrumKeyParams>()
            if (isDrum) {
                allCreatorTracks.filter { it.channel - 1 == ch && it.drumParams.isNotEmpty() }.forEach { t ->
                    mergedDrumParams.putAll(t.drumParams)
                }
                creatorTrack?.drumParams?.let { mergedDrumParams.putAll(it) }
                if (mergedDrumParams.isEmpty() && MidiState.liveDrumParams.isNotEmpty()) {
                    mergedDrumParams.putAll(MidiState.liveDrumParams)
                }
            }

            val effMsb = if (ch in 8..15 && creatorTrack != null) creatorTrack.bankMsb else (yVoice?.msb ?: ve.msb)
            val effLsb = if (ch in 8..15 && creatorTrack != null) creatorTrack.bankLsb else (yVoice?.lsb ?: ve.lsb)
            val effPc = if (ch in 8..15 && creatorTrack != null) creatorTrack.program else (yVoice?.pc ?: ve.pc)
            val resolvedYamahaName = (com.example.InstrumentDatabase.drumKits + com.example.InstrumentDatabase.instruments)
                .firstOrNull { it.msb == effMsb && it.lsb == effLsb && it.pc == effPc }?.name
                ?: yVoice?.name
                ?: ve.voiceName

            val enabledFlag = if (ch in 8..15) {
                creatorTrack?.let { !it.isMuted } ?: ve.isEnabled
            } else {
                ve.isEnabled
            }

            chMap[ch] = ChannelPresetEntry(
                channel = ch,
                isEnabled = enabledFlag,
                isSoundFontMode = isSfMode,
                soundFontVoice = effectiveSf,
                yamahaName = resolvedYamahaName,
                msb = effMsb,
                lsb = effLsb,
                pc = effPc,
                volume = vol,
                pan = pan,
                reverb = rev,
                chorus = cho,
                dsp = dspVal,
                isDrumTrack = isDrum,
                roundRobinEnabled = rrEnabled,
                drumParams = mergedDrumParams,
                synthConfig = synthCfg
            )
        }

        return UserSetupSnapshot(
            name = name,
            linkedStyleName = linkedStyleName,
            bpm = bpm,
            channels = chMap,
            reverbRoomSize = SoundFontSynthParamsManager.masterReverbRoomSize,
            reverbDamping = SoundFontSynthParamsManager.masterReverbDamping,
            reverbWetScale = SoundFontSynthParamsManager.masterReverbWetScale,
            chorusRateHz = SoundFontSynthParamsManager.masterChorusRateHz,
            chorusDepthMs = SoundFontSynthParamsManager.masterChorusDepthMs,
            chorusFeedback = SoundFontSynthParamsManager.masterChorusFeedback,
            chorusWetScale = SoundFontSynthParamsManager.masterChorusWetScale,
            arrangerEngineName = MidiState.activeArrangerEngine.name,
            korgWrapAroundEnabled = MidiState.korgWrapAroundEnabled,
            korgWrapAroundKey = MidiState.korgWrapAroundKey,
            korgBassToLowest = MidiState.korgBassToLowest,
            korgNttTablesEnabled = MidiState.korgNttTablesEnabled,
            korgNttModeName = MidiState.korgNttMode.name,
            korgCloseVoicingEnabled = MidiState.korgCloseVoicingEnabled,
            korgOctaveBassEnabled = MidiState.korgOctaveBassEnabled,
            korgFullCv6Enabled = MidiState.korgFullCv6Enabled,
            korgMidMeasureRetriggerEnabled = MidiState.korgMidMeasureRetriggerEnabled,
            ketronRiffModeEnabled = MidiState.ketronRiffModeEnabled,
            ketronBassToLowest = MidiState.ketronBassToLowest,
            rolandBassInversionEnabled = MidiState.rolandBassInversionEnabled,
            rolandCloseVoicingEnabled = MidiState.rolandCloseVoicingEnabled,
            humanizer5AxisEnabled = MidiState.humanizer5AxisEnabled
        )
    }

    fun applySnapshot(
        context: Context,
        snapshot: UserSetupSnapshot,
        onUpdateBpm: ((Float) -> Unit)? = null
    ) {
        init(context)
        SoundFontSynthParamsManager.init(context)
        MidiState.ensureSoundFontAudioActive(context)

        // Restaura o motor de arranjos (YAMAHA, KORG_PA, KETRON_SD, ROLAND_G8) e suas regras específicas
        // com que o ritmo foi salvo!
        snapshot.arrangerEngineName?.let { engName ->
            try {
                MidiState.activeArrangerEngine = com.example.ArrangerEngineType.valueOf(engName)
            } catch (_: Throwable) {}
        }
        snapshot.korgWrapAroundEnabled?.let { MidiState.korgWrapAroundEnabled = it }
        snapshot.korgWrapAroundKey?.let { MidiState.korgWrapAroundKey = it.coerceIn(0, 11) }
        snapshot.korgBassToLowest?.let { MidiState.korgBassToLowest = it }
        snapshot.korgNttTablesEnabled?.let { MidiState.korgNttTablesEnabled = it }
        snapshot.korgNttModeName?.let { modeName ->
            try {
                MidiState.korgNttMode = com.example.KorgNttMode.valueOf(modeName)
            } catch (_: Throwable) {}
        }
        snapshot.korgCloseVoicingEnabled?.let { MidiState.korgCloseVoicingEnabled = it }
        snapshot.korgOctaveBassEnabled?.let { MidiState.korgOctaveBassEnabled = it }
        snapshot.korgFullCv6Enabled?.let { MidiState.korgFullCv6Enabled = it }
        snapshot.korgMidMeasureRetriggerEnabled?.let { MidiState.korgMidMeasureRetriggerEnabled = it }
        snapshot.ketronRiffModeEnabled?.let { MidiState.ketronRiffModeEnabled = it }
        snapshot.ketronBassToLowest?.let { MidiState.ketronBassToLowest = it }
        snapshot.rolandBassInversionEnabled?.let { MidiState.rolandBassInversionEnabled = it }
        snapshot.rolandCloseVoicingEnabled?.let { MidiState.rolandCloseVoicingEnabled = it }
        snapshot.humanizer5AxisEnabled?.let { MidiState.humanizer5AxisEnabled = it }

        val vm = MidiState.voiceManager
        var anySoundFont = false
        val rhythmSfVoices = mutableListOf<SoundFontVoice>()
        val liveSfVoices = mutableListOf<SoundFontVoice>()

        SoundFontSynthParamsManager.updateMasterReverb(
            snapshot.reverbRoomSize,
            snapshot.reverbDamping,
            snapshot.reverbWetScale
        )
        SoundFontSynthParamsManager.updateMasterChorus(
            snapshot.chorusRateHz,
            snapshot.chorusDepthMs,
            snapshot.chorusFeedback,
            snapshot.chorusWetScale
        )

        for ((ch, entry) in snapshot.channels) {
            if (ch !in 0..15) continue
            val ve = VoiceEngine.channels[ch]
            ve.isEnabled = entry.isEnabled
            ve.volume = entry.volume
            ve.pan = entry.pan
            ve.reverb = entry.reverb
            ve.chorus = entry.chorus
            ve.dsp = entry.dsp

            vm?.setVolume(ch, entry.volume)
            vm?.setPan(ch, entry.pan)
            vm?.setReverb(ch, entry.reverb)
            vm?.setChorus(ch, entry.chorus)

            MidiState.soundFontSynth.setChannelDrumMode(ch, entry.isDrumTrack)
            MidiState.soundFontSynth.setChannelRoundRobin(ch, entry.roundRobinEnabled && entry.isDrumTrack)

            val rawSf = entry.soundFontVoice
            val resolvedSf = rawSf?.let { MidiState.soundFontRepository.resolveSoundFontVoice(context, it) }
            if (entry.isSoundFontMode && resolvedSf != null && File(resolvedSf.filePath).exists()) {
                anySoundFont = true
                if (ch in 8..15) rhythmSfVoices.add(resolvedSf) else liveSfVoices.add(resolvedSf)
                ve.isSoundFontMode = true
                ve.soundFontVoice = resolvedSf
                ve.voiceName = resolvedSf.name
                if (vm != null) {
                    vm.setSoundFontMapping(ch, resolvedSf)
                } else {
                    MidiState.soundFontSynth.setChannelVoice(ch, resolvedSf)
                }
                MidiState.soundFontSynth.setChannelDrumMode(ch, entry.isDrumTrack)
                MidiState.soundFontSynth.setChannelRoundRobin(ch, entry.roundRobinEnabled && entry.isDrumTrack)
                ve.isEnabled = entry.isEnabled
                MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                    secTrks.filter { it.channel - 1 == ch }.forEach { trk ->
                        trk.soundFontVoice = resolvedSf
                        trk.isDrumTrack = entry.isDrumTrack
                        trk.roundRobinEnabled = entry.roundRobinEnabled
                        trk.volume = entry.volume
                        trk.pan = entry.pan
                        trk.reverb = entry.reverb
                        trk.chorus = entry.chorus
                        trk.dsp = entry.dsp
                        if (entry.drumParams.isNotEmpty()) {
                            trk.drumParams.clear()
                            trk.drumParams.putAll(entry.drumParams)
                        }
                    }
                }
            } else {
                ve.isSoundFontMode = false
                ve.soundFontVoice = null
                ve.voiceName = entry.yamahaName
                ve.msb = entry.msb
                ve.lsb = entry.lsb
                ve.pc = entry.pc
                MidiState.soundFontSynth.setChannelVoice(ch, null)
                vm?.setMapping(ch, YamahaVoice(entry.yamahaName, entry.msb, entry.lsb, entry.pc))
                ve.isEnabled = entry.isEnabled
                if (ch in 8..15) {
                    MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                        secTrks.filter { it.channel - 1 == ch }.forEach { trk ->
                            trk.soundFontVoice = null
                            trk.bankMsb = entry.msb
                            trk.bankLsb = entry.lsb
                            trk.program = entry.pc
                            trk.isDrumTrack = entry.isDrumTrack
                            trk.roundRobinEnabled = entry.roundRobinEnabled
                            trk.volume = entry.volume
                            trk.pan = entry.pan
                            trk.reverb = entry.reverb
                            trk.chorus = entry.chorus
                            trk.dsp = entry.dsp
                            if (entry.drumParams.isNotEmpty()) {
                                trk.drumParams.clear()
                                trk.drumParams.putAll(entry.drumParams)
                            }
                        }
                    }
                }
                // PSR-S750 Data List p. 87 & 90: PART MODE -> Bank/PC FIRST, then Drum Tuning AFTER!
                if (ch in 8..15) {
                    MidiRhythmState.sendXgPartModeForTrack(ch, entry.isDrumTrack)
                }
                MidiDispatcher.sendProgramChange(ch, entry.msb, entry.lsb, entry.pc)
            }

            SoundFontSynthParamsManager.updateChannelConfig(
                channel = ch,
                config = entry.synthConfig,
                activeVoice = resolvedSf,
                saveToVoiceProfile = false
            )

            MidiDispatcher.sendControlChange(ch, 7, entry.volume)
            MidiDispatcher.sendControlChange(ch, 10, entry.pan)
            MidiDispatcher.sendControlChange(ch, 91, entry.reverb)
            MidiDispatcher.sendControlChange(ch, 93, entry.chorus)
            MidiDispatcher.sendControlChange(ch, 94, entry.dsp)

            // Apply Drum Tuning STRICTLY AFTER Program Change so PSR-S750 never wipes Drum Setup!
            if (entry.isDrumTrack && entry.drumParams.isNotEmpty()) {
                MidiRhythmState.applyDrumTuningToChannel(ch, entry.drumParams)
            }
        }

        val leftVe = VoiceEngine.channels[VoiceEngine.CH_LEFT]
        MidiState.isLeftSplitEnabled = leftVe.isEnabled && (leftVe.soundFontVoice != null || !anySoundFont)

        if (anySoundFont) {
            if (MidiState.soundOutputEngine == com.example.domain.soundfont.model.SoundOutputEngine.YAMAHA_HARDWARE) {
                MidiState.setSoundOutput(com.example.domain.soundfont.model.SoundOutputEngine.HYBRID_BOTH, context)
            } else {
                MidiState.ensureSoundFontAudioActive(context)
            }
            MidiState.soundFontRepository.preloadActiveRhythmAndParts(rhythmSfVoices, liveSfVoices)
        }
        snapshot.bpm?.let { onUpdateBpm?.invoke(it) }
    }

    fun saveToBankSlot(
        context: Context,
        bankIndex: Int,
        slotIndex: Int,
        customName: String? = null,
        linkedStyleName: String? = null,
        bpm: Float? = null
    ): UserSetupSnapshot {
        init(context)
        val defaultLabel = customName?.takeIf { it.isNotBlank() }
            ?: linkedStyleName?.removeSuffix(".sty")?.removeSuffix(".STY")?.takeIf { it.isNotBlank() && it != "Nenhum estilo carregado" }
            ?: "Reg ${('A' + bankIndex)}${slotIndex + 1}"
        val snap = captureCurrentSnapshot(defaultLabel, linkedStyleName, bpm)
        bankPresets["$bankIndex:$slotIndex"] = snap
        activeSlotIndex = slotIndex
        // If a style is currently loaded, also update its automatic style profile!
        if (!linkedStyleName.isNullOrBlank() &&
            !linkedStyleName.startsWith("Nenhum") &&
            !linkedStyleName.startsWith("Carregando") &&
            !linkedStyleName.startsWith("Erro")
        ) {
            val styleKey = normalizeStyleKey(linkedStyleName)
            styleProfiles[styleKey] = snap
            activeStyleProfileName = linkedStyleName
        }
        saveToPrefs()
        return snap
    }

    fun recallBankSlot(
        context: Context,
        bankIndex: Int,
        slotIndex: Int,
        onUpdateBpm: ((Float) -> Unit)? = null
    ): Boolean {
        init(context)
        val snap = bankPresets["$bankIndex:$slotIndex"] ?: return false
        activeSlotIndex = slotIndex
        applySnapshot(context, snap, onUpdateBpm)
        return true
    }

    fun clearBankSlot(context: Context, bankIndex: Int, slotIndex: Int) {
        init(context)
        bankPresets.remove("$bankIndex:$slotIndex")
        if (activeSlotIndex == slotIndex) activeSlotIndex = -1
        saveToPrefs()
    }

    fun saveStyleProfile(
        context: Context,
        styleName: String,
        bpm: Float? = null
    ): UserSetupSnapshot? {
        init(context)
        val key = normalizeStyleKey(styleName)
        if (key.isBlank() || styleName.startsWith("Nenhum") || styleName.startsWith("Carregando") || styleName.startsWith("Erro")) {
            return null
        }
        val snap = captureCurrentSnapshot(
            name = styleName.substringAfterLast('/'),
            linkedStyleName = styleName,
            bpm = bpm
        )
        val rawKey = styleName.trim().lowercase().substringAfterLast('/')
        styleProfiles[key] = snap
        if (rawKey.isNotBlank()) {
            styleProfiles[rawKey] = snap
        }
        activeStyleProfileName = styleName
        saveToPrefs()
        return snap
    }

    const val EMBEDDED_STY_PROFILE_PREFIX = "AISTUDIO_SF2_V1:"

    fun encodeEmbeddedStyleProfile(bpm: Float? = null): String {
        val snap = captureCurrentSnapshot(name = "EmbeddedStyle", bpm = bpm)
        val jsonBytes = snap.toJson().toString().toByteArray(Charsets.UTF_8)
        val b64 = android.util.Base64.encodeToString(jsonBytes, android.util.Base64.NO_WRAP)
        return EMBEDDED_STY_PROFILE_PREFIX + b64
    }

    fun extractEmbeddedSnapshotFromSty(styFile: com.example.domain.models.StyFile): UserSetupSnapshot? {
        for (section in styFile.sections.values) {
            for (track in section.tracks.values) {
                for (ev in track.events) {
                    if (ev is com.example.domain.models.MidiEvent.Meta && ev.type == 0x01) {
                        val text = try { String(ev.data, Charsets.UTF_8) } catch (_: Throwable) { "" }
                        if (text.startsWith(EMBEDDED_STY_PROFILE_PREFIX)) {
                            val b64 = text.removePrefix(EMBEDDED_STY_PROFILE_PREFIX).trim()
                            return try {
                                val jsonBytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                val jsonStr = String(jsonBytes, Charsets.UTF_8)
                                UserSetupSnapshot.fromJson(JSONObject(jsonStr))
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    /**
     * Extracts Yamaha Bank MSB/LSB/PC, Volume/Pan/Reverb/Chorus/DSP, and Drum Setup NRPNs (24..30) /
     * XG Drum Setup SysEx (F0 43 10 4C 3n key param val F7) directly from any .STY file's MIDI tracks.
     * Ensures that loading any Yamaha .STY or self-created .STY immediately populates the exact kits,
     * drum tunings, and instruments even without a pre-existing SharedPreferences profile.
     */
    fun extractNativeStySetupAndApply(
        context: Context,
        styFile: com.example.domain.models.StyFile
    ): Boolean {
        val msbMap = IntArray(16) { if (it == 8 || it == 9) 127 else 0 }
        val lsbMap = IntArray(16) { 0 }
        val pcMap = IntArray(16) { -1 }
        val volMap = IntArray(16) { -1 }
        val panMap = IntArray(16) { -1 }
        val revMap = IntArray(16) { -1 }
        val choMap = IntArray(16) { -1 }
        val dspMap = IntArray(16) { -1 }
        val drumMapByCh = Array(16) { LinkedHashMap<Int, com.example.DrumKeyParams>() }

        val nrpnMsb = IntArray(16) { -1 }
        val nrpnLsb = IntArray(16) { -1 }

        // Scan sections in order (SInt first if present, then MainA, then remaining sections)
        val orderedSections = styFile.sections.entries.sortedWith(
            compareBy(
                { if (it.key == com.example.domain.models.StyleSection.SInt) 0 else if (it.key == com.example.domain.models.StyleSection.MainA) 1 else 2 },
                { it.value.startTick }
            )
        )

        var foundAnyVoiceOrDrum = false
        for ((_, secData) in orderedSections) {
            for (track in secData.tracks.values) {
                // Only inspect initial setup events (tick == 0) so mid-track dynamic changes don't overwrite base setup
                for (ev in track.events) {
                    if (ev.tick > 0L) continue
                    when (ev) {
                        is com.example.domain.models.MidiEvent.ControlChange -> {
                            val ch = ev.channel.coerceIn(0, 15)
                            when (ev.controller) {
                                0 -> msbMap[ch] = ev.value.coerceIn(0, 127)
                                32 -> lsbMap[ch] = ev.value.coerceIn(0, 127)
                                7 -> if (volMap[ch] < 0) volMap[ch] = ev.value.coerceIn(0, 127)
                                10 -> if (panMap[ch] < 0) panMap[ch] = ev.value.coerceIn(0, 127)
                                91 -> if (revMap[ch] < 0) revMap[ch] = ev.value.coerceIn(0, 127)
                                93 -> if (choMap[ch] < 0) choMap[ch] = ev.value.coerceIn(0, 127)
                                94 -> if (dspMap[ch] < 0) dspMap[ch] = ev.value.coerceIn(0, 127)
                                99 -> nrpnMsb[ch] = ev.value.coerceIn(0, 127)
                                98 -> nrpnLsb[ch] = ev.value.coerceIn(0, 127)
                                6 -> {
                                    val msb = nrpnMsb[ch]
                                    val key = nrpnLsb[ch]
                                    if (msb in 24..30 && key in 0..127) {
                                        val dp = drumMapByCh[ch].getOrPut(key) { com.example.DrumKeyParams() }
                                        when (msb) {
                                            24 -> dp.pitchCoarse = ev.value.coerceIn(0, 127)
                                            25 -> dp.pitchFine = ev.value.coerceIn(0, 127)
                                            26 -> dp.level = ev.value.coerceIn(0, 127)
                                            28 -> dp.pan = ev.value.coerceIn(0, 127)
                                            29 -> dp.reverb = ev.value.coerceIn(0, 127)
                                            30 -> dp.chorus = ev.value.coerceIn(0, 127)
                                        }
                                        foundAnyVoiceOrDrum = true
                                    }
                                }
                            }
                        }
                        is com.example.domain.models.MidiEvent.ProgramChange -> {
                            val ch = ev.channel.coerceIn(0, 15)
                            if (pcMap[ch] < 0) {
                                pcMap[ch] = ev.program.coerceIn(0, 127)
                                foundAnyVoiceOrDrum = true
                            }
                        }
                        is com.example.domain.models.MidiEvent.SysEx -> {
                            val d = ev.data
                            // XG Drum Setup SysEx: F0 43 10 4C 3n key param val F7
                            if (d.size >= 8 &&
                                (d[0].toInt() and 0xFF) == 0xF0 &&
                                (d[1].toInt() and 0xFF) == 0x43 &&
                                (d[3].toInt() and 0xFF) == 0x4C
                            ) {
                                val addrH = d[4].toInt() and 0xFF
                                if (addrH == 0x30 || addrH == 0x31) {
                                    val targetCh = if (addrH == 0x31) 8 else 9
                                    val key = d[5].toInt() and 0x7F
                                    val paramId = d[6].toInt() and 0x7F
                                    val value = d[7].toInt() and 0x7F
                                    val dp = drumMapByCh[targetCh].getOrPut(key) { com.example.DrumKeyParams() }
                                    when (paramId) {
                                        0 -> dp.pitchCoarse = value
                                        1 -> dp.pitchFine = value
                                        2 -> dp.level = value
                                        4 -> dp.pan = value
                                        5 -> dp.reverb = value
                                        6 -> dp.chorus = value
                                    }
                                    foundAnyVoiceOrDrum = true
                                }
                            }
                        }
                        else -> {}
                    }
                }
            }
        }

        if (!foundAnyVoiceOrDrum) return false

        val vm = MidiState.voiceManager
        MidiState.liveDrumParams.clear()
        com.example.domain.audio.NativeAudioBridge.resetDrumTuning()

        for (ch in 8..15) {
            val pc = pcMap[ch]
            val msb = msbMap[ch]
            val lsb = lsbMap[ch]
            val isDrum = (ch == 8 || ch == 9 || msb == 127 || msb == 126)
            val ve = VoiceEngine.channels[ch]

            if (pc >= 0) {
                val resolvedName = (com.example.InstrumentDatabase.drumKits + com.example.InstrumentDatabase.instruments)
                    .firstOrNull { it.msb == msb && it.lsb == lsb && it.pc == pc }?.name
                    ?: (com.example.InstrumentDatabase.drumKits + com.example.InstrumentDatabase.instruments)
                        .firstOrNull { it.pc == pc && (isDrum == (it.msb == 127 || it.msb == 126)) }?.name
                    ?: if (isDrum) "DrumKit ($msb-$lsb-$pc)" else "Voice ($msb-$lsb-$pc)"

                // Only override channel voice with Yamaha hardware voice if not already bound to a SoundFont in SoundFont-only mode
                if (MidiState.soundOutputEngine == SoundOutputEngine.YAMAHA_HARDWARE || vm?.isChannelSoundFont(ch) != true) {
                    ve.isSoundFontMode = false
                    ve.soundFontVoice = null
                    ve.msb = msb
                    ve.lsb = lsb
                    ve.pc = pc
                    ve.voiceName = resolvedName
                    vm?.setMapping(ch, YamahaVoice(resolvedName, msb, lsb, pc))
                    MidiRhythmState.sendXgPartModeForTrack(ch, isDrum)
                    MidiDispatcher.sendProgramChange(ch, msb, lsb, pc)
                }
            }

            if (volMap[ch] >= 0) {
                ve.volume = volMap[ch]
                vm?.setVolume(ch, volMap[ch])
                MidiDispatcher.sendControlChange(ch, 7, volMap[ch])
            }
            if (panMap[ch] >= 0) {
                ve.pan = panMap[ch]
                vm?.setPan(ch, panMap[ch])
                MidiDispatcher.sendControlChange(ch, 10, panMap[ch])
            }
            if (revMap[ch] >= 0) {
                ve.reverb = revMap[ch]
                vm?.setReverb(ch, revMap[ch])
                MidiDispatcher.sendControlChange(ch, 91, revMap[ch])
            }
            if (choMap[ch] >= 0) {
                ve.chorus = choMap[ch]
                vm?.setChorus(ch, choMap[ch])
                MidiDispatcher.sendControlChange(ch, 93, choMap[ch])
            }
            if (dspMap[ch] >= 0) {
                ve.dsp = dspMap[ch]
                MidiDispatcher.sendControlChange(ch, 94, dspMap[ch])
            }

            if (isDrum && drumMapByCh[ch].isNotEmpty()) {
                MidiRhythmState.applyDrumTuningToChannel(ch, drumMapByCh[ch])
                MidiRhythmState.sectionTracks.values.forEach { secTrks ->
                    secTrks.filter { it.channel - 1 == ch }.forEach { trk ->
                        trk.drumParams.clear()
                        trk.drumParams.putAll(drumMapByCh[ch])
                    }
                }
            }
        }
        return true
    }

    fun restoreForLoadedSty(
        context: Context,
        styFile: com.example.domain.models.StyFile,
        styleName: String,
        onUpdateBpm: ((Float) -> Unit)? = null
    ): Boolean {
        init(context)
        val key = normalizeStyleKey(styleName)
        val rawKey = styleName.trim().lowercase().substringAfterLast('/')
        val embeddedSnap = extractEmbeddedSnapshotFromSty(styFile)
        val savedSnap = styleProfiles[key] ?: styleProfiles[rawKey]
        val finalSnap = if (embeddedSnap != null && (savedSnap == null || embeddedSnap.savedAtMs >= savedSnap.savedAtMs)) {
            embeddedSnap
        } else {
            savedSnap ?: embeddedSnap
        }

        if (finalSnap != null) {
            if ((savedSnap == null || (embeddedSnap != null && embeddedSnap.savedAtMs >= savedSnap.savedAtMs)) && key.isNotBlank()) {
                styleProfiles[key] = finalSnap
                if (rawKey.isNotBlank()) styleProfiles[rawKey] = finalSnap
                saveToPrefs()
            }
            activeStyleProfileName = styleName
            applySnapshot(context, finalSnap, onUpdateBpm)
            return true
        }

        // Fallback: no saved profile or embedded JSON -> read Yamaha voices & Drum Setup directly from .STY MIDI events!
        if (styFile.defaultBpm in 20.0..300.0) {
            onUpdateBpm?.invoke(styFile.defaultBpm.toFloat())
        }
        return extractNativeStySetupAndApply(context, styFile)
    }

    fun getSavedBpmForStyleOrNull(context: Context, styleName: String): Float? {
        init(context)
        val key = normalizeStyleKey(styleName)
        val rawKey = styleName.trim().lowercase().substringAfterLast('/')
        val snap = styleProfiles[key] ?: styleProfiles[rawKey] ?: return null
        return snap.bpm?.takeIf { it in 20f..300f }
    }

    fun loadStyleProfileIfExists(
        context: Context,
        styleName: String,
        onUpdateBpm: ((Float) -> Unit)? = null
    ): Boolean {
        init(context)
        val key = normalizeStyleKey(styleName)
        val rawKey = styleName.trim().lowercase().substringAfterLast('/')
        val snap = styleProfiles[key] ?: styleProfiles[rawKey] ?: return false
        activeStyleProfileName = styleName
        applySnapshot(context, snap, onUpdateBpm)
        return true
    }

    private fun saveToPrefs() {
        val p = prefs ?: return
        try {
            val root = JSONObject()
            val banksObj = JSONObject()
            for ((k, snap) in bankPresets) {
                banksObj.put(k, snap.toJson())
            }
            root.put("banks", banksObj)

            val stylesObj = JSONObject()
            for ((k, snap) in styleProfiles) {
                stylesObj.put(k, snap.toJson())
            }
            root.put("styles", stylesObj)

            p.edit().putString("preset_banks_json", root.toString()).apply()
        } catch (_: Exception) {
        }
    }

    private fun loadFromPrefs() {
        val p = prefs ?: return
        val raw = p.getString("preset_banks_json", null) ?: return
        try {
            val root = JSONObject(raw)
            bankPresets.clear()
            val banksObj = root.optJSONObject("banks")
            if (banksObj != null) {
                val keys = banksObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val snapJson = banksObj.optJSONObject(k) ?: continue
                    bankPresets[k] = UserSetupSnapshot.fromJson(snapJson)
                }
            }

            styleProfiles.clear()
            val stylesObj = root.optJSONObject("styles")
            if (stylesObj != null) {
                val keys = stylesObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val snapJson = stylesObj.optJSONObject(k) ?: continue
                    styleProfiles[k] = UserSetupSnapshot.fromJson(snapJson)
                }
            }
        } catch (_: Exception) {
        }
    }
}
