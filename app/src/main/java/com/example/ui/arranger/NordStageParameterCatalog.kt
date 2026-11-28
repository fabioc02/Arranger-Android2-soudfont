package com.example.ui.arranger

/**
 * Catálogo Oficial Bit-Exact dos 920 Parâmetros Internos de Estado do Motor
 * Clavia Nord Stage 4 / WX Stage-IV (Seção 10 de DOCUMENTACAO_ENGENHARIA_REVERSA_WXSTAGE_NORD_DECODER.md).
 *
 * Contagem exata por módulo (Total = 920 parâmetros internos):
 *  - Drawbars.* (1)
 *  - common.* (55)
 *  - organ.* (31), organA.* (5), organADrawbars.* (30), organAVibPerc.* (5),
 *    organB.* (5), organBDrawbars.* (30), organBVibPerc.* (5), organFx.* (59)
 *  - piano.* (17), pianoA.* (14), pianoAFx.* (59), pianoB.* (14), pianoBFx.* (59)
 *  - synth.* (33),
 *    synthA.* (50), synthAFx.* (59), synthASound.* (57),
 *    synthB.* (50), synthBFx.* (59), synthBSound.* (57),
 *    synthC.* (50), synthCFx.* (59), synthCSound.* (57)
 */
data class NordParamSpec(
    val id: String,
    val module: String,
    val name: String,
    val label: String,
    val min: Float = 0f,
    val max: Float = 1f,
    val defaultVal: Float = 0f,
    val step: Int = 0,
    val unit: String = "",
    val options: List<String> = emptyList(),
    val isMorphDelta: Boolean = false
)

object NordStageParameterCatalog {

    val modulesOrder: List<String> = listOf(
        "Drawbars",
        "common",
        "organ",
        "organA",
        "organADrawbars",
        "organAVibPerc",
        "organB",
        "organBDrawbars",
        "organBVibPerc",
        "organFx",
        "piano",
        "pianoA",
        "pianoAFx",
        "pianoB",
        "pianoBFx",
        "synth",
        "synthA",
        "synthAFx",
        "synthASound",
        "synthB",
        "synthBFx",
        "synthBSound",
        "synthC",
        "synthCFx",
        "synthCSound"
    )

    val allParameters: List<NordParamSpec> by lazy {
        val list = ArrayList<NordParamSpec>(920)

        fun addRaw(
            module: String,
            param: String,
            label: String = param,
            min: Float = 0f,
            max: Float = 1f,
            def: Float = 0f,
            step: Int = 0,
            unit: String = "",
            options: List<String> = emptyList()
        ) {
            val isMorph = param.endsWith(".morphWheel") ||
                param.endsWith(".morphCtrlPedal") ||
                param.endsWith(".morphAfterTouch")
            list.add(
                NordParamSpec(
                    id = "$module.$param",
                    module = module,
                    name = param,
                    label = label,
                    min = min,
                    max = max,
                    defaultVal = def,
                    step = step,
                    unit = unit,
                    options = options,
                    isMorphDelta = isMorph
                )
            )
        }

        fun addWithMorph(
            module: String,
            param: String,
            label: String = param,
            min: Float = 0f,
            max: Float = 1f,
            def: Float = 0f,
            step: Int = 0,
            unit: String = "",
            options: List<String> = emptyList()
        ) {
            addRaw(module, param, label, min, max, def, step, unit, options)
            val span = (max - min).coerceAtLeast(1f)
            addRaw(module, "$param.morphAfterTouch", "$label (Morph Aftertouch)", -span, span, 0f, 0, unit)
            addRaw(module, "$param.morphCtrlPedal", "$label (Morph Control Pedal)", -span, span, 0f, 0, unit)
            addRaw(module, "$param.morphWheel", "$label (Morph Mod Wheel)", -span, span, 0f, 0, unit)
        }

        // ====================================================================
        // 10.Drawbars (1 parâmetro)
        // ====================================================================
        addRaw("Drawbars", "org_Preset_kDb", "Drawbar Master Preset Bank", 0f, 8f, 8f, 7)

        // ====================================================================
        // 10.common (55 parâmetros)
        // ====================================================================
        addRaw("common", "audioRoutingBusLeslie", "Audio Routing Bus Leslie", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "audioRoutingBusOrg", "Audio Routing Bus Organ", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "audioRoutingBusPnoA", "Audio Routing Bus Piano A", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "audioRoutingBusPnoB", "Audio Routing Bus Piano B", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "audioRoutingBusSynA", "Audio Routing Bus Synth A", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "audioRoutingBusSynB", "Audio Routing Bus Synth B", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "audioRoutingBusSynC", "Audio Routing Bus Synth C", 0f, 3f, 0f, 3, options = listOf("Main 1-2", "Sub 3-4", "Out 3", "Out 4"))
        addRaw("common", "auxKbdEnable", "Aux Keyboard Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "auxKbdVelCurve", "Aux Keyboard Velocity Curve", 0f, 2f, 1f, 2, options = listOf("Light", "Medium", "Heavy"))
        addRaw("common", "effectsCmpGlobal", "Global Compressor Enable", 0f, 1f, 0f, 1, options = listOf("Per Layer", "Global"))
        addRaw("common", "effectsDlyGlobal", "Global Delay Enable", 0f, 1f, 0f, 1, options = listOf("Per Layer", "Global"))
        addRaw("common", "effectsRvbGlobal", "Global Reverb Enable", 0f, 1f, 1f, 1, options = listOf("Per Layer", "Global"))
        addRaw("common", "fxEnable", "Master Effects Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "fxSectionFocus", "FX Section Focus", 0f, 2f, 1f, 2, options = listOf("Organ", "Piano", "Synth"))
        addRaw("common", "layerScene", "Layer Scene I / II", 0f, 1f, 0f, 1, options = listOf("Scene I", "Scene II"))
        addRaw("common", "masterClockKbdSync", "Master Clock Keyboard Sync", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "masterClockRate", "Master Clock Tempo", 30f, 240f, 120f, 209, "BPM")
        addRaw("common", "orgPresetNameHash", "Organ Preset Name Hash", 0f, 65535f, 0f)
        addRaw("common", "orgPresetPos", "Organ Preset Position", 0f, 127f, 0f, 126)
        addRaw("common", "pdlLayerSceneEnable", "Pedal Layer Scene Toggle", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "pdlTapEnable", "Pedal Tap Tempo Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "pnoPresetLayerCntA", "Piano Preset Layer Count A", 1f, 2f, 1f, 1)
        addRaw("common", "pnoPresetLayerCntB", "Piano Preset Layer Count B", 1f, 2f, 1f, 1)
        addRaw("common", "pnoPresetNameHashA", "Piano A Preset Name Hash", 0f, 65535f, 0f)
        addRaw("common", "pnoPresetNameHashB", "Piano B Preset Name Hash", 0f, 65535f, 0f)
        addRaw("common", "pnoPresetPos", "Piano Preset Position", 0f, 127f, 0f, 126)
        addRaw("common", "sectionEnableOrg", "Organ Section Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnableOrg_I", "Organ Section Scene I", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnableOrg_II", "Organ Section Scene II", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnablePno", "Piano Section Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnablePno_I", "Piano Section Scene I", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnablePno_II", "Piano Section Scene II", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnableSyn", "Synth Section Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnableSyn_I", "Synth Section Scene I", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "sectionEnableSyn_II", "Synth Section Scene II", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        addRaw("common", "splitEnabled", "Keyboard Split Master Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "splitEnabledHigh", "Split High Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "splitEnabledLow", "Split Low Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "splitEnabledMid", "Split Mid Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "splitPosHigh", "Split High MIDI Note", 21f, 108f, 72f, 86, "MIDI")
        addRaw("common", "splitPosLow", "Split Low MIDI Note", 21f, 108f, 48f, 86, "MIDI")
        addRaw("common", "splitPosMid", "Split Mid MIDI Note", 21f, 108f, 60f, 86, "MIDI")
        addRaw("common", "splitWidth", "Global Split Crossfade Width", 0f, 2f, 0f, 2, options = listOf("Off", "Small", "Large"))
        addRaw("common", "splitWidthHigh", "Split High Crossfade Width", 0f, 2f, 0f, 2, options = listOf("Off", "Small", "Large"))
        addRaw("common", "splitWidthLow", "Split Low Crossfade Width", 0f, 2f, 0f, 2, options = listOf("Off", "Small", "Large"))
        addRaw("common", "splitWidthMid", "Split Mid Crossfade Width", 0f, 2f, 0f, 2, options = listOf("Off", "Small", "Large"))
        addRaw("common", "synPresetLayerCntA", "Synth Preset Layer Count A", 1f, 3f, 1f, 2)
        addRaw("common", "synPresetLayerCntB", "Synth Preset Layer Count B", 1f, 3f, 1f, 2)
        addRaw("common", "synPresetLayerCntC", "Synth Preset Layer Count C", 1f, 3f, 1f, 2)
        addRaw("common", "synPresetNameHashA", "Synth A Preset Name Hash", 0f, 65535f, 0f)
        addRaw("common", "synPresetNameHashB", "Synth B Preset Name Hash", 0f, 65535f, 0f)
        addRaw("common", "synPresetNameHashC", "Synth C Preset Name Hash", 0f, 65535f, 0f)
        addRaw("common", "synPresetPos", "Synth Preset Position", 0f, 127f, 0f, 126)
        addRaw("common", "transposeEnable", "Global Transpose Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("common", "transposeValue", "Global Transpose Semitones", -6f, 6f, 0f, 11, "st")

        // ====================================================================
        // 10.organ (31 parâmetros)
        // ====================================================================
        addRaw("organ", "auxKbdControl", "Organ Aux KB Control", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("organ", "effectsLeslieDrv", "Leslie Rotary Tube Drive", 0f, 1f, 0.18f)
        addRaw("organ", "effectsLeslieEnable", "Leslie Rotary Speaker Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addWithMorph("organ", "effectsLeslieSpeed", "Leslie Speed (Stop/Slow/Fast)", 0f, 2f, 1f, 2, options = listOf("Stop", "Slow", "Fast"))
        addRaw("organ", "effectsLeslieStopMode", "Leslie Stop Mode Brake", 0f, 1f, 0f, 1, options = listOf("Normal", "Stop Enabled"))
        addRaw("organ", "layerEnableOrg", "Organ Active Layers Bitmask", 0f, 3f, 1f, 3)
        addRaw("organ", "layerEnableOrg_I", "Organ Scene I Layers", 0f, 3f, 1f, 3)
        addRaw("organ", "layerEnableOrg_II", "Organ Scene II Layers", 0f, 3f, 1f, 3)
        addRaw("organ", "layerFocusOrg", "Organ Focused Layer", 0f, 1f, 0f, 1, options = listOf("Organ A", "Organ B"))
        addRaw("organ", "layerFocusOrg_I", "Organ Focused Layer Scene I", 0f, 1f, 0f, 1, options = listOf("Organ A", "Organ B"))
        addRaw("organ", "layerFocusOrg_II", "Organ Focused Layer Scene II", 0f, 1f, 0f, 1, options = listOf("Organ A", "Organ B"))
        addWithMorph("organ", "layerLevelOrgA", "Organ A Output Level", 0f, 1f, 0.85f)
        addWithMorph("organ", "layerLevelOrgB", "Organ B Output Level", 0f, 1f, 0.80f)
        addRaw("organ", "leslieHornAngle", "Leslie Horn Rotor Angle", 0f, 360f, 0f, 0, "deg")
        addRaw("organ", "leslieMicDistance", "Leslie Microphone Distance", 0f, 2f, 1f, 2, options = listOf("Close", "Normal", "Far"))
        addRaw("organ", "leslieRotorAngle", "Leslie Bass Rotor Angle", 0f, 360f, 0f, 0, "deg")
        addRaw("organ", "leslieStopPreset", "Leslie Stop Position Preset", 0f, 1f, 0f, 1)
        addRaw("organ", "orgPStickEnable", "Organ Pitch Stick Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("organ", "polyPercEnable", "Polyphonic Percussion Mode", 0f, 1f, 0f, 1, options = listOf("Mono Single", "Poly"))
        addRaw("organ", "vibratoTypeB3", "B3 Scanner Vibrato Mode", 0f, 5f, 3f, 5, options = listOf("V1", "C1", "V2", "C2", "V3", "C3"))
        addRaw("organ", "vibratoTypeFarfisa", "Farfisa Vibrato Mode", 0f, 3f, 0f, 3, options = listOf("Light Slow", "Light Fast", "Heavy Slow", "Heavy Fast"))
        addRaw("organ", "vibratoTypeVox", "Vox Vibrato Rate/Depth", 0f, 1f, 0.5f)

        // ====================================================================
        // 10.organA (5 parâmetros) & 10.organB (5 parâmetros)
        // ====================================================================
        for (mod in listOf("organA", "organB")) {
            addRaw(mod, "kbZone", "Keyboard Split Zone", 0f, 7f, 0f, 6)
            addRaw(mod, "model", "Organ Model", 0f, 5f, 0f, 5, options = listOf("B3", "Vox", "Farfisa", "Pipe 1", "Pipe 2", "B3 Bass"))
            addRaw(mod, "octaveShift", "Octave Shift", -2f, 2f, 0f, 4, "oct")
            addRaw(mod, "presetEnable", "Drawbar Preset Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "sustainEnable", "Sustain Pedal Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
        }

        // ====================================================================
        // 10.organADrawbars (30 parâmetros) & 10.organBDrawbars (30 parâmetros)
        // ====================================================================
        val drawbarFeet = listOf("16'", "5 1/3'", "8'", "4'", "2 2/3'", "2'", "1 3/5'", "1 1/3'", "1'")
        for (mod in listOf("organADrawbars", "organBDrawbars")) {
            val isA = (mod == "organADrawbars")
            addRaw(mod, "org_Preset_kDb1", "Drawbar 1 (${drawbarFeet[0]})", 0f, 8f, if (isA) 8f else 0f, 7)
            addRaw(mod, "org_Preset_kDb2", "Drawbar 2 (${drawbarFeet[1]})", 0f, 8f, if (isA) 8f else 0f, 7)
            for (i in 3..9) {
                val defVal = if (isA) (if (i == 3 || i == 9) 8f else 0f) else (if (i == 3 || i == 4) 8f else 0f)
                addWithMorph(mod, "org_Preset_kDb$i", "Drawbar $i (${drawbarFeet[i - 1]})", 0f, 8f, defVal, 7)
            }
        }

        // ====================================================================
        // 10.organAVibPerc (5 parâmetros) & 10.organBVibPerc (5 parâmetros)
        // ====================================================================
        for (mod in listOf("organAVibPerc", "organBVibPerc")) {
            addRaw(mod, "org_Preset_kB3PercEnable", "B3 Percussion Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "org_Preset_kB3PercHarmonic", "B3 Percussion Harmonic", 0f, 1f, 1f, 1, options = listOf("2nd (4')", "3rd (2 2/3')"))
            addRaw(mod, "org_Preset_kB3PercLevel", "B3 Percussion Level", 0f, 1f, 0f, 1, options = listOf("Normal", "Soft (-6dB)"))
            addRaw(mod, "org_Preset_kB3PercSpeed", "B3 Percussion Decay Speed", 0f, 1f, 1f, 1, options = listOf("Slow (420ms)", "Fast (160ms)"))
            addRaw(mod, "org_Preset_kVibratoEnable", "Vibrato / Chorus Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        }

        // ====================================================================
        // Helper para os 6 módulos FX idênticos de 59 parâmetros:
        // 10.organFx (59), 10.pianoAFx (59), 10.pianoBFx (59),
        // 10.synthAFx (59), 10.synthBFx (59), 10.synthCFx (59)
        // ====================================================================
        fun populateFxModule59(mod: String) {
            addRaw(mod, "ampBass", "EQ Bass (100 Hz)", -15f, 15f, 0f, 0, "dB")
            addWithMorph(mod, "ampDrive", "Amp / Tube Drive", 0f, 1f, 0.20f)
            addRaw(mod, "ampEnable", "Amp Sim & EQ Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "ampMid", "EQ Mid Gain", -15f, 15f, 0f, 0, "dB")
            addWithMorph(mod, "ampMidFreq", "EQ Mid Frequency", 200f, 8000f, 1200f, 0, "Hz")
            addRaw(mod, "ampTreble", "EQ Treble (4 kHz)", -15f, 15f, 0f, 0, "dB")
            addRaw(mod, "ampTypeNew", "Amp & Cabinet Model", 0f, 4f, 0f, 4, options = listOf("Tube Drive", "Twin", "JC-120", "Small", "Rotary"))
            addRaw(mod, "dlyClkEnable", "Delay Clock Sync Enable", 0f, 1f, 0f, 1, options = listOf("Free ms", "Tempo Sync"))
            addRaw(mod, "dlyEnable", "Delay Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "dlyFbFxType", "Delay Feedback FX Type", 0f, 3f, 0f, 3, options = listOf("Off", "Chorus", "Vib", "Flanger"))
            addWithMorph(mod, "dlyFbkAmt", "Delay Feedback Amount", 0f, 0.92f, 0.35f)
            addRaw(mod, "dlyFbkFilt", "Delay Feedback Filter", 0f, 3f, 0f, 3, options = listOf("Off", "LowPass", "HighPass", "BandPass"))
            addRaw(mod, "dlyFbkPingPong", "Delay Ping-Pong Mode", 0f, 3f, 0f, 3, options = listOf("Off", "PP 1", "PP 2", "PP 3"))
            addWithMorph(mod, "dlyMix", "Delay Dry/Wet Mix", 0f, 1f, 0.28f)
            addRaw(mod, "dlyMode", "Delay Analog BBD Tape Mode", 0f, 1f, 0f, 1, options = listOf("Digital", "Analog Tape"))
            addWithMorph(mod, "dlyRateClkDiv", "Delay Time / Clock Div", 0.02f, 1.50f, 0.36f, 0, "s")
            addWithMorph(mod, "fx1Amt", "Mod 1 Amount", 0f, 1f, 0.45f)
            addRaw(mod, "fx1ClkEnable", "Mod 1 Clock Sync Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "fx1Enable", "Mod 1 Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addWithMorph(mod, "fx1RateClkDiv", "Mod 1 Rate / Clock Div", 0f, 1f, 0.45f)
            addRaw(mod, "fx1Type", "Mod 1 Effect Type", 0f, 5f, 1f, 5, options = listOf("Ring Mod", "Tremolo", "Auto-Pan", "Wah-Wah", "Auto-Wah 1", "Auto-Wah 2"))
            addWithMorph(mod, "fx2Amt", "Mod 2 Depth / Amount", 0f, 1f, 0.45f)
            addRaw(mod, "fx2Enable", "Mod 2 Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addWithMorph(mod, "fx2Rate", "Mod 2 Rate", 0f, 1f, 0.35f)
            addRaw(mod, "fx2Type", "Mod 2 Effect Type", 0f, 6f, 4f, 6, options = listOf("Phaser 1", "Phaser 2", "Flanger", "Vibe", "Chorus 1", "Chorus 2", "Ensemble"))
            addWithMorph(mod, "rvbAmt", "Nord Reverb Amount", 0f, 1f, 0.26f)
            addRaw(mod, "rvbColor", "Reverb Tone Color", 0f, 2f, 0f, 2, options = listOf("Normal", "Bright", "Dark"))
            addRaw(mod, "rvbEnable", "Nord Reverb Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "rvbType", "Nord Reverb Space Type", 0f, 7f, 3f, 7, options = listOf("Booth", "Room", "Stage 1", "Stage 2", "Hall 1", "Hall 2", "Cathedral", "Spring"))
        }

        // 10.organFx (59 parâmetros)
        populateFxModule59("organFx")

        // ====================================================================
        // 10.piano (17 parâmetros)
        // ====================================================================
        addRaw("piano", "auxKbdControl", "Piano Aux KB Control", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("piano", "effectsSectionModePno", "Piano FX Section Mode", 0f, 1f, 0f, 1, options = listOf("Per Layer", "Unified"))
        addRaw("piano", "fxLayerFocusPno", "Piano FX Layer Focus", 0f, 1f, 0f, 1, options = listOf("Piano A", "Piano B"))
        addRaw("piano", "layerEnablePno", "Piano Active Layers", 0f, 3f, 1f, 3)
        addRaw("piano", "layerEnablePno_I", "Piano Scene I Layers", 0f, 3f, 1f, 3)
        addRaw("piano", "layerEnablePno_II", "Piano Scene II Layers", 0f, 3f, 1f, 3)
        addRaw("piano", "layerFocusPno", "Piano Focused Layer", 0f, 1f, 0f, 1, options = listOf("Piano A", "Piano B"))
        addRaw("piano", "layerFocusPno_I", "Piano Focused Layer Scene I", 0f, 1f, 0f, 1, options = listOf("Piano A", "Piano B"))
        addRaw("piano", "layerFocusPno_II", "Piano Focused Layer Scene II", 0f, 1f, 0f, 1, options = listOf("Piano A", "Piano B"))
        addWithMorph("piano", "layerLevelPnoA", "Piano A Output Level", 0f, 1f, 0.85f)
        addWithMorph("piano", "layerLevelPnoB", "Piano B Output Level", 0f, 1f, 0.80f)

        // ====================================================================
        // 10.pianoA (14 parâmetros) & 10.pianoB (14 parâmetros)
        // ====================================================================
        for (mod in listOf("pianoA", "pianoB")) {
            addRaw(mod, "acoustic", "String Resonance (Gen 3)", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "bank", "Piano Category Bank", 0f, 5f, 0f, 5, options = listOf("Grand", "Upright", "Electric", "Clavinet", "Digital", "Misc"))
            addRaw(mod, "dynComp", "Dynamic Compression", 0f, 2f, 0f, 2, options = listOf("Off", "Light (2:1)", "Heavy (4:1)"))
            addRaw(mod, "entry", "Piano Model Entry Index", 0f, 32f, 0f, 31)
            addRaw(mod, "eq", "Piano Timbre EQ", 0f, 5f, 0f, 5, options = listOf("Off", "Soft", "Mid", "Bright", "Dyno 1", "Dyno 2"))
            addRaw(mod, "kbZone", "Keyboard Split Zone", 0f, 7f, 0f, 6)
            addRaw(mod, "kbdTouch", "Keyboard Touch Curve", 0f, 2f, 1f, 2, options = listOf("Light", "Medium", "Heavy"))
            addRaw(mod, "nameHash", "Loaded .NPNO Name Hash", 0f, 65535f, 0f)
            addRaw(mod, "octaveShift", "Octave Shift", -2f, 2f, 0f, 4, "oct")
            addRaw(mod, "pStickEnable", "Pitch Stick Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "pedalNoise", "Dynamic Pedal Noise", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "sustainEnable", "Sustain Pedal Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "unison", "Piano Unison Detune", 0f, 3f, 0f, 3, options = listOf("Off", "1 (±4c)", "2 (±8c)", "3 (±14c)"))
            addRaw(mod, "variation", "Piano Model Variation", 0f, 7f, 0f, 7)
        }

        // 10.pianoAFx (59 parâmetros) & 10.pianoBFx (59 parâmetros)
        populateFxModule59("pianoAFx")
        populateFxModule59("pianoBFx")

        // ====================================================================
        // 10.synth (33 parâmetros)
        // ====================================================================
        addRaw("synth", "auxKbdControl", "Synth Aux KB Control", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("synth", "effectsSectionModeSyn", "Synth FX Section Mode", 0f, 1f, 0f, 1, options = listOf("Per Layer", "Unified"))
        addRaw("synth", "fxLayerFocusSyn", "Synth FX Layer Focus", 0f, 2f, 0f, 2, options = listOf("Synth A", "Synth B", "Synth C"))
        addRaw("synth", "kbdHoldEnableCommon", "Global Synth KB Hold", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
        addRaw("synth", "layerEnableSyn", "Synth Active Layers Bitmask", 0f, 7f, 1f, 7)
        addRaw("synth", "layerEnableSyn_I", "Synth Scene I Layers", 0f, 7f, 1f, 7)
        addRaw("synth", "layerEnableSyn_II", "Synth Scene II Layers", 0f, 7f, 1f, 7)
        addRaw("synth", "layerFocusSyn", "Synth Focused Layer", 0f, 2f, 0f, 2, options = listOf("Synth A", "Synth B", "Synth C"))
        addRaw("synth", "layerFocusSyn_I", "Synth Focused Layer Scene I", 0f, 2f, 0f, 2, options = listOf("Synth A", "Synth B", "Synth C"))
        addRaw("synth", "layerFocusSyn_II", "Synth Focused Layer Scene II", 0f, 2f, 0f, 2, options = listOf("Synth A", "Synth B", "Synth C"))
        addRaw("synth", "layerLevelSyn", "Synth Master Section Level", 0f, 1f, 0.85f)
        addWithMorph("synth", "layerLevelSynA", "Synth A Output Level", 0f, 1f, 0.85f)
        addWithMorph("synth", "layerLevelSynB", "Synth B Output Level", 0f, 1f, 0.80f)
        addWithMorph("synth", "layerLevelSynC", "Synth C Output Level", 0f, 1f, 0.80f)
        addRaw("synth", "layerPanSyn", "Synth Master Pan", -1f, 1f, 0f)
        addRaw("synth", "layerPanSynA", "Synth A Stereo Pan", -1f, 1f, 0f)
        addRaw("synth", "layerPanSynB", "Synth B Stereo Pan", -1f, 1f, 0f)
        addRaw("synth", "layerPanSynC", "Synth C Stereo Pan", -1f, 1f, 0f)
        addRaw("synth", "multiLayerArp", "Multi-Layer Arpeggiator Link", 0f, 1f, 0f, 1)
        addRaw("synth", "multiLayerFlt", "Multi-Layer Filter Link", 0f, 1f, 0f, 1)
        addRaw("synth", "multiLayerLFO", "Multi-Layer LFO Link", 0f, 1f, 0f, 1)
        addRaw("synth", "reserved_was_pan_a_morph", "Reserved Pan A Morph", -1f, 1f, 0f)
        addRaw("synth", "reserved_was_pan_b_morph", "Reserved Pan B Morph", -1f, 1f, 0f)
        addRaw("synth", "reserved_was_pan_c_morph", "Reserved Pan C Morph", -1f, 1f, 0f)

        // ====================================================================
        // Helper para synthA/B/C (50 parâmetros), synthA/B/CFx (59), synthA/B/CSound (57)
        // ====================================================================
        fun populateSynthLayer50(mod: String) {
            addRaw(mod, "arpClkEnable", "Arp Clock Sync Enable", 0f, 1f, 1f, 1, options = listOf("Free", "Clock Sync"))
            addRaw(mod, "arpDir", "Arp Direction", 0f, 4f, 0f, 4, options = listOf("Up", "Down", "Up/Down", "Random", "Order"))
            addRaw(mod, "arpKbdSync", "Arp Keyboard Sync", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "arpMode", "Arp Mode", 0f, 2f, 0f, 2, options = listOf("Classic", "Poly", "Gate"))
            addRaw(mod, "arpPtnAcc", "Arp Pattern Accent", 0f, 1f, 0f, 1)
            addRaw(mod, "arpPtnDur", "Arp Pattern Gate Duration", 0.1f, 1f, 0.8f)
            addRaw(mod, "arpPtnEnable", "Arp Pattern Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "arpPtnLen", "Arp Pattern Length", 1f, 16f, 16f, 14)
            addRaw(mod, "arpPtnPan", "Arp Pattern Pan Spread", 0f, 1f, 0f)
            addWithMorph(mod, "arpRange", "Arp Octave Range", 1f, 4f, 1f, 3, "oct")
            addWithMorph(mod, "arpRateClkDiv", "Arp Rate / Division", 0f, 1f, 0.50f)
            addRaw(mod, "arpRun", "Arpeggiator Run Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "arpZigZag", "Arp Zig-Zag", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "externAftertouchEnable", "Extern MIDI Aftertouch", 0f, 1f, 0f, 1)
            addRaw(mod, "externBCValue_LSB", "Extern Bank Select LSB", 0f, 127f, 0f, 126)
            addRaw(mod, "externBCValue_MSB", "Extern Bank Select MSB", 0f, 127f, 0f, 126)
            addRaw(mod, "externCCNumber1", "Extern CC 1 Number", 0f, 127f, 1f, 126)
            addRaw(mod, "externCCNumber2", "Extern CC 2 Number", 0f, 127f, 74f, 126)
            addRaw(mod, "externCCValue1", "Extern CC 1 Value", 0f, 127f, 0f, 126)
            addRaw(mod, "externCCValue2", "Extern CC 2 Value", 0f, 127f, 64f, 126)
            addRaw(mod, "externCtrlPedalEnable", "Extern Control Pedal", 0f, 1f, 0f, 1)
            addRaw(mod, "externEnable", "Extern MIDI Mode Enable", 0f, 1f, 0f, 1)
            addRaw(mod, "externModWheelEnable", "Extern Mod Wheel", 0f, 1f, 0f, 1)
            addRaw(mod, "externPCValue", "Extern Program Change", 0f, 127f, 0f, 126)
            addRaw(mod, "externSendOnLoad", "Extern Send MIDI On Load", 0f, 1f, 0f, 1)
            addRaw(mod, "externSwellPedalEnable", "Extern Swell Pedal", 0f, 1f, 0f, 1)
            addRaw(mod, "externVelCurve", "Extern Velocity Curve", 0f, 2f, 1f, 2, options = listOf("Light", "Medium", "Heavy"))
            addRaw(mod, "externVolPedalEnable", "Extern Volume Pedal", 0f, 1f, 0f, 1)
            addRaw(mod, "glideRate", "Portamento / Glide Rate", 0f, 1f, 0f)
            addRaw(mod, "kbZone", "Keyboard Split Zone", 0f, 7f, 0f, 6)
            addRaw(mod, "kbdHoldEnableLayer", "Layer KB Hold Enable", 0f, 1f, 0f, 1, options = listOf("Off", "On"))
            addRaw(mod, "libName", "Sample Library Name ID", 0f, 1024f, 0f)
            addRaw(mod, "mode", "Synth Oscillator Engine Mode", 0f, 3f, 0f, 3, options = listOf("Sample (.nsmp4)", "Analog", "Wavetable", "FM"))
            addRaw(mod, "octaveShift", "Octave Shift", -2f, 2f, 0f, 4, "oct")
            addRaw(mod, "oscUnison", "Oscillator Unison Detune", 0f, 3f, 0f, 3, options = listOf("Off", "Unison 1", "Unison 2", "Unison 3"))
            addRaw(mod, "pStickEnable", "Pitch Stick Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "pitchStickRange", "Pitch Stick Range", 1f, 24f, 2f, 22, "st")
            addRaw(mod, "smpId", "Loaded Sample ID (.nsmp4)", 0f, 1024f, 0f)
            addRaw(mod, "smpNameHash", "Loaded Sample Name Hash", 0f, 65535f, 0f)
            addRaw(mod, "sustainEnable", "Sustain Pedal Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addRaw(mod, "vibDly", "Vibrato Delay Time", 0f, 1f, 0.30f)
            addRaw(mod, "vibMode", "Vibrato Trigger Mode", 0f, 5f, 0f, 5, options = listOf("Off", "Delay 1", "Delay 2", "Delay 3", "Wheel", "Aftertouch"))
            addRaw(mod, "voiceMode", "Voice Polyphony Mode", 0f, 2f, 0f, 2, options = listOf("Poly", "Mono", "Legato"))
            addRaw(mod, "voicePrio", "Mono Voice Priority", 0f, 2f, 0f, 2, options = listOf("Last", "Low", "High"))
        }

        fun populateSynthSound57(mod: String) {
            addRaw(mod, "ampEnvAtk", "Amp Envelope Attack", 0.0005f, 10f, 0.003f, 0, "s")
            addRaw(mod, "ampEnvDcy", "Amp Envelope Decay / Sustain", 0.005f, 15f, 1.40f, 0, "s")
            addRaw(mod, "ampEnvRls", "Amp Envelope Release", 0.005f, 15f, 0.42f, 0, "s")
            addRaw(mod, "ampEnvVel", "Amp Envelope Velocity Sens", 0f, 1.5f, 0.80f)
            addRaw(mod, "fltDrive", "Filter Overdrive", 0f, 3f, 0f, 3, options = listOf("Off", "1 (+6dB)", "2 (+12dB)", "3 (+18dB)"))
            addRaw(mod, "fltEnable", "Filter Section Enable", 0f, 1f, 1f, 1, options = listOf("Off", "On"))
            addWithMorph(mod, "fltEnvAmt", "Filter Envelope Amount", -1f, 1f, 0f)
            addRaw(mod, "fltEnvAtk", "Filter Envelope Attack", 0.0005f, 10f, 0.005f, 0, "s")
            addRaw(mod, "fltEnvDcy", "Filter Envelope Decay", 0.005f, 15f, 0.65f, 0, "s")
            addRaw(mod, "fltEnvRls", "Filter Envelope Release", 0.005f, 15f, 0.35f, 0, "s")
            addRaw(mod, "fltEnvVel", "Filter Envelope Velocity", 0f, 1f, 0.35f)
            addWithMorph(mod, "fltFreq", "Filter Cutoff (20Hz-20kHz)", 0f, 1f, 0.82f)
            addRaw(mod, "fltKbdTrk", "Filter Keyboard Tracking", 0f, 1f, 0.33f, 3, options = listOf("Off", "1/3", "2/3", "Full"))
            addWithMorph(mod, "fltRes", "Filter Resonance", 0f, 1f, 0.10f)
            addRaw(mod, "fltType", "Filter Model", 0f, 5f, 1f, 5, options = listOf("LP12", "LP24", "Ladder M (Moog)", "LP+HP", "BandPass", "HP24"))
            addWithMorph(mod, "lfoAmt", "LFO Amount", 0f, 1f, 0f)
            addRaw(mod, "lfoClkEnable", "LFO Clock Sync Enable", 0f, 1f, 0f, 1, options = listOf("Free Hz", "Clock Sync"))
            addRaw(mod, "lfoDst", "LFO Destination", 0f, 4f, 0f, 4, options = listOf("Filter", "Osc Pitch", "Osc Ctrl", "Amp", "Pan"))
            addWithMorph(mod, "lfoRateClkDiv", "LFO Rate / Clock Div", 0f, 1f, 0.45f)
            addRaw(mod, "lfoWave", "LFO Waveform", 0f, 4f, 0f, 4, options = listOf("Triangle", "Saw", "Neg Saw", "Square", "S&H Random"))
            addRaw(mod, "oscBank", "Oscillator Bank", 0f, 16f, 0f, 15)
            addRaw(mod, "oscCat", "Oscillator Category", 0f, 15f, 0f, 14)
            addWithMorph(mod, "oscCtrl", "Oscillator Control / Shape", 0f, 1f, 0.50f)
            addWithMorph(mod, "oscEnvAmt", "Oscillator Envelope Amount", -1f, 1f, 0f)
            addRaw(mod, "oscEnvAtk", "Oscillator Envelope Attack", 0.0005f, 10f, 0.002f, 0, "s")
            addRaw(mod, "oscEnvDcy", "Oscillator Envelope Decay", 0.005f, 15f, 0.25f, 0, "s")
            addRaw(mod, "oscEnvDst", "Oscillator Envelope Dest", 0f, 2f, 0f, 2, options = listOf("Pitch", "Shape/Ctrl", "FM"))
            addRaw(mod, "oscEnvRls", "Oscillator Envelope Release", 0.005f, 15f, 0.20f, 0, "s")
            addRaw(mod, "oscEnvVel", "Oscillator Envelope Velocity", 0f, 1f, 0f)
            addRaw(mod, "oscTuneCoarse", "Oscillator Coarse Tune", -24f, 24f, 0f, 48, "st")
            addRaw(mod, "oscTuneFine", "Oscillator Fine Tune", -50f, 50f, 0f, 0, "cents")
            addRaw(mod, "oscWave", "Oscillator Wave / Sample", 0f, 512f, 0f, 0)
            addRaw(mod, "smpDynamic", "Sample Velocity Dynamics", 0f, 2f, 1f, 2, options = listOf("Off", "1", "2"))
            addRaw(mod, "smpTimbre", "Sample Timbre Filter", 0f, 3f, 0f, 3, options = listOf("Normal", "Soft", "Bright 1", "Bright 2"))
            addRaw(mod, "vibAmt", "Vibrato Amount", 0f, 1f, 0.25f)
            addRaw(mod, "vibRate", "Vibrato Rate", 0.5f, 14f, 5.8f, 0, "Hz")
        }

        // 10.synthA (50), 10.synthAFx (59), 10.synthASound (57)
        populateSynthLayer50("synthA")
        populateFxModule59("synthAFx")
        populateSynthSound57("synthASound")

        // 10.synthB (50), 10.synthBFx (59), 10.synthBSound (57)
        populateSynthLayer50("synthB")
        populateFxModule59("synthBFx")
        populateSynthSound57("synthBSound")

        // 10.synthC (50), 10.synthCFx (59), 10.synthCSound (57)
        populateSynthLayer50("synthC")
        populateFxModule59("synthCFx")
        populateSynthSound57("synthCSound")

        list
    }

    val parametersByModule: Map<String, List<NordParamSpec>> by lazy {
        allParameters.groupBy { it.module }
    }
}
